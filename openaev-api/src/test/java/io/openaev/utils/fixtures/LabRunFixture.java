package io.openaev.utils.fixtures;

import io.openaev.database.model.Tenant;
import io.openaev.database.model.lab.LabRun;
import io.openaev.database.model.lab.LabRunMode;
import io.openaev.database.model.lab.LabRunStatus;

public class LabRunFixture {

  private LabRunFixture() {}

  public static LabRun createDefaultLabRun(LabRunMode mode, LabRunStatus status) {
    LabRun labRun = new LabRun();
    labRun.setMode(mode);
    labRun.setStatus(status);
    labRun.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    return labRun;
  }
}
