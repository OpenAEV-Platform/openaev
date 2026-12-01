package io.openaev.executors.mde.model;

import io.openaev.database.model.Agent;
import java.time.Instant;
import lombok.Data;

@Data
public class MdeAction {

  private Agent agent;
  private String scriptName;
  private String commandEncoded;

  /** The inject this action runs, so a send that never ran can be reported on it. */
  private String injectId;

  /** The inject's tenant, the scope the failure report is written in. */
  private String tenantId;

  /** After this instant the action is given up and reported in error on the inject. */
  private Instant deadline;
}
