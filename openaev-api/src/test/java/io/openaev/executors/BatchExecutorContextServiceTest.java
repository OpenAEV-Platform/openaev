package io.openaev.executors;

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
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.rabbitmq.client.ShutdownSignalException;
import io.openaev.database.model.Agent;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Injector;
import io.openaev.database.model.Tenant;
import io.openaev.executors.exception.ExecutorBusyException;
import io.openaev.executors.exception.ExecutorException;
import io.openaev.executors.exception.ExecutorRefusedException;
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
import java.util.concurrent.CountDownLatch;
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
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.CannotCreateTransactionException;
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
    executor.dispatchCleanup(List.of("device-1"));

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
    executor.dispatchCleanup(List.of("device-1", "device-2", "device-3", "device-4", "device-5"));

    // Assert
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.sent.size() == 4);
    assertThat(executor.sent)
        .containsExactlyInAnyOrder("device-1", "device-3", "device-4", "device-5");
    assertThat(executor.attempts("device-2")).isEqualTo(1);
    verify(executor.executorService, never()).saveErrorTrace(any(), any(), any(), any());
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
        .saveErrorTrace(eq("tenant-1"), eq("inject-1"), eq("agent-device-2"), anyString());
    verify(executor.executorService, never())
        .saveErrorTrace(any(), any(), eq("agent-device-1"), any());
  }

  @Test
  @DisplayName("Shows on the inject the reason of a refusal, never the EDR response")
  void given_refusalEchoingTheCommand_should_reportItsReasonOnly() {
    // Arrange
    executor.failing("device-1", refused("echoes token-123"));

    // Act
    executor.dispatch(inject(), List.of(agentAction("device-1")));

    // Assert
    ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
    verify(executor.executorService, timeout(5000))
        .saveErrorTrace(any(), any(), any(), message.capture());
    assertThat(message.getValue()).doesNotContain("token-123");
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
    ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
    verify(executor.executorService, timeout(5000))
        .saveErrorTrace(any(), any(), any(), message.capture());
    assertThat(message.getValue()).contains("cannot be reached");
  }

  @Test
  @DisplayName("Ends the agent in error when its device stays busy")
  void given_alwaysBusyDeviceOfInject_should_reportOnInject() {
    // Arrange
    executor.timeLimit = Duration.ofMillis(200);
    executor.busyTimes("device-1", Integer.MAX_VALUE);

    // Act
    executor.dispatch(inject(), List.of(agentAction("device-1")));

    // Assert
    verify(executor.executorService, timeout(5000))
        .saveErrorTrace(eq("tenant-1"), eq("inject-1"), eq("agent-device-1"), anyString());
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
  @DisplayName("Ends the agent in error when its action ended without the payload, then sends next")
  void given_notRunAction_should_reportAndSendNext() {
    // Arrange
    executor.followActions = true;
    executor.notRunActions.add("device-1#a");

    // Act
    executor.dispatch(inject(), List.of(agentAction("device-1#a"), agentAction("device-1#b")));

    // Assert
    ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
    verify(executor.executorService, timeout(5000))
        .saveErrorTrace(eq("tenant-1"), eq("inject-1"), eq("agent-device-1#a"), message.capture());
    assertThat(message.getValue()).contains("without running the payload (expired)");
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.sent.contains("device-1#b"));
  }

  @Test
  @DisplayName("Sends the next action at once when the EDR does not let us read the previous one")
  void given_unreadableAction_should_sendNextWithoutError() {
    // Arrange
    executor.followActions = true;
    executor.unreadableActions.add("device-1#a");

    // Act
    executor.dispatch(inject(), List.of(agentAction("device-1#a"), agentAction("device-1#b")));

    // Assert
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.sent.contains("device-1#b"));
    verify(executor.executorService, never())
        .saveErrorTrace(anyString(), anyString(), anyString(), anyString());
  }

  @ParameterizedTest(name = "cancel fails: {0}")
  @ValueSource(booleans = {false, true})
  @DisplayName("Cancels an action never started at the deadline, then sends next")
  void given_pendingActionAtDeadline_should_cancelItReportAndSendNext(boolean cancelFails) {
    // Arrange
    executor.timeLimit = Duration.ofMillis(200);
    executor.followActions = true;
    executor.cancelFails = cancelFails;
    executor.pendingActions.add("device-1#a");
    executor.dispatch(inject(), List.of(agentAction("device-1#a")));
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.sent.contains("device-1#a"));

    // Act
    executor.dispatch(inject(), List.of(agentAction("device-1#b")));

    // Assert
    ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
    verify(executor.executorService, timeout(5000))
        .saveErrorTrace(eq("tenant-1"), eq("inject-1"), eq("agent-device-1#a"), message.capture());
    assertThat(message.getValue()).contains("OpenAEV asked to cancel it");
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.sent.contains("device-1#b"));
    assertThat(executor.cancelled).contains("device-1#a");
  }

  @Test
  @DisplayName("Tries the cancel once more when the EDR is busy")
  void given_busyEdrAtCancel_should_retryTheCancelOnce() {
    // Arrange
    executor.timeLimit = Duration.ofMillis(200);
    executor.followActions = true;
    executor.cancelBusyTimes.set(1);
    executor.pendingActions.add("device-1#a");

    // Act
    executor.dispatch(inject(), List.of(agentAction("device-1#a")));

    // Assert
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.cancelCalls.get() == 2);
    assertThat(executor.cancelled).contains("device-1#a");
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"ended", "notRun", "unreadable"})
  @DisplayName("Never cancels an action that ended or cannot be read")
  void given_actionEndedOrUnreadable_should_notCancelIt(String outcome) {
    // Arrange
    executor.timeLimit = Duration.ofMillis(200);
    executor.followActions = true;
    switch (outcome) {
      case "ended" -> executor.finished.add("device-1#a");
      case "notRun" -> executor.notRunActions.add("device-1#a");
      default -> executor.unreadableActions.add("device-1#a");
    }

    // Act
    executor.dispatch(inject(), List.of(agentAction("device-1#a"), agentAction("device-1#b")));

    // Assert
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.sent.contains("device-1#b"));
    assertThat(executor.cancelled).isEmpty();
  }

  @Test
  @DisplayName("Gives up the cancel when the EDR is still busy, then sends next")
  void given_busyEdrTwiceAtCancel_should_giveUpAndSendNext() {
    // Arrange
    executor.timeLimit = Duration.ofMillis(200);
    executor.followActions = true;
    executor.cancelBusyTimes.set(2);
    executor.pendingActions.add("device-1#a");
    executor.finished.add("device-1#b");
    executor.dispatch(inject(), List.of(agentAction("device-1#a")));
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.sent.contains("device-1#a"));

    // Act
    executor.dispatch(inject(), List.of(agentAction("device-1#b")));

    // Assert
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.sent.contains("device-1#b"));
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.cancelCalls.get() == 2);
    assertThat(executor.cancelled).isEmpty();
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"refused", "default"})
  @DisplayName("Sends next when the action cannot be cancelled")
  void given_actionNotCancellable_should_sendNext(String reason) {
    // Arrange
    executor.timeLimit = Duration.ofMillis(200);
    executor.followActions = true;
    executor.cancelRefused = reason.equals("refused");
    executor.defaultCancel = reason.equals("default");
    executor.pendingActions.add("device-1#a");
    executor.dispatch(inject(), List.of(agentAction("device-1#a")));
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.sent.contains("device-1#a"));

    // Act
    executor.dispatch(inject(), List.of(agentAction("device-1#b")));

    // Assert
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.sent.contains("device-1#b"));
    assertThat(executor.cancelled).isEmpty();
  }

  @Test
  @DisplayName("Never cancels a cleanup, even never started at the deadline")
  void given_pendingCleanupAtDeadline_should_notCancelIt() {
    // Arrange
    executor.timeLimit = Duration.ofMillis(200);
    executor.followActions = true;
    executor.pendingActions.add("device-1");

    // Act
    executor.dispatchCleanup(List.of("device-1"));

    // Assert
    await()
        .during(Duration.ofMillis(600))
        .atMost(Duration.ofSeconds(5))
        .until(() -> executor.cancelled.isEmpty());
    assertThat(executor.sent).containsExactly("device-1");
  }

  @Test
  @DisplayName("Cancels an action still running at the deadline, then sends next")
  void given_runningActionAtDeadline_should_cancelItReportAndSendNext() {
    // Arrange
    executor.timeLimit = Duration.ofMillis(200);
    executor.followActions = true;
    executor.dispatch(inject(), List.of(agentAction("device-1#a")));
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.sent.contains("device-1#a"));

    // Act
    executor.dispatch(inject(), List.of(agentAction("device-1#b")));

    // Assert
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.sent.contains("device-1#b"));
    ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
    verify(executor.executorService, timeout(5000))
        .saveErrorTrace(eq("tenant-1"), eq("inject-1"), eq("agent-device-1#a"), message.capture());
    assertThat(message.getValue()).contains("still running at the inject execution threshold");
    assertThat(executor.cancelled).contains("device-1#a");
  }

  @Test
  @DisplayName("Tells once on the inject why its agent waits on a busy device")
  void given_busyDevice_should_traceWaitingOnce() {
    // Arrange
    executor.busyWarning = Duration.ofMillis(50);
    executor.busyTimes("device-1", Integer.MAX_VALUE);
    executor.busySession = busySession(true);

    // Act
    executor.dispatch(inject(), List.of(agentAction("device-1")));

    // Assert
    ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
    verify(executor.executorService, timeout(5000))
        .saveWaitingTrace(eq("tenant-1"), eq("inject-1"), eq("agent-device-1"), message.capture());
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.attempts("device-1") > 10);
    verify(executor.executorService, times(1)).saveWaitingTrace(any(), any(), any(), any());
    assertThat(message.getValue()).contains("stuck-1");
    verify(executor.executorService, never()).saveErrorTrace(any(), any(), any(), any());
  }

  @Test
  @DisplayName("Cancels a session OpenAEV requested that holds the device past the limit")
  void given_openAevSessionPastBusyLimit_should_cancelItThenSend() {
    // Arrange
    executor.busyLimit = Duration.ofMillis(100);
    executor.busyTimes("device-1", Integer.MAX_VALUE);
    executor.busySession = busySession(true);

    // Act
    executor.dispatch(inject(), List.of(agentAction("device-1")));

    // Assert
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.sent.contains("device-1"));
    assertThat(executor.cancelledBusy).containsExactly("stuck-1");
    verify(executor.executorService, never()).saveErrorTrace(any(), any(), any(), any());
  }

  @Test
  @DisplayName("Ends the waiting agents in error naming a session OpenAEV did not request")
  void given_foreignSessionPastBusyLimit_should_failFastNamingIt() {
    // Arrange
    executor.busyLimit = Duration.ofMillis(100);
    executor.busyTimes("device-1#a", Integer.MAX_VALUE);
    executor.busySession = busySession(false);

    // Act
    executor.dispatch(inject(), List.of(agentAction("device-1#a"), agentAction("device-1#b")));

    // Assert
    ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
    verify(executor.executorService, timeout(5000))
        .saveErrorTrace(eq("tenant-1"), eq("inject-1"), eq("agent-device-1#b"), anyString());
    verify(executor.executorService, timeout(5000))
        .saveErrorTrace(eq("tenant-1"), eq("inject-1"), eq("agent-device-1#a"), message.capture());
    assertThat(message.getValue()).contains("stuck-1");
    assertThat(executor.cancelledBusy).isEmpty();
    assertThat(executor.sent).isEmpty();
  }

  @Test
  @DisplayName("Ends the agent in error when the device stays busy after the cancel")
  void given_deviceStillBusyAfterCancel_should_giveUp() {
    // Arrange
    executor.busyLimit = Duration.ofMillis(100);
    executor.busyTimes("device-1", Integer.MAX_VALUE);
    executor.busySession = busySession(true);
    executor.cancelFreesDevice = false;

    // Act
    executor.dispatch(inject(), List.of(agentAction("device-1")));

    // Assert
    verify(executor.executorService, timeout(5000))
        .saveErrorTrace(eq("tenant-1"), eq("inject-1"), eq("agent-device-1"), anyString());
    assertThat(executor.cancelledBusy).containsExactly("stuck-1");
  }

  @Test
  @DisplayName("Gives up the device after one more limit when the cancel itself fails")
  void given_cancelOfBusySessionFails_should_giveUpAfterTheNextLimit() {
    // Arrange
    executor.busyLimit = Duration.ofMillis(100);
    executor.busyTimes("device-1", Integer.MAX_VALUE);
    executor.busySession = busySession(true);
    executor.cancelBusyFails = true;

    // Act
    executor.dispatch(inject(), List.of(agentAction("device-1")));

    // Assert
    verify(executor.executorService, timeout(5000))
        .saveErrorTrace(eq("tenant-1"), eq("inject-1"), eq("agent-device-1"), anyString());
    assertThat(executor.cancelledBusy).containsExactly("stuck-1");
    assertThat(executor.sent).isEmpty();
  }

  @Test
  @DisplayName("Gives up the device past the limit when the EDR cannot tell what keeps it busy")
  void given_unreadableBusySession_should_giveUpWithoutCancel() {
    // Arrange
    executor.busyLimit = Duration.ofMillis(100);
    executor.busyTimes("device-1", Integer.MAX_VALUE);
    executor.busyActionFails = true;

    // Act
    executor.dispatch(inject(), List.of(agentAction("device-1")));

    // Assert
    ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
    verify(executor.executorService, timeout(5000))
        .saveErrorTrace(eq("tenant-1"), eq("inject-1"), eq("agent-device-1"), message.capture());
    assertThat(message.getValue()).doesNotContain("active action");
    assertThat(executor.cancelledBusy).isEmpty();
  }

  @Test
  @DisplayName("Names the busy session without a start time when the EDR gives none")
  void given_busySessionWithoutStart_should_traceWithoutItsStart() {
    // Arrange
    executor.busyWarning = Duration.ofMillis(50);
    executor.busyTimes("device-1", Integer.MAX_VALUE);
    executor.busySession =
        new BatchExecutorContextService.BusyAction("stuck-1", "InProgress", null, false);

    // Act
    executor.dispatch(inject(), List.of(agentAction("device-1")));

    // Assert
    ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
    verify(executor.executorService, timeout(5000))
        .saveWaitingTrace(eq("tenant-1"), eq("inject-1"), eq("agent-device-1"), message.capture());
    assertThat(message.getValue())
        .contains("(active action stuck-1, InProgress, not requested by OpenAEV)");
  }

  @Test
  @DisplayName("Without an EDR override, nothing keeps a device busy and the wait is unbounded")
  void given_edrWithoutBusyOverrides_should_useTheDefaults() {
    // Arrange
    BatchExecutorContextService<String> plain =
        new BatchExecutorContextService<>() {
          @Override
          protected String executorName() {
            return "plain";
          }

          @Override
          protected ExecutorService executorService() {
            return executor.executorService;
          }

          @Override
          protected String newAction(Injector injector, Inject inject, Agent agent, String token) {
            return agent.getExternalReference();
          }

          @Override
          protected Optional<String> send(String action) {
            return Optional.empty();
          }

          @Override
          protected String deviceId(String action) {
            return action;
          }

          @Override
          protected Integer batchSize() {
            return null;
          }
        };

    try {
      // Act
      plain.cancelBusyAction("stuck-1");

      // Assert
      assertThat(plain.busyAction("device-1")).isEmpty();
      assertThat(plain.busyLimit()).isEmpty();
      assertThat(plain.busyWarning()).isEqualTo(Duration.ofMinutes(2));
    } finally {
      plain.shutdown();
    }
  }

  private static BatchExecutorContextService.BusyAction busySession(boolean openAev) {
    return new BatchExecutorContextService.BusyAction(
        "stuck-1", "InProgress", "2026-12-11T08:00:00Z", openAev);
  }

  static Stream<Arguments> reportFailures() {
    return Stream.of(
        Arguments.of("database down", new DataAccessResourceFailureException("x"), 2),
        Arguments.of("no transaction", new CannotCreateTransactionException("x"), 2),
        Arguments.of("queue closed", new ShutdownSignalException(false, false, null, null), 2),
        Arguments.of("queue down", new UncheckedIOException(new IOException("x")), 2),
        Arguments.of("inject already ended", new DataIntegrityViolationException("x"), 1));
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
        .saveErrorTrace(any(), any(), any(), any());

    // Act
    executor.dispatch(inject(), List.of(agentAction("device-1")));

    // Assert
    verify(executor.executorService, after(300).times(reports))
        .saveErrorTrace(eq("tenant-1"), eq("inject-1"), eq("agent-device-1"), anyString());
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
        .saveErrorTrace(eq("tenant-1"), eq("inject-1"), eq("agent-device-2"), anyString());
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.sent.contains("device-3"));
    assertThat(executor.attempts("device-2")).isZero();
  }

  @Test
  @DisplayName("On a stop, ends the agents not sent yet in error and never sends them")
  void given_stopDuringSend_should_notSendStoppedAgents() {
    // Arrange
    executor.heldDevice = "device-1";
    executor.dispatch(inject(), List.of(agentAction("device-1"), agentAction("device-2")));
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.attempts("device-1") == 1);

    // Act
    executor.shutdown();
    executor.release.countDown();

    // Assert
    verify(executor.executorService, timeout(5000))
        .saveErrorTrace(eq("tenant-1"), eq("inject-1"), eq("agent-device-2"), anyString());
    verify(executor.executorService, after(300).never())
        .saveErrorTrace(any(), any(), eq("agent-device-1"), any());
    assertThat(executor.attempts("device-2")).isZero();
  }

  @Test
  @DisplayName("Still dispatches every action when the configured batch size is null")
  void given_nullBatchSize_should_sendAll() {
    // Arrange
    executor.configuredBatchSize = null;

    // Act
    executor.dispatchCleanup(List.of("device-1", "device-2", "device-3"));

    // Assert
    await().atMost(Duration.ofSeconds(5)).until(() -> executor.sent.size() == 3);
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

  private static class FakeExecutor extends BatchExecutorContextService<String> {

    private Integer configuredBatchSize = 2;
    // When true, the EDR runs each action until the test marks it finished or failed.
    private boolean followActions;
    private Duration timeLimit = Duration.ofMinutes(1);
    // The send to this device waits until the test releases it.
    private volatile String heldDevice;
    private final CountDownLatch release = new CountDownLatch(1);
    private final Set<String> finished = ConcurrentHashMap.newKeySet();
    private final Set<String> notRunActions = ConcurrentHashMap.newKeySet();
    private final Set<String> unreadableActions = ConcurrentHashMap.newKeySet();
    private final Set<String> pendingActions = ConcurrentHashMap.newKeySet();
    private final Set<String> cancelled = ConcurrentHashMap.newKeySet();
    private volatile boolean cancelFails;
    private volatile boolean cancelRefused;
    private volatile boolean defaultCancel;
    private final AtomicInteger cancelBusyTimes = new AtomicInteger();
    private final AtomicInteger cancelCalls = new AtomicInteger();
    // What keeps the devices busy, the busy sessions cancelled, the limits.
    private volatile BusyAction busySession;
    private volatile boolean cancelFreesDevice = true;
    private volatile boolean cancelBusyFails;
    private volatile boolean busyActionFails;
    private final Queue<String> cancelledBusy = new ConcurrentLinkedQueue<>();
    private volatile Duration busyLimit;
    private volatile Duration busyWarning = Duration.ofMinutes(1);

    private final Map<String, Integer> busyLeft = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> attempts = new ConcurrentHashMap<>();
    private final Map<String, RuntimeException> failures = new ConcurrentHashMap<>();
    private final Queue<String> sent = new ConcurrentLinkedQueue<>();
    private final ExecutorService executorService = mock(ExecutorService.class);

    FakeExecutor() {
      when(executorService.getSendDeadline()).thenAnswer(i -> Instant.now().plus(timeLimit));
    }

    // A stop interrupts the scheduler thread: like a real HTTP call, the send still goes on.
    private void waitForRelease() {
      while (true) {
        try {
          release.await();
          return;
        } catch (InterruptedException e) {
          // keep waiting
        }
      }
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
      if (device.equals(heldDevice)) {
        waitForRelease();
      }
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
    protected ActionStatus actionStatus(String edrActionId) {
      if (unreadableActions.contains(edrActionId)) {
        throw refused(edrActionId);
      }
      if (notRunActions.contains(edrActionId)) {
        return new ActionStatus(ActionState.NOT_RUN, "expired");
      }
      if (pendingActions.contains(edrActionId)) {
        return new ActionStatus(ActionState.PENDING, "pending");
      }
      return new ActionStatus(
          finished.contains(edrActionId) ? ActionState.ENDED : ActionState.RUNNING, null);
    }

    @Override
    protected void cancel(String edrActionId) {
      if (defaultCancel) {
        super.cancel(edrActionId);
        return;
      }
      cancelCalls.incrementAndGet();
      if (cancelRefused) {
        throw refused(edrActionId);
      }
      if (cancelBusyTimes.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
        throw new ExecutorBusyException("busy", "test");
      }
      cancelled.add(edrActionId);
      if (cancelFails) {
        throw new IllegalStateException("cancel refused");
      }
    }

    @Override
    protected Optional<BusyAction> busyAction(String action) {
      if (busyActionFails) {
        throw new IllegalStateException("EDR unreachable");
      }
      return Optional.ofNullable(busySession);
    }

    @Override
    protected void cancelBusyAction(String actionId) {
      cancelledBusy.add(actionId);
      if (cancelBusyFails) {
        throw new IllegalStateException("cancel refused");
      }
      if (cancelFreesDevice) {
        busyLeft.replaceAll((device, left) -> 0);
      }
    }

    @Override
    protected Optional<Duration> busyLimit() {
      return Optional.ofNullable(busyLimit);
    }

    @Override
    Duration busyWarning() {
      return busyWarning;
    }

    // "device-1#a" is the action "a" on the device "device-1".
    @Override
    protected String deviceId(String action) {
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
    protected String executorName() {
      return "fake";
    }

    @Override
    protected String newAction(Injector injector, Inject inject, Agent agent, String token) {
      return agent.getExternalReference();
    }
  }
}
