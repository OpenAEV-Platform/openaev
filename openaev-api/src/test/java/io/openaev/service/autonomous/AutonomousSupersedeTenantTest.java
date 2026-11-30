package io.openaev.service.autonomous;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantContext;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Tenant;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.xtmone.XtmOneClient;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * A normal launch of a scenario removes the plan simulation of its settled run, read in the tenant
 * of the scenario whatever the ambient tenant is.
 *
 * <p>Not transactional: the removal runs in a transaction of its own, so the rows are committed and
 * removed with their tenant.
 */
@WithMockUser(isAdmin = true)
@DisplayName("superseding a settled run removes its plan simulation in the scenario's tenant")
class AutonomousSupersedeTenantTest extends IntegrationTest {

  @Autowired private JdbcTemplate jdbc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private AutonomousRunService autonomousRunService;

  @MockitoBean private XtmOneClient xtmOneClient;

  private String tenantB;
  private String scenarioOfB;
  private String planSimulationOfB;
  private String runOfB;

  @BeforeEach
  void seedASettledPlanRunOfTenantB() throws Exception {
    // Arrange
    tenantB = tenantHelper.createTenant("supersede-b").getId();
    scenarioOfB = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO scenarios (scenario_id, scenario_name, tenant_id) VALUES (?, ?, ?)",
        scenarioOfB,
        "supersede-" + scenarioOfB,
        tenantB);
    planSimulationOfB = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO exercises (exercise_id, exercise_name, tenant_id) VALUES (?, ?, ?)",
        planSimulationOfB,
        "supersede-" + planSimulationOfB,
        tenantB);
    runOfB = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO autonomous_runs (autonomous_run_id, tenant_id, autonomous_run_objective,"
            + " autonomous_run_status, autonomous_run_plan_mode, autonomous_run_scenario_id,"
            + " autonomous_run_simulation_id) VALUES (?, ?, 'Own the domain', 'PLANNED', true, ?, ?)",
        runOfB,
        tenantB,
        scenarioOfB,
        planSimulationOfB);
    TenantContext.clearCurrentTenant();
    assertThat(TenantContext.getCurrentTenant()).isEqualTo(Tenant.DEFAULT_TENANT_UUID);
  }

  @AfterEach
  void deleteTheTenant() {
    tenantHelper.deleteCommittedTenants(tenantB);
    TenantContext.clearCurrentTenant();
  }

  @Test
  @DisplayName("given_settledPlanRunOfTenantBAndNoAmbientTenant_should_deleteItsPlanSimulation")
  void given_settledPlanRunOfTenantBAndNoAmbientTenant_should_deleteItsPlanSimulation() {
    // Arrange
    TxCtx scopeOfB = TxCtx.forTenant(tenantB);

    // Act
    tenantTx.execute(
        scopeOfB,
        () -> {
          autonomousRunService.supersedeSettledRunOnManualLaunch(scopeOfB, scenarioOfB);
          return null;
        });

    // Assert
    assertThat(count("exercises", "exercise_id", planSimulationOfB)).isZero();
    assertThat(count("autonomous_runs", "autonomous_run_id", runOfB)).isZero();
  }

  private long count(String table, String column, String id) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM " + table + " WHERE " + column + " = ?", Long.class, id);
  }
}
