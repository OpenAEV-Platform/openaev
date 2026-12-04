package io.openaev.executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.openaev.config.OpenAEVConfig;
import io.openaev.executors.BatchExecutorContextService.ActionState;
import io.openaev.executors.sentinelone.client.SentinelOneExecutorClient;
import io.openaev.executors.sentinelone.config.SentinelOneExecutorConfig;
import io.openaev.executors.sentinelone.service.SentinelOneExecutorContextService;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

// In the base package: the action state is only visible from here.
class SentinelOneActionStateTest {

  private final SentinelOneExecutorClient client = mock(SentinelOneExecutorClient.class);
  private final BatchExecutorContextService<?> edr =
      new SentinelOneExecutorContextService(
          mock(SentinelOneExecutorConfig.class),
          client,
          mock(ExecutorService.class),
          mock(OpenAEVConfig.class));

  @ParameterizedTest(name = "{0} → {1}")
  @CsvSource({
    "completed, ENDED",
    "partially_completed, ENDED",
    "failed, NOT_RUN",
    "canceled, NOT_RUN",
    "expired, NOT_RUN",
    "in_progress, RUNNING"
  })
  @DisplayName("Reads the SentinelOne task status as an action state")
  void given_taskStatus_should_giveActionState(String status, ActionState expected) {
    // Arrange
    when(client.scriptStatus("task-1")).thenReturn(Optional.of(status));

    // Act & Assert
    assertEquals(expected, edr.actionStatus("task-1").state());
  }

  @Test
  @DisplayName("Frees the device when SentinelOne does not know the task")
  void given_unknownTask_should_beEnded() {
    // Arrange
    when(client.scriptStatus("task-1")).thenReturn(Optional.empty());

    // Act & Assert
    assertEquals(ActionState.ENDED, edr.actionStatus("task-1").state());
  }
}
