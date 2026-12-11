package io.openaev.service.chaining;

import io.openaev.database.model.Workflow;
import java.util.List;

/** READY steps of a run ended after the queue refused their events: the run must be evaluated. */
public record ReadyStepEndedEvent(Workflow workflowRun, String tenantId, List<String> stepIds) {}
