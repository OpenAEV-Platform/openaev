package io.openaev.database.model.remediation;

/** Whether a patch fixes the weakness that the action exploits. */
public enum RemediationPatchStatus {
  PATCH,
  // No patch can exist, for example when the action abuses a normal feature of the system. The
  // remediation then gives the reason.
  NO_PATCH
}
