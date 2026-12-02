package io.openaev.lab;

/** Where the installation of a lab VM stands. */
public enum LabVmInstallStatus {
  CREATING,
  INSTALLING,
  WAITING_AGENT,
  READY,
  FAILED
}
