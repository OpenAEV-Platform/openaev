package io.openaev.executors.mde.service;

import static io.openaev.utils.fixtures.MdeMachineActionFixture.OPENAEV_REQUESTOR;
import static io.openaev.utils.fixtures.MdeMachineActionFixture.createMachineAction;
import static io.openaev.utils.fixtures.MdeMachineActionFixture.createOpenAevInProgressMachineAction;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.openaev.config.OpenAEVConfig;
import io.openaev.executors.ExecutorService;
import io.openaev.executors.mde.client.MdeExecutorClient;
import io.openaev.executors.mde.config.MdeExecutorConfig;
import io.openaev.executors.mde.model.MdeMachineAction;
import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class MdeExecutorContextServiceTest {

  private final MdeExecutorConfig config = mock(MdeExecutorConfig.class);
  private final MdeExecutorClient client = mock(MdeExecutorClient.class);
  private final MdeExecutorContextService service =
      new MdeExecutorContextService(
          config, client, mock(ExecutorService.class), mock(OpenAEVConfig.class));

  @Nested
  @DisplayName("Open actions")
  class OpenActions {

    @Test
    @DisplayName("Reads the state, the date and whether OpenAEV started each open session")
    void given_openSessions_should_mapThem() {
      // Arrange
      when(client.openLiveResponseActions("device-1"))
          .thenReturn(
              List.of(
                  createOpenAevInProgressMachineAction("action-1", "2026-12-11T05:09:00Z"),
                  createMachineAction(
                      "action-2", "Pending", "2026-12-11T06:00:00Z", "Analyst investigation")));

      // Act & Assert
      // The record type is protected in another package: compared through its text.
      assertThat(service.openActions("device-1"))
          .extracting(Object::toString)
          .containsExactly(
              "OpenAction[id=action-1, state=RUNNING, createdAt=2026-12-11T05:09:00Z,"
                  + " startedByOpenAev=true]",
              "OpenAction[id=action-2, state=PENDING, createdAt=2026-12-11T06:00:00Z,"
                  + " startedByOpenAev=false]");
    }

    static Stream<Arguments> requestors() {
      return Stream.of(
          Arguments.of("none set", null, OPENAEV_REQUESTOR, true),
          Arguments.of("blank", " ", "analyst@example.com", true),
          Arguments.of("matching", OPENAEV_REQUESTOR, OPENAEV_REQUESTOR, true),
          Arguments.of("other", OPENAEV_REQUESTOR, "analyst@example.com", false));
    }

    @ParameterizedTest(name = "requestor {0}")
    @MethodSource("requestors")
    @DisplayName("Checks the requestor of a session with the OpenAEV comment, when one is set")
    void given_configuredRequestor_should_matchItWithTheSession(
        String name, String configured, String sessionRequestor, boolean startedByOpenAev) {
      // Arrange
      when(config.getRequestor()).thenReturn(configured);
      MdeMachineAction session =
          createOpenAevInProgressMachineAction("action-1", "2026-12-11T05:09:00Z");
      session.setRequestor(sessionRequestor);
      when(client.openLiveResponseActions("device-1")).thenReturn(List.of(session));

      // Act & Assert
      assertThat(service.openActions("device-1"))
          .extracting(Object::toString)
          .singleElement()
          .asString()
          .contains("startedByOpenAev=" + startedByOpenAev);
    }

    @ParameterizedTest(name = "{0}")
    @NullSource
    @ValueSource(strings = {"not-a-date"})
    @DisplayName("Gives no date for a missing or unreadable one, so the session is never stale")
    void given_missingOrUnreadableDate_should_giveNoDate(String creationDateTimeUtc) {
      // Arrange
      when(client.openLiveResponseActions("device-1"))
          .thenReturn(
              List.of(createOpenAevInProgressMachineAction("action-1", creationDateTimeUtc)));

      // Act & Assert
      assertThat(service.openActions("device-1"))
          .extracting(Object::toString)
          .singleElement()
          .asString()
          .contains("createdAt=null");
    }

    @Test
    @DisplayName("Cancels a stale session through the MDE client")
    void given_staleSession_should_cancelItWithTheClient() {
      // Act
      service.cancelStale("action-1");

      // Assert
      verify(client).cancelStale("action-1");
    }
  }

  @Nested
  @DisplayName("Stale action age")
  class StaleActionAge {

    @Test
    @DisplayName("Uses the stale threshold of the connector")
    void given_threshold_should_useIt() {
      // Arrange
      when(config.getStalePendingThresholdMinutes()).thenReturn(45);

      // Act & Assert
      assertThat(service.staleActionAge()).isEqualTo(Duration.ofMinutes(45));
    }

    @Test
    @DisplayName("Falls back to the default threshold when none is set")
    void given_noThreshold_should_useTheDefault() {
      // Arrange
      when(config.getStalePendingThresholdMinutes()).thenReturn(null);

      // Act & Assert
      assertThat(service.staleActionAge())
          .isEqualTo(Duration.ofMinutes(MdeExecutorConfig.DEFAULT_STALE_PENDING_THRESHOLD_MINUTES));
    }
  }
}
