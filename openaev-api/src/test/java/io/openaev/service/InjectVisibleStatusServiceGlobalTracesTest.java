package io.openaev.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.openaev.database.model.ExecutionStatus;
import io.openaev.database.model.ExecutionTraceAction;
import io.openaev.database.model.ExecutionTraceStatus;
import io.openaev.database.repository.ExecutionTraceRepository;
import io.openaev.service.InjectVisibleStatusService.StoredStatus;
import io.openaev.service.InjectVisibleStatusService.VisibleStatus;
import io.openaev.service.stream.StreamClearanceService;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("InjectVisibleStatusService shows the global traces of an inject to its reader")
class InjectVisibleStatusServiceGlobalTracesTest {

  private static final String INJECT = "inject";
  private static final String AGENTFUL_INJECT = "agentful-inject";

  @Mock private ExecutionTraceRepository executionTraceRepository;
  @Mock private StreamClearanceService streamClearanceService;

  private InjectVisibleStatusService service;

  @BeforeEach
  void setUp() {
    service = new InjectVisibleStatusService(executionTraceRepository, streamClearanceService);
  }

  /** A COMPLETE trace of the given target, as the repository returns it. */
  private static Object[] completeTraceOf(String injectId, String agentId) {
    return new Object[] {
      injectId, ExecutionTraceAction.COMPLETE, ExecutionTraceStatus.EXECUTED, agentId, null
    };
  }

  @Nested
  @DisplayName("With marking filtering off")
  class FilteringOff {

    @Test
    @DisplayName(
        "given no filtering, should show the global traces of every inject, without a read")
    void given_noFiltering_should_showGlobalTraces_without_reading_traces() {
      // Arrange
      when(streamClearanceService.isFiltering()).thenReturn(false);
      Map<String, StoredStatus> stored =
          Map.of(INJECT, new StoredStatus(ExecutionStatus.PENDING, 2));

      // Act
      Map<String, VisibleStatus> visible =
          service.visibleStatusesWithGlobalTraces(stored, Set.of());

      // Assert
      assertThat(visible.get(INJECT)).isEqualTo(new VisibleStatus(ExecutionStatus.PENDING, true));
      verify(executionTraceRepository, never()).findCompleteTracesByInjectIds(any());
    }
  }

  @Nested
  @DisplayName("With marking filtering on")
  class FilteringOn {

    @BeforeEach
    void filtering() {
      lenient().when(streamClearanceService.isFiltering()).thenReturn(true);
    }

    @Test
    @DisplayName(
        "given an inject dispatched to agents, should show its global traces without reading traces")
    void given_injectThroughAgents_should_showGlobalTraces_without_reading_traces() {
      // Arrange
      Map<String, StoredStatus> stored =
          Map.of(AGENTFUL_INJECT, new StoredStatus(ExecutionStatus.PENDING, 3));

      // Act
      Map<String, VisibleStatus> visible =
          service.visibleStatusesWithGlobalTraces(stored, Set.of(AGENTFUL_INJECT));

      // Assert
      assertThat(visible.get(AGENTFUL_INJECT).showsGlobalTraces()).isTrue();
      verify(executionTraceRepository, never()).findCompleteTracesByInjectIds(any());
    }

    @Test
    @DisplayName(
        "given a reader missing one of the expected targets, should hide the global traces")
    void given_missingTarget_should_hideGlobalTraces() {
      // Arrange
      when(executionTraceRepository.findCompleteTracesByInjectIds(Set.of(INJECT)))
          .thenReturn(List.<Object[]>of(completeTraceOf(INJECT, "agent-1")));
      Map<String, StoredStatus> stored =
          Map.of(INJECT, new StoredStatus(ExecutionStatus.PENDING, 2));

      // Act
      Map<String, VisibleStatus> visible =
          service.visibleStatusesWithGlobalTraces(stored, Set.of());

      // Assert
      assertThat(visible.get(INJECT).showsGlobalTraces()).isFalse();
    }

    @Test
    @DisplayName("given a reader seeing every expected target, should show the global traces")
    void given_everyTargetVisible_should_showGlobalTraces() {
      // Arrange
      when(executionTraceRepository.findCompleteTracesByInjectIds(Set.of(INJECT)))
          .thenReturn(
              List.<Object[]>of(
                  completeTraceOf(INJECT, "agent-1"), completeTraceOf(INJECT, "agent-2")));
      Map<String, StoredStatus> stored =
          Map.of(INJECT, new StoredStatus(ExecutionStatus.EXECUTED, 2));

      // Act
      Map<String, VisibleStatus> visible =
          service.visibleStatusesWithGlobalTraces(stored, Set.of());

      // Assert
      assertThat(visible.get(INJECT)).isEqualTo(new VisibleStatus(ExecutionStatus.EXECUTED, true));
    }
  }
}
