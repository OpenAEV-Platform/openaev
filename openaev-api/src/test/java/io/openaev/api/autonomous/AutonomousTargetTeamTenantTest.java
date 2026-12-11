package io.openaev.api.autonomous;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.api.autonomous.dto.AutonomousTargetTeamResult;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.audit.BaseEvent;
import io.openaev.database.model.Team;
import io.openaev.database.model.Tenant;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.security.token.XtmJwksExtractor;
import io.openaev.service.autonomous.AutonomousRunService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;

/**
 * Wrapping people in a team of a run enables them on the run's simulation, which is read in the
 * tenant of the run: on the non-prefixed callback route, and under a scope of that tenant alone.
 *
 * <p>Not transactional: the callback opens its own transactions, so the rows are committed and
 * removed with their tenant.
 */
@RecordApplicationEvents
@WithMockUser(isAdmin = true)
@DisplayName(
    "wrapping people in a team of a run enables them on the simulation of the run's tenant")
class AutonomousTargetTeamTenantTest extends IntegrationTest {

  private static final String TARGET_TEAMS =
      AutonomousRunApi.AUTONOMOUS_URI + "/{runId}/target-teams";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private AutonomousRunService autonomousRunService;
  @Autowired private ApplicationEvents applicationEvents;

  // The endpoint is EE-gated; the mock's license checks default to "active" (Mockito false).
  @MockitoBean private EnterpriseEditionService enterpriseEditionService;

  private String tenantB;
  private String simulationOfB;
  private String runOfB;
  private String playerOfB;

  @BeforeEach
  void seedARunOfTenantBWithItsSimulationAndAPlayer() throws Exception {
    // Arrange
    tenantB = tenantHelper.createTenantWithCurrentUser("target-team-b").getId();
    assertThat(tenantB).isNotEqualTo(Tenant.DEFAULT_TENANT_UUID);
    simulationOfB = insertSimulation(tenantB);
    runOfB = insertRunningRun(tenantB, simulationOfB);
    playerOfB = insertPlayer(tenantB);
  }

  @AfterEach
  void deleteTheTenantAndWhatItHolds() {
    tenantHelper.deleteCommittedTenants(tenantB);
    jdbc.update("DELETE FROM users WHERE user_id = ?", playerOfB);
  }

  @Nested
  @DisplayName("non-prefixed callback route")
  class CallbackRoute {

    @Test
    @DisplayName("given_serviceIdentityAndARunOfTenantB_should_enableThePlayerOnTheSimulationOfB")
    void given_serviceIdentityAndARunOfTenantB_should_enableThePlayerOnTheSimulationOfB()
        throws Exception {
      // Act
      mvc.perform(
              post(TARGET_TEAMS, runOfB)
                  .requestAttr(XtmJwksExtractor.CROSS_PLATFORM_ATTRIBUTE, Boolean.TRUE)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"player_ids\":[\"" + playerOfB + "\"]}")
                  .with(csrf()))
          .andExpect(status().isOk());

      // Assert
      assertThat(playersEnabledOn(simulationOfB)).containsExactly(playerOfB);
    }

    @Test
    @DisplayName("given_serviceIdentityAndARunOfTenantB_should_writeTheTeamAndItsEventsInTenantB")
    void given_serviceIdentityAndARunOfTenantB_should_writeTheTeamAndItsEventsInTenantB()
        throws Exception {
      // Arrange: only the events of the callback count, not the ones of the seeding
      applicationEvents.clear();

      // Act
      mvc.perform(
              post(TARGET_TEAMS, runOfB)
                  .requestAttr(XtmJwksExtractor.CROSS_PLATFORM_ATTRIBUTE, Boolean.TRUE)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"player_ids\":[\"" + playerOfB + "\"]}")
                  .with(csrf()))
          .andExpect(status().isOk());

      // Assert: the row and every event of the callback carry the tenant of the run
      assertThat(
              jdbc.queryForList(
                  "SELECT t.tenant_id FROM teams t JOIN exercises_teams et ON et.team_id = t.team_id"
                      + " WHERE et.exercise_id = ?",
                  String.class,
                  simulationOfB))
          .containsExactly(tenantB);
      List<BaseEvent> events = applicationEvents.stream(BaseEvent.class).toList();
      assertThat(events).anyMatch(event -> event.getInstance() instanceof Team);
      assertThat(events)
          .allSatisfy(
              event -> {
                assertThat(event.getTenantId()).isEqualTo(tenantB);
                assertThat(event.isTenantAttributed()).isTrue();
              });
    }
  }

  @Nested
  @DisplayName("scope of the run's tenant alone")
  class ScopeOfTheRunTenantAlone {

    @Test
    @DisplayName(
        "given_aScopeOfTenantBAloneAndARunOfTenantB_should_enableThePlayerOnTheSimulationOfB")
    void given_aScopeOfTenantBAloneAndARunOfTenantB_should_enableThePlayerOnTheSimulationOfB() {
      // Act
      tenantTx.execute(
          TxCtx.forTenant(tenantB),
          () ->
              autonomousRunService.ensureTargetTeam(runOfB, List.of(playerOfB), null, null, null));

      // Assert
      assertThat(playersEnabledOn(simulationOfB)).containsExactly(playerOfB);
    }
  }

  @Nested
  @DisplayName("people and team of another tenant")
  class PeopleAndTeamOfAnotherTenant {

    private String tenantA;
    private String playerOfAOnly;

    @BeforeEach
    void seedAPlayerOfTenantAOnly() throws Exception {
      // Arrange
      tenantA = tenantHelper.createTenant("target-team-a").getId();
      playerOfAOnly = insertPlayer(tenantA);
    }

    @AfterEach
    void deleteTenantAAndItsPlayer() {
      tenantHelper.deleteCommittedTenants(tenantA);
      jdbc.update("DELETE FROM users WHERE user_id = ?", playerOfAOnly);
    }

    @Test
    @DisplayName("given_aPlayerOfBAndAPlayerOfAOnly_should_wrapAndEnableThePlayerOfBOnly")
    void given_aPlayerOfBAndAPlayerOfAOnly_should_wrapAndEnableThePlayerOfBOnly() {
      // Act
      AutonomousTargetTeamResult result =
          tenantTx.execute(
              TxCtx.forTenant(tenantB),
              () ->
                  autonomousRunService.ensureTargetTeam(
                      runOfB, List.of(playerOfB, playerOfAOnly), null, null, null));

      // Assert
      assertThat(result.getPlayerIds()).containsExactly(playerOfB);
      assertThat(
              jdbc.queryForList(
                  "SELECT user_id FROM users_teams WHERE team_id = ?",
                  String.class,
                  result.getTeamId()))
          .containsExactly(playerOfB);
      assertThat(playersEnabledOn(simulationOfB)).containsExactly(playerOfB);
    }

    @Test
    @DisplayName("given_aTeamOfTenantA_should_refuseItAndLeaveItUntouched")
    void given_aTeamOfTenantA_should_refuseItAndLeaveItUntouched() {
      // Arrange
      String teamOfA = UUID.randomUUID().toString();
      jdbc.update(
          "INSERT INTO teams (team_id, team_name, tenant_id) VALUES (?, ?, ?)",
          teamOfA,
          "target-team-of-a-" + teamOfA,
          tenantA);

      // Act + Assert: under a scope of both tenants, the team of A is readable, so only the lookup
      // keyed on the run's tenant refuses it
      assertThatThrownBy(
              () ->
                  tenantTx.execute(
                      TxCtx.forTenants(List.of(tenantA, tenantB)),
                      () ->
                          autonomousRunService.ensureTargetTeam(
                              runOfB, List.of(playerOfB), null, teamOfA, null)))
          .isInstanceOfSatisfying(
              ResponseStatusException.class,
              e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
      assertThat(
              jdbc.queryForList(
                  "SELECT user_id FROM users_teams WHERE team_id = ?", String.class, teamOfA))
          .isEmpty();
      assertThat(playersEnabledOn(simulationOfB)).isEmpty();
    }
  }

  // Seeded over JDBC with an explicit tenant_id, past the statement inspector.
  private String insertSimulation(String tenantId) {
    String id = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO exercises (exercise_id, exercise_name, tenant_id) VALUES (?, ?, ?)",
        id,
        "target-team-simulation-" + id,
        tenantId);
    return id;
  }

  private String insertRunningRun(String tenantId, String simulationId) {
    String id = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO autonomous_runs (autonomous_run_id, tenant_id, autonomous_run_objective,"
            + " autonomous_run_status, autonomous_run_simulation_id)"
            + " VALUES (?, ?, 'Own the domain', 'RUNNING', ?)",
        id,
        tenantId,
        simulationId);
    return id;
  }

  private String insertPlayer(String tenantId) {
    String id = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO users (user_id, user_email, user_admin, user_status)"
            + " VALUES (?, ?, false, 1)",
        id,
        "target-team-" + id + "@openaev.test");
    jdbc.update("INSERT INTO users_tenants (user_id, tenant_id) VALUES (?, ?)", id, tenantId);
    return id;
  }

  private List<String> playersEnabledOn(String simulationId) {
    return jdbc.queryForList(
        "SELECT user_id FROM exercises_teams_users WHERE exercise_id = ?",
        String.class,
        simulationId);
  }
}
