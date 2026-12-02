package io.openaev.database.model.lab;

/**
 * Where an atomic testing runs, as picked in the launch dialog. Only the lab modes are stored, on a
 * {@link LabRun}: an atomic testing that no lab run points at runs on its real assets.
 */
public enum LabRunMode {
  /** The atomic testing's own targets: the behavior before disposable labs. */
  REAL_ASSETS,
  /** Persistent lab VMs, tagged {@code lab}, picked by the user. */
  LAB_VMS,
  /** The dry run: VMs created for the run and deleted at its end. */
  DISPOSABLE_VMS,
}
