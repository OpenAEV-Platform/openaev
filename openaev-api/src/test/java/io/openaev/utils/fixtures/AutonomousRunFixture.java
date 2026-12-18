package io.openaev.utils.fixtures;

import io.openaev.database.model.Tenant;
import io.openaev.database.model.autonomous.AutonomousRun;
import io.openaev.database.model.autonomous.AutonomousRunStatus;

public class AutonomousRunFixture {

  public static AutonomousRun createRunningRun(Tenant tenant, String simulationId) {
    AutonomousRun run = new AutonomousRun();
    run.setTenant(tenant);
    run.setObjective("Autonomous run objective");
    run.setStatus(AutonomousRunStatus.RUNNING);
    run.setSimulationId(simulationId);
    return run;
  }
}
