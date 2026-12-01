package io.openaev.executors.mde.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import io.openaev.config.OpenAEVConfig;
import io.openaev.config.cache.LicenseCacheManager;
import io.openaev.database.model.Agent;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.executors.ExecutorService;
import io.openaev.executors.exception.ExecutorBusyException;
import io.openaev.executors.exception.ExecutorException;
import io.openaev.executors.exception.ExecutorRefusedException;
import io.openaev.executors.mde.client.MdeExecutorClient;
import io.openaev.executors.mde.config.MdeExecutorConfig;
import io.openaev.executors.mde.model.MdeAction;
import io.openaev.service.settings.InjectExecutionThresholdService;
import io.openaev.utils.fixtures.AgentFixture;
import io.openaev.utils.fixtures.EndpointFixture;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

/** MDE runs one Live Response session per machine: the executor queues the injects per machine. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MdeExecutorLiveResponseQueueTest {

  private static final String TENANT_ID = "tenant-1";
  private static final ExecutorRefusedException REFUSED =
      new ExecutorRefusedException(
          "refused the call (HTTP 403 DisallowedOperation)", "no automation level", "mde");

  @Mock private MdeExecutorConfig mdeExecutorConfig;
  @Mock private MdeExecutorClient client;
  @Mock private EnterpriseEditionService enterpriseEditionService;
  @Mock private LicenseCacheManager licenseCacheManager;
  @Mock private ExecutorService executorService;
  @Mock private OpenAEVConfig openAEVConfig;
  @Mock private InjectExecutionThresholdService injectExecutionThresholdService;

  @InjectMocks private MdeExecutorContextService service;

  // Per machine action id, whether MDE reports it ended.
  private final Map<String, AtomicBoolean> ended = new ConcurrentHashMap<>();
  private final AtomicInteger actionIds = new AtomicInteger();

  @BeforeEach
  void setUp() {
    service.setPollInterval(Duration.ofMillis(10));
    when(client.getMachineActionStatus(anyString()))
        .thenAnswer(
            invocation ->
                ended.get(invocation.<String>getArgument(0)).get() ? "Succeeded" : "InProgress");
  }

  @Test
  @DisplayName("Four injects on one busy machine run one after the other, none dropped")
  void given_fourInjectsOnOneMachine_should_runSequentially() {
    // Arrange: MDE refuses a second session while one is active, as the live API does.
    AtomicInteger active = new AtomicInteger();
    AtomicInteger maxActive = new AtomicInteger();
    AtomicBoolean refusedOnce = new AtomicBoolean();
    Queue<String> sent = new ConcurrentLinkedQueue<>();
    when(client.executeAction(eq("machine-1"), anyString(), anyString()))
        .thenAnswer(
            invocation -> {
              if (!refusedOnce.getAndSet(true)) {
                // A session opened outside OpenAEV is still running at the first send.
                throw new ExecutorBusyException("ActiveRequestAlreadyExists", "mde");
              }
              if (active.get() > 0) {
                throw new ExecutorBusyException("ActiveRequestAlreadyExists", "mde");
              }
              maxActive.accumulateAndGet(active.incrementAndGet(), Math::max);
              sent.add(invocation.getArgument(2));
              return startAction(active);
            });

    // Act
    for (int i = 1; i <= 4; i++) {
      service.send(action("machine-1", "agent-" + i, "inject-" + i, inFuture()));
    }

    // Assert
    waitUntil(() -> sent.size() == 4);
    assertThat(sent)
        .containsExactly("cmd-inject-1", "cmd-inject-2", "cmd-inject-3", "cmd-inject-4");
    assertThat(maxActive.get()).isEqualTo(1);
    verify(executorService, never()).reportSendFailure(any(), any(), any(), any());
  }

  @Test
  @DisplayName("Injects on two machines run in parallel")
  void given_injectsOnTwoMachines_should_runInParallel() throws InterruptedException {
    // Arrange: machine-1 keeps its session open until machine-2 has received its own.
    CountDownLatch machine2Sent = new CountDownLatch(1);
    when(client.executeAction(eq("machine-1"), anyString(), anyString())).thenReturn("action-1");
    ended.put("action-1", new AtomicBoolean(false));
    when(client.executeAction(eq("machine-2"), anyString(), anyString()))
        .thenAnswer(
            invocation -> {
              machine2Sent.countDown();
              ended.put("action-2", new AtomicBoolean(true));
              return "action-2";
            });

    // Act
    service.send(action("machine-1", "agent-1", "inject-1", inFuture()));
    service.send(action("machine-2", "agent-2", "inject-1", inFuture()));

    // Assert
    assertThat(machine2Sent.await(5, TimeUnit.SECONDS)).isTrue();
    assertThat(ended.get("action-1").get()).isFalse();
    ended.get("action-1").set(true);
  }

  @Test
  @DisplayName("A machine busy past the inject threshold ends the inject in ERROR, not PENDING")
  void given_machineBusyPastThreshold_should_recordErrorTrace() {
    // Arrange
    when(client.executeAction(anyString(), anyString(), anyString()))
        .thenThrow(new ExecutorBusyException("ActiveRequestAlreadyExists", "mde"));

    // Act
    service.send(action("machine-1", "agent-1", "inject-1", Instant.now().plusMillis(100)));

    // Assert
    assertThat(awaitErrorFor("inject-1", "agent-1")).contains("ActiveRequestAlreadyExists");
  }

  @Test
  @DisplayName("A refused Live Response ends the inject in ERROR and frees the machine")
  void given_refusedLiveResponse_should_recordErrorAndRunNext() {
    // Arrange
    when(client.executeAction(eq("machine-1"), anyString(), eq("cmd-inject-1"))).thenThrow(REFUSED);
    when(client.executeAction(eq("machine-1"), anyString(), eq("cmd-inject-2")))
        .thenAnswer(invocation -> startAction(new AtomicInteger()));

    // Act
    service.send(action("machine-1", "agent-1", "inject-1", inFuture()));
    service.send(action("machine-1", "agent-1", "inject-2", inFuture()));

    // Assert
    assertThat(awaitErrorFor("inject-1", "agent-1")).contains("DisallowedOperation");
    verify(client, timeout(5000)).executeAction(eq("machine-1"), anyString(), eq("cmd-inject-2"));
  }

  @Test
  @DisplayName("A Live Response action that ends Failed ends the inject in ERROR")
  void given_failedMachineAction_should_recordErrorTrace() {
    // Arrange
    when(client.executeAction(anyString(), anyString(), anyString())).thenReturn("action-f");
    // doReturn: when(...) would call the setUp answer, which knows no "action-f".
    doReturn("Failed").when(client).getMachineActionStatus("action-f");

    // Act
    service.send(action("machine-1", "agent-1", "inject-1", inFuture()));

    // Assert
    assertThat(awaitErrorFor("inject-1", "agent-1")).contains("Failed");
  }

  @Test
  @DisplayName("A Live Response still running at the threshold frees the machine, no ERROR")
  void given_actionStillRunningAtThreshold_should_runNextWithoutError() {
    // Arrange: the status read of the first action fails until its deadline passes.
    when(client.executeAction(eq("machine-1"), anyString(), eq("cmd-inject-1")))
        .thenReturn("action-s");
    doThrow(new ExecutorException("HTTP 503", "mde"))
        .when(client)
        .getMachineActionStatus("action-s");
    when(client.executeAction(eq("machine-1"), anyString(), eq("cmd-inject-2")))
        .thenAnswer(invocation -> startAction(new AtomicInteger()));

    // Act
    service.send(action("machine-1", "agent-1", "inject-1", Instant.now().plusMillis(100)));
    service.send(action("machine-1", "agent-2", "inject-2", inFuture()));

    // Assert
    verify(client, timeout(5000)).executeAction(eq("machine-1"), anyString(), eq("cmd-inject-2"));
    verify(executorService, never()).reportSendFailure(any(), eq("inject-1"), any(), any());
  }

  @Test
  @DisplayName("A server error leaves the inject to the implant's report and frees the machine")
  void given_serverError_should_notReportAndRunNext() {
    // Arrange
    when(client.executeAction(eq("machine-1"), anyString(), eq("cmd-inject-1")))
        .thenThrow(new ExecutorException("HTTP 503", "mde"));
    when(client.executeAction(eq("machine-1"), anyString(), eq("cmd-inject-2")))
        .thenAnswer(invocation -> startAction(new AtomicInteger()));

    // Act
    service.send(action("machine-1", "agent-1", "inject-1", inFuture()));
    service.send(action("machine-1", "agent-1", "inject-2", inFuture()));

    // Assert
    verify(client, timeout(5000)).executeAction(eq("machine-1"), anyString(), eq("cmd-inject-2"));
    verify(executorService, never()).reportSendFailure(any(), eq("inject-1"), any(), any());
  }

  @Test
  @DisplayName("A failure to record the ERROR trace still frees the machine")
  void given_errorTraceNotRecorded_should_runNext() {
    // Arrange
    when(client.executeAction(eq("machine-1"), anyString(), eq("cmd-inject-1"))).thenThrow(REFUSED);
    when(client.executeAction(eq("machine-1"), anyString(), eq("cmd-inject-2")))
        .thenAnswer(invocation -> startAction(new AtomicInteger()));
    doThrow(new IllegalStateException("database down"))
        .when(executorService)
        .reportSendFailure(any(), eq("inject-1"), any(), any());

    // Act
    service.send(action("machine-1", "agent-1", "inject-1", inFuture()));
    service.send(action("machine-1", "agent-1", "inject-2", inFuture()));

    // Assert
    verify(client, timeout(5000)).executeAction(eq("machine-1"), anyString(), eq("cmd-inject-2"));
  }

  @Test
  @DisplayName("An action without a tenant is given up without an ERROR trace")
  void given_actionWithoutTenant_should_skipErrorTrace() {
    // Arrange
    when(client.executeAction(eq("machine-1"), anyString(), eq("cmd-inject-1"))).thenThrow(REFUSED);
    when(client.executeAction(eq("machine-1"), anyString(), eq("cmd-inject-2")))
        .thenAnswer(invocation -> startAction(new AtomicInteger()));
    MdeAction orphan = action("machine-1", "agent-1", "inject-1", inFuture());
    orphan.setTenantId(null);

    // Act
    service.send(orphan);
    service.send(action("machine-1", "agent-1", "inject-2", inFuture()));

    // Assert
    verify(client, timeout(5000)).executeAction(eq("machine-1"), anyString(), eq("cmd-inject-2"));
    verify(executorService, never()).reportSendFailure(any(), eq("inject-1"), any(), any());
  }

  // Starts a machine action that MDE reports ended a little later.
  private String startAction(AtomicInteger active) {
    String id = "action-" + actionIds.incrementAndGet();
    AtomicBoolean done = new AtomicBoolean(false);
    ended.put(id, done);
    new Thread(
            () -> {
              try {
                Thread.sleep(30);
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
              active.decrementAndGet();
              done.set(true);
            })
        .start();
    return id;
  }

  private static void waitUntil(java.util.function.BooleanSupplier condition) {
    Instant end = Instant.now().plusSeconds(10);
    while (!condition.getAsBoolean() && Instant.now().isBefore(end)) {
      try {
        Thread.sleep(10);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      }
    }
  }

  // The reason the agent's execution ended in error on the inject.
  private String awaitErrorFor(String injectId, String agentId) {
    ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
    verify(executorService, timeout(5000))
        .reportSendFailure(eq(TENANT_ID), eq(injectId), eq(agentId), reason.capture());
    return reason.getValue();
  }

  private static Instant inFuture() {
    return Instant.now().plus(Duration.ofMinutes(5));
  }

  private static MdeAction action(
      String machineId, String agentId, String injectId, Instant deadline) {
    Agent agent = AgentFixture.createAgent(EndpointFixture.createEndpoint(), machineId);
    agent.setId(agentId);
    MdeAction action = new MdeAction();
    action.setAgent(agent);
    action.setScriptName("openaev-subprocessor.ps1");
    action.setCommandEncoded("cmd-" + injectId);
    action.setInjectId(injectId);
    action.setTenantId(TENANT_ID);
    action.setDeadline(deadline);
    return action;
  }
}
