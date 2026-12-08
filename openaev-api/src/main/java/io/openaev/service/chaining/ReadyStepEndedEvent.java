package io.openaev.service.chaining;

import io.openaev.database.model.Workflow;

/**
 * A READY step was moved to END after the queue refused its event: no event of its own will wake
 * the steps that depend on it, so its workflow run must be evaluated.
 *
 * @param workflowRun the run of the ended step
 * @param tenantId the tenant of the run
 * @param stepId the ended step, for the logs
 */
public record ReadyStepEndedEvent(Workflow workflowRun, String tenantId, String stepId) {}
