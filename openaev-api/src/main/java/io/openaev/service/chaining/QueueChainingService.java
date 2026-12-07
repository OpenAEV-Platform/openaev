package io.openaev.service.chaining;

import static io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.config.OpenAEVConfig;
import io.openaev.database.model.Step;
import io.openaev.database.model.Workflow;
import io.openaev.database.repository.StepRepository;
import io.openaev.database.repository.WorkflowRepository;
import io.openaev.service.RabbitmqService;
import io.openaev.service.queue.BatchQueueService;
import io.openaev.service.queue.QueueExecution;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.time.Instant;
import java.util.concurrent.TimeoutException;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** Service managing the queue system used for the chaining */
@Slf4j
@RequiredArgsConstructor
@Service
public class QueueChainingService {

  private final RabbitmqService rabbitmqService;
  private final OpenAEVConfig openAEVConfig;
  private final ObjectMapper objectMapper;
  private final StepRepository stepRepository;
  private final WorkflowRepository workflowRepository;

  @Setter private BatchQueueService<StepEvent> readyQueueService;
  @Setter private BatchQueueService<ExternalUpdateEvent> updateQueueService;

  /**
   * Configure the queue at startup
   *
   * @throws IOException in case there is an error while creating the queues
   * @throws TimeoutException in case the configuration for the queue isn't there
   */
  @PostConstruct
  public void init() throws IOException, TimeoutException {
    if (openAEVConfig.getQueueConfig().get("workflows-ready") == null) {
      throw new RuntimeException(
          "workflows-ready configuration is missing. Please refer to the documentation");
    }

    if (openAEVConfig.getQueueConfig().get("workflows-update") == null) {
      throw new RuntimeException(
          "workflows-update configuration is missing. Please refer to the documentation");
    }

    // Initializing the queue to manage tasks to schedule
    readyQueueService =
        rabbitmqService.createBatchQueueService(
            StepEvent.class,
            null,
            objectMapper,
            openAEVConfig.getQueueConfig().get("workflows-ready"),
            DEFAULT_TENANT_UUID);

    // Initializing the queue to manage update event from external sources
    updateQueueService =
        rabbitmqService.createBatchQueueService(
            ExternalUpdateEvent.class,
            null,
            objectMapper,
            openAEVConfig.getQueueConfig().get("workflows-update"),
            DEFAULT_TENANT_UUID);
  }

  @PreDestroy
  public void destroy() throws IOException, TimeoutException {
    if (readyQueueService != null) {
      readyQueueService.stop();
    }

    if (updateQueueService != null) {
      updateQueueService.stop();
    }
  }

  /**
   * Send a ready event in the ready queue for a given step execution
   *
   * @param stepExecution the step execution to set to ready
   * @param workflowRun the workflow associated with the run of the step
   * @throws IOException in case there is an error while sending the event
   */
  public void readyStep(Step stepExecution, Workflow workflowRun) throws IOException {
    publishReadyEvent(newReadyEvent(stepExecution, workflowRun));
  }

  /**
   * Build the ready event {@link #readyStep} publishes, without publishing it, so that a producer
   * can stamp it inside the transaction that creates the step and publish it once that transaction
   * is committed.
   *
   * @param stepExecution the step execution to set to ready
   * @param workflowRun the workflow associated with the run of the step
   * @return the event, stamped with the run's tenant read in the current scope
   */
  public StepEvent newReadyEvent(Step stepExecution, Workflow workflowRun) {
    StepEvent event = new StepEvent();
    event.setStepId(stepExecution.getId());
    event.setWorkflowId(workflowRun.getId());
    event.setTenantId(tenantIdOfWorkflow(workflowRun));
    event.setEmissionDate(Instant.now().toEpochMilli());
    return event;
  }

  /**
   * Publish a ready event built by {@link #newReadyEvent}.
   *
   * @param event the event to publish
   * @throws IOException in case there is an error while sending the event
   */
  public void publishReadyEvent(StepEvent event) throws IOException {
    log.info("[Chaining] PUBLISH STEP READY : {}", event.getStepId());
    readyQueueService.publish(event);
  }

  /**
   * Server-side tenant source for a ready event: the workflow row's own tenant, read with a
   * projection query (not lazy entity navigation), for a run owned by a simulation or a scenario
   * alike. It needs no Hibernate session, so it is correct on any thread (the request thread, the
   * chaining worker, or a scheduler such as {@code QueueChainingJob}). {@code workflows} is
   * tenant-active, so the read follows the transaction's scope (see {@link
   * WorkflowRepository#findTenantIdByWorkflowId}): it is the run's own tenant when the producer
   * runs in it, which every producer of a ready event does. Null when no row is visible, either
   * because the workflow does not exist or because the producer's scope does not cover its tenant;
   * the consumer then falls back to the default tenant rather than failing (#6357), so a producer
   * scoped elsewhere would send the event to the wrong tenant instead of refusing it.
   */
  private String tenantIdOfWorkflow(Workflow workflowRun) {
    if (workflowRun == null || workflowRun.getId() == null) {
      return null;
    }
    return workflowRepository.findTenantIdByWorkflowId(workflowRun.getId()).orElse(null);
  }

  /**
   * Send an external update event in the update queue for a given step
   *
   * @param stepRunId the step execution to update
   * @throws IOException in case there is an error while sending the event
   */
  public void updateStep(String stepRunId) throws IOException {
    log.info("[Chaining] PUBLISH STEP UPDATE : {}", stepRunId);
    updateQueueService.publish(newUpdateEvent(stepRunId));
  }

  /**
   * Build the external update event {@link #updateStep} publishes for a given step, without
   * publishing it, so that an event the queue refused can be sent again later with the tenant it
   * was built with, whatever the scope of the caller that resends it.
   *
   * @param stepRunId the step execution to update
   * @return the event, stamped with the step's tenant read in the current scope
   */
  public ExternalUpdateEvent newUpdateEvent(String stepRunId) {
    ExternalUpdateEvent event = new ExternalUpdateEvent();
    event.setStepId(stepRunId);
    event.setTenantId(tenantIdOfStep(stepRunId));
    event.setEmissionDate(Instant.now().toEpochMilli());
    return event;
  }

  /**
   * Server-side tenant for update-event stamping: the step row's own tenant, read with a projection
   * query that touches no lazy association, so it needs no open session (the update-event producer
   * runs on a request, scheduler or queue thread via {@code WorkflowUpdateEventAspect}). {@code
   * steps} is tenant-active, so the read follows the transaction's scope (see {@link
   * StepRepository#findTenantIdByStepId}); {@link WorkflowUpdateEventPublisher} is what puts that
   * scope on the step's own tenant before calling here, whatever scope the caller's transaction
   * runs in. Null when no row is visible, either because the step does not exist or because the
   * scope does not cover its tenant; the consumer then falls back to the default tenant (#6357), so
   * an unscoped producer would send the event to the wrong tenant rather than refusing it.
   * Symmetric with {@link #tenantIdOfWorkflow} used by {@link #readyStep}.
   */
  private String tenantIdOfStep(String stepId) {
    return stepRepository.findTenantIdByStepId(stepId).orElse(null);
  }

  /**
   * Re-publish an existing ready event back into the ready queue (e.g. after a transactional
   * failure). The caller is responsible for incrementing the retry count before calling this
   * method.
   *
   * @param event the event to re-publish
   * @throws IOException in case there is an error while sending the event
   */
  public void republishReadyEvent(StepEvent event) throws IOException {
    log.info(
        "[Chaining] RE-PUBLISH STEP READY (retry {}): {}",
        event.getRetryCount(),
        event.getStepId());
    readyQueueService.publish(event);
  }

  /**
   * Re-publish an existing update event back into the update queue (e.g. after an end()
   * completion-check failure). The caller is responsible for incrementing the retry count before
   * calling this method.
   *
   * @param event the event to re-publish
   * @throws IOException in case there is an error while sending the event
   */
  public void republishUpdateEvent(ExternalUpdateEvent event) throws IOException {
    log.info(
        "[Chaining] RE-PUBLISH STEP UPDATE (retry {}): {}",
        event.getRetryCount(),
        event.getStepId());
    updateQueueService.publish(event);
  }

  /**
   * Dynamically set a callback function for the ready queue
   *
   * @param callback function to call when receiving an event
   */
  public void setCallbackForReadyQueue(QueueExecution<StepEvent> callback) {
    readyQueueService.setQueueExecution(callback);
  }

  /**
   * Dynamically set a callback function for the external update queue
   *
   * @param callback function to call when receiving an event
   */
  public void setCallbackForExternalUpdateQueue(QueueExecution<ExternalUpdateEvent> callback) {
    updateQueueService.setQueueExecution(callback);
  }
}
