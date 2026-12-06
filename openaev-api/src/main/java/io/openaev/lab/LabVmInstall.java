package io.openaev.lab;

/**
 * The installation of one lab VM, kept in memory by {@link LabVmService}: its endpoint once the
 * agent has registered, why it failed otherwise.
 */
public record LabVmInstall(
    String name, LabVmInstallStatus status, LabVmDetails details, String endpointId, String error) {

  LabVmInstall moveTo(LabVmInstallStatus next) {
    return new LabVmInstall(name, next, details, endpointId, error);
  }

  LabVmInstall ready(String endpoint) {
    return new LabVmInstall(name, LabVmInstallStatus.READY, details, endpoint, null);
  }

  LabVmInstall failed(String reason) {
    return new LabVmInstall(name, LabVmInstallStatus.FAILED, details, endpointId, reason);
  }
}
