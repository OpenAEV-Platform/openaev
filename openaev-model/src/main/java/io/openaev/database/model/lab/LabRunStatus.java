package io.openaev.database.model.lab;

import java.util.EnumSet;
import java.util.Set;

/**
 * The steps of a lab run. A {@link LabRunMode#DISPOSABLE_VMS} run goes through every step; a {@link
 * LabRunMode#LAB_VMS} run has no VM to create or delete and goes from {@link #RUNNING} to {@link
 * #DONE}. {@link #FAILED} can follow any step.
 */
public enum LabRunStatus {
  CREATING,
  INSTALLING,
  WAITING_AGENTS,
  RUNNING,
  DESTROYING,
  DONE,
  FAILED;

  /**
   * The steps of a run that still holds its VMs: they count in the quota and lock their lab VMs.
   */
  public static final Set<LabRunStatus> OPEN =
      EnumSet.of(CREATING, INSTALLING, WAITING_AGENTS, RUNNING, DESTROYING);
}
