package io.openaev.rest.inject.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.config.OpenAEVConfig;
import io.openaev.rest.helper.queue.executor.BatchExecutionTraceExecutor;
import io.openaev.rest.inject.form.InjectExecutionCallback;
import io.openaev.rest.inject.form.InjectExecutionInput;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.scheduler.TenantScopedJobRunner;
import io.openaev.service.PreviewFeatureService;
import io.openaev.service.RabbitmqService;
import io.openaev.service.inject.BatchingInjectStatusService;
import io.openaev.service.queue.BatchQueueService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class InjectExecutionCallbackServiceTest {

  @Mock private InjectService injectService;
  @Mock private InjectExecutionService injectExecutionService;
  @Mock private BatchExecutionTraceExecutor batchExecutionTraceExecutor;
  @Mock private BatchingInjectStatusService batchingInjectStatusService;
  @Mock private RabbitmqService rabbitmqService;
  @Mock private OpenAEVConfig openAEVConfig;
  @Mock private ObjectMapper objectMapper;
  @Mock private PreviewFeatureService previewFeatureService;
  @Mock private TenantScopedJobRunner tenantScopedJobRunner;
  @Mock private BatchQueueService<InjectExecutionCallback> injectTraceQueue;

  private final InjectExecutionInput input = new InjectExecutionInput();
  private InjectExecutionCallbackService service;

  @BeforeEach
  void setUp() {
    service =
        new InjectExecutionCallbackService(
            injectService,
            injectExecutionService,
            batchExecutionTraceExecutor,
            batchingInjectStatusService,
            rabbitmqService,
            openAEVConfig,
            objectMapper,
            previewFeatureService,
            tenantScopedJobRunner);
    service.setInjectTraceQueueService(injectTraceQueue);
  }

  @Test
  @DisplayName("Queues a platform result without checking the agent or opening a transaction")
  void given_queue_should_publishPlatformResult() throws Exception {
    // Arrange
    when(previewFeatureService.isFeatureEnabled(PreviewFeature.LEGACY_INGESTION_EXECUTION_TRACE))
        .thenReturn(false);

    // Act
    service.recordPlatformCallback("tenant-1", "inject-1", "agent-1", input);

    // Assert
    verify(injectTraceQueue)
        .publish(
            argThat(
                callback ->
                    "inject-1".equals(callback.getInjectId())
                        && "agent-1".equals(callback.getAgentId())
                        && callback.getInjectExecutionInput() == input));
    verifyNoInteractions(injectService, tenantScopedJobRunner);
  }

  @Test
  @DisplayName("Records a platform result in the inject's tenant on legacy ingestion")
  void given_legacyIngestion_should_recordInInjectTenant() throws Exception {
    // Arrange
    when(previewFeatureService.isFeatureEnabled(PreviewFeature.LEGACY_INGESTION_EXECUTION_TRACE))
        .thenReturn(true);
    doAnswer(
            invocation -> {
              invocation.<Runnable>getArgument(1).run();
              return null;
            })
        .when(tenantScopedJobRunner)
        .runInTenant(eq("tenant-1"), any());

    // Act
    service.recordPlatformCallback("tenant-1", "inject-1", "agent-1", input);

    // Assert
    verify(injectExecutionService).handleInjectExecutionCallback("inject-1", "agent-1", input);
    verifyNoInteractions(injectService, injectTraceQueue);
  }

  @Test
  @DisplayName("Stops the inject trace queue when the context closes")
  void given_contextCloses_should_stopQueue() throws Exception {
    // Act
    service.stopQueue();

    // Assert
    verify(injectTraceQueue).stop();
  }

  @Test
  @DisplayName("Closes the context without a queue when no inject trace queue is configured")
  void given_noQueue_should_closeWithoutStopping() throws Exception {
    // Arrange
    service.setInjectTraceQueueService(null);

    // Act
    service.stopQueue();

    // Assert
    verifyNoInteractions(injectTraceQueue);
  }
}
