package io.openaev.scheduler.jobs;

import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Step;
import io.openaev.database.model.StepDelayQueue;
import io.openaev.database.model.Workflow;
import io.openaev.rest.exception.ChainingException;
import io.openaev.service.chaining.StepDelayQueueService;
import io.openaev.service.chaining.StepEventService;
import io.openaev.service.chaining.StepService;
import io.openaev.service.chaining.WorkflowEndService;
import io.openaev.service.chaining.WorkflowService;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.quartz.DisallowConcurrentExecution;
import org.quartz.Job;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
@DisallowConcurrentExecution
public class QueueChainingJob implements Job {
  private final StepDelayQueueService stepDelayQueueService;
  private final StepService stepService;
  private final WorkflowService workflowService;
  private final TenantScopedTransaction tenantTx;
  private final StepEventService stepEventService;
  private final EntityManager entityManager;

  /** Periodically processes the next eligible step from the delay queue. */
  @Override
  public void execute(JobExecutionContext jobExecutionContext) throws JobExecutionException {
    // Pop and process inside the same transaction so that if processing fails, the DELETE is
    // rolled back and the entry is not lost. The transaction is opened through the tenant-aware
    // primitive rather than a raw TransactionTemplate, which is what background jobs are required
    // to use, and it starts at allTenants() because popNextPerWorkflowRun legitimately spans
    // tenants. Each entry then narrows the scope to its own tenant below.
    // The runs of the entries popped without a ready step, with their tenant: evaluated once the
    // pop is committed, since a step that depends on the entry's template (DEPEND_ON) waits while
    // it
    // is queued, and no step event would come to evaluate the run again.
    List<Map.Entry<Workflow, String>> toEvaluate = new ArrayList<>();
    tenantTx.execute(
        TxCtx.allTenants(),
        () -> {
          List<StepDelayQueue> stepsDelayQueue = stepDelayQueueService.popNextToProcess();
          if (stepsDelayQueue.isEmpty()) return;

          log.info(
              "[Chaining] QueueChainingJob: processing {} delayed step(s)", stepsDelayQueue.size());

          for (StepDelayQueue stepDelayQueue : stepsDelayQueue) {
            // popNextPerWorkflowRun spans workflow runs and therefore tenants, while this job runs
            // in ONE transaction so a processing failure rolls the DELETE back. The scope moves per
            // entry to the entry's tenant, for the reads the inspector rewrites.
            //
            // Without this the whole transaction has no scope, and createReadySteps reaches
            // ScopeService.getValidAssets -> assetService.assets(ids) on the activated assets
            // table. That returns empty, expandTargetBatches takes its "scope resolves to no asset"
            // branch, and the delayed inject fires with no per-asset target. No exception, no log.
            // The tenant is the one the entry names: its column is NOT NULL and the insert reads it
            // from the run, so no entry reaches this point without one.
            String tenantId = stepDelayQueue.getTenant().getId();
            // The previous entry's changes are written before its scope is left, whether it
            // succeeded or failed: flushed later, under this entry's tenant, an update of the
            // previous tenant's row matches nothing on an active table and fails the whole pass.
            entityManager.flush();
            tenantTx.setScopeOnCurrentTransaction(TxCtx.forTenant(tenantId));

            // Guard: ignore if workflow run has already ended (e.g. timeout).
            if (workflowService.isWorkflowEnded(stepDelayQueue.getWorkflowRun().getId())) {
              log.warn(
                  "[Chaining] Ignoring step {} because workflow run {} has ended.",
                  stepDelayQueue.getId(),
                  stepDelayQueue.getWorkflowRun().getId());
              log.warn(
                  "[Chaining] Deleting all delayed steps for workflow run {} as it has ended.",
                  stepDelayQueue.getWorkflowRun().getId());
              stepDelayQueueService.deleteAllByWorkflowRun(
                  stepDelayQueue.getWorkflowRun(),
                  WorkflowEndService.WORKFLOW_END_CAUSE.NO_MORE_PROGRESS);
              continue;
            }

            try {
              // Create new READY step(s) from the template.
              // Rate limiting is handled inside createReadySteps at the batch level:
              // batches that exceed the rate limit are re-pushed into the delay queue.
              List<Step> readySteps =
                  stepService.createReadySteps(
                      stepDelayQueue.getStepTemplate(),
                      stepDelayQueue.getWorkflowRun(),
                      stepDelayQueue.getInput());

              stepService.enqueueReadySteps(readySteps, stepDelayQueue.getWorkflowRun());
              if (readySteps.isEmpty()) {
                toEvaluate.add(Map.entry(stepDelayQueue.getWorkflowRun(), tenantId));
              }
            } catch (ChainingException e) {
              log.error("[Chaining] Delay consume failed : {}", e.getMessage(), e);
              // A ready step that could not be published was ended: nothing else will wake the
              // steps that depend on its template.
              toEvaluate.add(Map.entry(stepDelayQueue.getWorkflowRun(), tenantId));
            }
          }
        });
    for (Map.Entry<Workflow, String> run : toEvaluate) {
      stepEventService.evaluateAfterCommit(run.getKey(), run.getValue(), "a delayed step");
    }
  }
}
