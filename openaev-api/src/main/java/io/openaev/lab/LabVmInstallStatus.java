package io.openaev.lab;

/** Where the installation of a lab VM stands. */
public enum LabVmInstallStatus {
  CREATING,
  PROVISIONING,
  INSTALLING,
  WAITING_AGENT,
  READY,
  FAILED
}
