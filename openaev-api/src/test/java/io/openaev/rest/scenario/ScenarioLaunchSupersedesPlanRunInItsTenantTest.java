package io.openaev.rest.scenario;

import static io.openaev.rest.scenario.ScenarioApi.SCENARIO_URI;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantContext;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.autonomous.AutonomousRun;
import io.openaev.database.model.autonomous.AutonomousRunStatus;
import io.openaev.database.repository.autonomous.AutonomousRunRepository;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.WorkflowFixture;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.fixtures.composers.WorkflowComposer;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.DefaultTenantScopeTestListener;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * A manual launch of a chained scenario of a tenant that is not the default one removes the plan
 * simulation of its planned autonomous run, in that scenario's tenant.
 *
 * <p>The call is sent on the non-prefixed route by a caller who is a member of the default tenant
 * and of the scenario's tenant, so its request scope holds both. Only the scenario's own plan
 * simulation and run go away: a simulation of the same tenant that no run owns, and a simulation of
 * the default tenant, stay.
 *
 * <p>The production active tables are armed, so the class follows what production enforces.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@DisplayName("A manual launch removes the plan simulation of the scenario's run in its tenant")
class ScenarioLaunchSupersedesPlanRunInItsTenantTest extends IntegrationTest {

  @Autowired private MockMvc mvc;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private WorkflowComposer workflowComposer;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private AutonomousRunRepository autonomousRunRepository;
  @Autowired private EntityManager manager;

  private String scenarioTenant;

  // A chained scenario launch is an Enterprise Edition feature.
  @MockitoBean private EnterpriseEditionService enterpriseEditionService;

  @BeforeEach
  void before() {
    when(enterpriseEditionService.isEnterpriseLicenseInactive(any())).thenReturn(false);
    when(enterpriseEditionService.isLicenseActive(any())).thenReturn(true);
    scenarioComposer.reset();
    workflowComposer.reset();
    exerciseComposer.reset();
  }

  private record Rows(
      Scenario scenario,
      AutonomousRun run,
      Exercise planSimulation,
      Exercise otherSimulationOfItsTenant,
      Exercise simulationOfTheDefaultTenant) {}

  /**
   * A chained scenario of a second tenant, carrying a planned plan-mode run and the simulation of
   * that plan, next to two simulations the run does not own.
   */
  private Rows chainedScenarioOfASecondTenantWithAPlannedRun() throws Exception {
    String tenantB = tenantHelper.createTenant("launch-plan-run").getId();
    tenantHelper.attachCurrentUserToTenant(tenantB);

    Scenario scenarioTemplate = ScenarioFixture.createDefaultCrisisScenario();
    scenarioTemplate.setTenant(new Tenant(tenantB));
    ScenarioComposer.Composer scenario = scenarioComposer.forScenario(scenarioTemplate);
    workflowComposer
        .forWorkflow(WorkflowFixture.getDefaultWorkflowTemplate())
        .withScenario(scenario)
        .persist();

    Exercise plan = inTenant(tenantB, "plan simulation");
    Exercise other = inTenant(tenantB, "simulation no run owns");
    Exercise ofDefault = inTenant(Tenant.DEFAULT_TENANT_UUID, "simulation of the default tenant");

    AutonomousRun run = new AutonomousRun();
    run.setTenant(new Tenant(tenantB));
    run.setObjective("a planned run a manual launch must supersede");
    run.setStatus(AutonomousRunStatus.PLANNED);
    run.setPlanMode(true);
    run.setScenarioId(scenario.get().getId());
    run.setSimulationId(plan.getId());
    autonomousRunRepository.save(run);

    manager.flush();
    manager.clear();
    return new Rows(scenario.get(), run, plan, other, ofDefault);
  }

  private Exercise inTenant(String tenantId, String name) {
    Exercise simulation = ExerciseFixture.createDefaultExercise();
    simulation.setName(name);
    simulation.setTenant(new Tenant(tenantId));
    return exerciseComposer.forExercise(simulation).persist().get();
  }

  /** The request thread of the non-prefixed route carries no ambient tenant. */
  private static void clearAmbientTenant() {
    TenantContext.clearCurrentTenant();
    assertThat(TenantContext.getCurrentTenant()).isEqualTo(Tenant.DEFAULT_TENANT_UUID);
  }

  private long count(String table, String column, String id) {
    DefaultTenantScopeTestListener.setAmbientScope(manager, scopeOfBothTenants());
    return ((Number)
            manager
                .createNativeQuery("SELECT count(*) FROM " + table + " WHERE " + column + " = :id")
                .setParameter("id", id)
                .getSingleResult())
        .longValue();
  }

  private String scopeOfBothTenants() {
    return Tenant.DEFAULT_TENANT_UUID + "," + scenarioTenant;
  }

  @Nested
  @DisplayName("Launch")
  class Launch {

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName(
        "given a scope of several tenants should remove only the plan simulation of the run")
    void given_scopeOfSeveralTenants_should_removeOnlyThePlanSimulationOfTheRun() throws Exception {
      // Arrange
      Rows rows = chainedScenarioOfASecondTenantWithAPlannedRun();
      scenarioTenant = rows.scenario().getTenant().getId();
      clearAmbientTenant();

      // Act
      mvc.perform(
              post(SCENARIO_URI + "/" + rows.scenario().getId() + "/exercise/running").with(csrf()))
          .andExpect(status().isOk());

      // Assert
      assertThat(count("exercises", "exercise_id", rows.planSimulation().getId())).isZero();
      assertThat(count("autonomous_runs", "autonomous_run_id", rows.run().getId())).isZero();
      assertThat(count("exercises", "exercise_id", rows.otherSimulationOfItsTenant().getId()))
          .isEqualTo(1);
      assertThat(count("exercises", "exercise_id", rows.simulationOfTheDefaultTenant().getId()))
          .isEqualTo(1);
    }
  }
}
