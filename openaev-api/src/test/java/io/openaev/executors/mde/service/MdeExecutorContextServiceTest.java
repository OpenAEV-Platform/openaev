package io.openaev.executors.mde.service;

import static io.openaev.utils.fixtures.MdeMachineActionFixture.createMachineAction;
import static io.openaev.utils.fixtures.MdeMachineActionFixture.createOpenAevInProgressMachineAction;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.openaev.config.OpenAEVConfig;
import io.openaev.executors.ExecutorService;
import io.openaev.executors.mde.client.MdeExecutorClient;
import io.openaev.executors.mde.config.MdeExecutorConfig;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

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

    @Test
    @DisplayName("Gives no date for an unreadable one, so the session is never stale")
    void given_unreadableDate_should_giveNoDate() {
      // Arrange
      when(client.openLiveResponseActions("device-1"))
          .thenReturn(List.of(createOpenAevInProgressMachineAction("action-1", "not-a-date")));

      // Act & Assert
      assertThat(service.openActions("device-1"))
          .extracting(Object::toString)
          .singleElement()
          .asString()
          .contains("createdAt=null");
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
