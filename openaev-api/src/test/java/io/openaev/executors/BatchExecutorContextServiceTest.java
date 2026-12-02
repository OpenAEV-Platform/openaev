package io.openaev.executors;

import static io.openaev.executors.BatchExecutorContextService.DEFAULT_BATCH_SIZE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.openaev.database.model.Agent;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectStatus;
import io.openaev.database.model.Tenant;
import io.openaev.executors.exception.ExecutorBusyException;
import io.openaev.executors.exception.ExecutorException;
import io.openaev.executors.exception.ExecutorRefusedException;
import io.openaev.rest.exception.ElementNotFoundException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import javax.net.ssl.SSLHandshakeException;
import org.apache.hc.client5.http.ClientProtocolException;
import org.apache.hc.client5.http.ConnectTimeoutException;
import org.apache.hc.core5.http.ConnectionClosedException;
import org.apache.hc.core5.http.NoHttpResponseException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class BatchExecutorContextServiceTest {

  private final FakeExecutor executor = new FakeExecutor();

  @AfterEach
  void tearDown() {
    executor.shutdown();
  }

  @Test
  @DisplayName("Retries a busy device until it is free")
  void given_busyDevice_should_retryUntilFree() {
    // Arrange
    executor.busyTimes("device-1", 2);

    // Act
    executor.dispatch(List.of("device-1"));

    // Assert
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.sent.contains("device-1"));
    assertThat(executor.attempts("device-1")).isEqualTo(3);
  }

  @Test
  @DisplayName("Sends every batch even when one device fails, and reports nothing for a cleanup")
  void given_failingDevice_should_sendAllOthers() {
    // Arrange
    executor.failing("device-2", refused("failed"));

    // Act
    executor.dispatch(List.of("device-1", "device-2", "device-3", "device-4", "device-5"));

    // Assert
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.sent.size() == 4);
    assertThat(executor.sent)
        .containsExactlyInAnyOrder("device-1", "device-3", "device-4", "device-5");
    assertThat(executor.attempts("device-2")).isEqualTo(1);
    verify(executor.executorService, never()).reportSendFailure(any(), any(), any(), any());
  }

  static Stream<Arguments> sendFailures() {
    return Stream.of(
        Arguments.of("refused by the EDR", refused("HTTP 403"), true),
        Arguments.of("connection refused", wrapped(new ConnectException("refused")), true),
        Arguments.of("connection timed out", wrapped(new ConnectTimeoutException("connect")), true),
        Arguments.of("unknown host", wrapped(new UnknownHostException("edr.example")), true),
        Arguments.of("TLS handshake failed", wrapped(new SSLHandshakeException("tls")), true),
        Arguments.of("read timed out", wrapped(new SocketTimeoutException("read")), false),
        Arguments.of("no response", wrapped(new NoHttpResponseException("none")), false),
        Arguments.of("connection closed", wrapped(new ConnectionClosedException("closed")), false),
        Arguments.of("server error", new ExecutorException("HTTP 503", "fake"), false));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("sendFailures")
  @DisplayName("Ends the agent in error only when its payload surely did not leave")
  void given_sendFailure_should_reportOnlyWhenNotSent(
      String failure, RuntimeException exception, boolean reported) {
    // Arrange
    executor.failing("device-2", exception);

    // Act
    executor.dispatch(inject(), List.of(agentAction("device-1"), agentAction("device-2")));

    // Assert
    verify(executor.executorService, reported ? timeout(5000) : after(300).never())
        .reportSendFailure(eq("tenant-1"), eq("inject-1"), eq("agent-device-2"), anyString());
    verify(executor.executorService, never())
        .reportSendFailure(any(), any(), eq("agent-device-1"), any());
  }

  @Test
  @DisplayName("Shows on the inject the reason of a refusal, never the EDR response")
  void given_refusalEchoingTheCommand_should_reportItsReasonOnly() {
    // Arrange
    executor.failing("device-1", refused("echoes token-123"));

    // Act
    executor.dispatch(inject(), List.of(agentAction("device-1")));

    // Assert
    ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
    verify(executor.executorService, timeout(5000))
        .reportSendFailure(any(), any(), any(), reason.capture());
    assertThat(reason.getValue()).doesNotContain("token-123");
  }

  @Test
  @DisplayName("Blames the EDR API, not the device, when a refusal comes from an unreachable API")
  void given_refusalCausedByUnreachableApi_should_reportUnreachable() {
    // Arrange
    executor.failing(
        "device-1",
        new ExecutorRefusedException(
            new ConnectException("refused"), "cannot open a session on the device", "fake"));

    // Act
    executor.dispatch(inject(), List.of(agentAction("device-1")));

    // Assert
    ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
    verify(executor.executorService, timeout(5000))
        .reportSendFailure(any(), any(), any(), reason.capture());
    assertThat(reason.getValue()).contains("cannot be reached");
  }

  @Test
  @DisplayName("Ends the agent in error when its device stays busy")
  void given_alwaysBusyDeviceOfInject_should_reportOnInject() {
    // Arrange
    executor.busyTimes("device-1", Integer.MAX_VALUE);

    // Act
    executor.dispatch(inject(), List.of(agentAction("device-1")));

    // Assert
    verify(executor.executorService, timeout(5000))
        .reportSendFailure(eq("tenant-1"), eq("inject-1"), eq("agent-device-1"), anyString());
  }

  @Test
  @DisplayName("Sends nothing before the launch transaction commits")
  void given_launchInTransaction_should_sendAfterCommit() {
    // Arrange
    TransactionSynchronizationManager.initSynchronization();
    try {
      executor.dispatch(inject(), List.of(agentAction("device-1")));
      await().during(Duration.ofMillis(100)).until(() -> executor.sent.isEmpty());

      // Act
      TransactionSynchronizationManager.getSynchronizations()
          .forEach(TransactionSynchronization::afterCommit);
    } finally {
      TransactionSynchronizationManager.clearSynchronization();
    }

    // Assert
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.sent.contains("device-1"));
  }

  @Test
  @DisplayName("Sends the next action of a device only once the EDR ended the previous one")
  void given_twoActionsOnOneDevice_should_sendOneAfterTheOther() {
    // Arrange
    executor.followActions = true;

    // Act
    executor.dispatch(inject(), List.of(agentAction("device-1#a"), agentAction("device-1#b")));

    // Assert
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.sent.contains("device-1#a"));
    await().during(Duration.ofMillis(100)).until(() -> !executor.sent.contains("device-1#b"));
    executor.finished.add("device-1#a");
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.sent.contains("device-1#b"));
  }

  @Test
  @DisplayName("Sends to another device while an action still runs on the first one")
  void given_actionsOnTwoDevices_should_sendBoth() {
    // Arrange
    executor.followActions = true;

    // Act
    executor.dispatch(inject(), List.of(agentAction("device-1#a"), agentAction("device-2#a")));

    // Assert
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.sent.size() == 2);
  }

  @Test
  @DisplayName("Ends the agent in error when its action failed on the device, then sends the next")
  void given_failedAction_should_reportAndSendNext() {
    // Arrange
    executor.followActions = true;
    executor.failedActions.add("device-1#a");

    // Act
    executor.dispatch(inject(), List.of(agentAction("device-1#a"), agentAction("device-1#b")));

    // Assert
    ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
    verify(executor.executorService, timeout(5000))
        .reportSendFailure(
            eq("tenant-1"), eq("inject-1"), eq("agent-device-1#a"), reason.capture());
    assertThat(reason.getValue()).contains("ended Failed");
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.sent.contains("device-1#b"));
  }

  @Test
  @DisplayName("Frees a device whose action still runs at the deadline, without an error")
  void given_actionStillRunningAtDeadline_should_sendNextWithoutError() {
    // Arrange
    executor.followActions = true;
    executor.dispatch(inject(), List.of(agentAction("device-1#a")));
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.sent.contains("device-1#a"));

    // Act
    executor.dispatch(inject(), List.of(agentAction("device-1#b")));

    // Assert
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.sent.contains("device-1#b"));
    verify(executor.executorService, never())
        .reportSendFailure(any(), any(), eq("agent-device-1#a"), any());
  }

  static Stream<Arguments> reportFailures() {
    return Stream.of(
        Arguments.of("database error", new DataIntegrityViolationException("x"), 2),
        Arguments.of("queue down", new UncheckedIOException(new IOException("x")), 2),
        Arguments.of("inject deleted", new ElementNotFoundException("x"), 1));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("reportFailures")
  @DisplayName("Tries a failed report again only when the failure may pass")
  void given_failedReport_should_retryOnlyTransientFailures(
      String failure, RuntimeException exception, int reports) {
    // Arrange
    executor.failing("device-1", refused("HTTP 403"));
    doThrow(exception)
        .doNothing()
        .when(executor.executorService)
        .reportSendFailure(any(), any(), any(), any());

    // Act
    executor.dispatch(inject(), List.of(agentAction("device-1")));

    // Assert
    verify(executor.executorService, after(300).times(reports))
        .reportSendFailure(eq("tenant-1"), eq("inject-1"), eq("agent-device-1"), anyString());
  }

  @Test
  @DisplayName("Fails the rest of the batch at once when the EDR API cannot be reached")
  void given_unreachableApi_should_failRestOfBatch() {
    // Arrange
    executor.failing("device-1", wrapped(new ConnectException("refused")));

    // Act
    executor.dispatch(
        inject(),
        List.of(agentAction("device-1"), agentAction("device-2"), agentAction("device-3")));

    // Assert
    verify(executor.executorService, timeout(5000))
        .reportSendFailure(eq("tenant-1"), eq("inject-1"), eq("agent-device-2"), anyString());
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.sent.contains("device-3"));
    assertThat(executor.attempts("device-2")).isZero();
  }

  private static ExecutorRefusedException refused(String detail) {
    return new ExecutorRefusedException("refused the call", detail, "fake");
  }

  // As an EDR client wraps an I/O failure.
  private static ExecutorException wrapped(IOException cause) {
    return new ExecutorException(
        new ClientProtocolException("Unexpected response", cause), cause.getMessage(), "fake");
  }

  private static Inject inject() {
    Tenant tenant = new Tenant();
    tenant.setId("tenant-1");
    Inject inject = new Inject();
    inject.setId("inject-1");
    inject.setTenant(tenant);
    return inject;
  }

  private static BatchExecutorContextService.AgentAction<String> agentAction(String device) {
    Agent agent = new Agent();
    agent.setId("agent-" + device);
    return new BatchExecutorContextService.AgentAction<>(agent, device);
  }

  @Test
  @DisplayName("Falls back to the default batch size when the configured one is null or under 1")
  void given_missingOrInvalidBatchSize_should_useDefault() {
    executor.configuredBatchSize = null;
    assertThat(executor.effectiveBatchSize()).isEqualTo(DEFAULT_BATCH_SIZE);
    executor.configuredBatchSize = 0;
    assertThat(executor.effectiveBatchSize()).isEqualTo(DEFAULT_BATCH_SIZE);
    executor.configuredBatchSize = -5;
    assertThat(executor.effectiveBatchSize()).isEqualTo(DEFAULT_BATCH_SIZE);
    executor.configuredBatchSize = 7;
    assertThat(executor.effectiveBatchSize()).isEqualTo(7);
  }

  @Test
  @DisplayName("Still dispatches every action when the configured batch size is null")
  void given_nullBatchSize_should_sendAll() {
    // Arrange
    executor.configuredBatchSize = null;

    // Act
    executor.dispatch(List.of("device-1", "device-2", "device-3"));

    // Assert
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.sent.size() == 3);
  }

  private static class FakeExecutor extends BatchExecutorContextService<String> {

    private Integer configuredBatchSize = 2;
    // When true, the EDR runs each action until the test marks it finished or failed.
    private boolean followActions;
    private final Set<String> finished = ConcurrentHashMap.newKeySet();
    private final Set<String> failedActions = ConcurrentHashMap.newKeySet();

    private final Map<String, Integer> busyLeft = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> attempts = new ConcurrentHashMap<>();
    private final Map<String, RuntimeException> failures = new ConcurrentHashMap<>();
    private final Queue<String> sent = new ConcurrentLinkedQueue<>();
    private final ExecutorService executorService = mock(ExecutorService.class);

    FakeExecutor() {
      when(executorService.getSendDeadline()).thenAnswer(i -> Instant.now().plusMillis(200));
    }

    void busyTimes(String device, int times) {
      busyLeft.put(device, times);
    }

    void failing(String device, RuntimeException failure) {
      failures.put(device, failure);
    }

    int attempts(String device) {
      return attempts.getOrDefault(device, new AtomicInteger()).get();
    }

    @Override
    protected Optional<String> send(String device) {
      attempts.computeIfAbsent(device, d -> new AtomicInteger()).incrementAndGet();
      if (failures.containsKey(device)) {
        throw failures.get(device);
      }
      if (busyLeft.merge(device, -1, Integer::sum) >= 0) {
        throw new ExecutorBusyException("busy", "fake");
      }
      sent.add(device);
      return followActions ? Optional.of(device) : Optional.empty();
    }

    @Override
    protected boolean isFinished(String edrActionId) {
      if (failedActions.contains(edrActionId)) {
        throw new ExecutorRefusedException("ended Failed", edrActionId, "fake");
      }
      return finished.contains(edrActionId);
    }

    // "device-1#a" is the action "a" on the device "device-1".
    @Override
    protected String agentReference(String action) {
      return action.split("#")[0];
    }

    @Override
    protected ExecutorService executorService() {
      return executorService;
    }

    @Override
    protected Integer batchSize() {
      return configuredBatchSize;
    }

    @Override
    protected Duration batchInterval() {
      return Duration.ofMillis(10);
    }

    @Override
    protected Duration retryDelay() {
      return Duration.ofMillis(10);
    }

    @Override
    public void launchExecutorSubprocess(
        Inject inject, Endpoint assetEndpoint, Agent agent, String token) {}

    @Override
    public List<Agent> launchBatchExecutorSubprocess(
        Inject inject, Set<Agent> agents, InjectStatus injectStatus, String token) {
      return List.of();
    }
  }
}
