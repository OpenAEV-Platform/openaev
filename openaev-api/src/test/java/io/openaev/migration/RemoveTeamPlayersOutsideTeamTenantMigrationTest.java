package io.openaev.migration;

import static io.openaev.migration.MigrationTestHelper.migrate;
import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Team;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.database.repository.TeamRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.TeamFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.mockUser.WithMockUser;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Verifies, on the live schema, that a team player who is a member of no tenant, as an import made
 * them, becomes a member of the tenant of each team they play in and keeps their links, while a
 * player who is a member of other tenants only leaves the team and its audience.
 *
 * <p>Not {@code @Transactional}: the migration commits one range at a time on its own autocommit
 * connection. The tenants are removed with their teams and simulation after the class, and the
 * users with them.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@WithMockUser(isAdmin = true)
@DisplayName("Migration V6_20261204100000000: team players outside the team's tenant")
class RemoveTeamPlayersOutsideTeamTenantMigrationTest extends IntegrationTest {

  /** One page a batch, no pause, a short lock timeout: deterministic and fast for tests. */
  private final V6_20261211100000000__Remove_team_players_outside_team_tenant small =
      new V6_20261211100000000__Remove_team_players_outside_team_tenant(1L, 0, "200ms", 50);

  @Autowired private V6_20261211100000000__Remove_team_players_outside_team_tenant migration;
  @Autowired private DataSource dataSource;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private UserRepository userRepository;
  @Autowired private TeamRepository teamRepository;
  @Autowired private ExerciseRepository exerciseRepository;

  private String tenantA;
  private String tenantB;
  private String teamA;
  private String teamB;
  private String simulationA;
  // Users are platform rows: they are not removed with the tenants.
  private final List<String> createdUserIds = new ArrayList<>();

  @BeforeEach
  void seedTwoTenantsWithATeamEach() throws Exception {
    // Created here, not in @BeforeAll: tenant creation enrols the mock user, created per test
    if (tenantA == null) {
      tenantA = tenantHelper.createTenant("team-players-a").getId();
      tenantB = tenantHelper.createTenant("team-players-b").getId();
      teamA = saveTeam(tenantA);
      teamB = saveTeam(tenantB);
      simulationA =
          tenantTx.execute(
              TxCtx.forTenant(tenantA),
              () -> {
                Exercise simulation = ExerciseFixture.createDefaultExercise();
                simulation.setTenant(new Tenant(tenantA));
                return exerciseRepository.save(simulation).getId();
              });
    }
  }

  @AfterAll
  void deleteTheTenantsAndUsers() {
    tenantHelper.deleteCommittedTenants(tenantA, tenantB);
    userRepository.deleteAllById(createdUserIds);
  }

  @Test
  @DisplayName("The migration does not ask Flyway for a wrapping transaction")
  void given_migration_should_runOutsideATransaction() {
    // Act + Assert
    assertThat(migration.canExecuteInTransaction()).isFalse();
  }

  @Nested
  @DisplayName("Player of no tenant, as an import created them")
  class PlayerOfNoTenant {

    @Test
    @DisplayName("given_playerOfNoTenantInTeamsOfTwoTenants_should_joinBothTenantsAndKeepTheLinks")
    void given_playerOfNoTenantInTeamsOfTwoTenants_should_joinBothTenantsAndKeepTheLinks()
        throws Exception {
      // Arrange
      String playerId = saveUser();
      link(playerId, teamA);
      link(playerId, teamB);
      addToAudience(playerId);

      // Act
      runMigrationTwice();

      // Assert
      assertThat(tenantsOf(playerId)).containsExactlyInAnyOrder(tenantA, tenantB);
      assertThat(teamsOf(playerId)).containsExactlyInAnyOrder(teamA, teamB);
      assertThat(audienceTeamsOf(playerId)).containsExactly(teamA);
    }
  }

  @Nested
  @DisplayName("Player of another tenant only")
  class PlayerOfAnotherTenant {

    @Test
    @DisplayName("given_playerOfAnotherTenantOnly_should_leaveTheTeamAndItsAudience")
    void given_playerOfAnotherTenantOnly_should_leaveTheTeamAndItsAudience() throws Exception {
      // Arrange
      String playerId = saveUser();
      tenantHelper.attachUserToTenant(playerId, tenantB);
      link(playerId, teamA);
      addToAudience(playerId);

      // Act
      runMigrationTwice();

      // Assert
      assertThat(tenantsOf(playerId)).containsExactly(tenantB);
      assertThat(teamsOf(playerId)).isEmpty();
      assertThat(audienceTeamsOf(playerId)).isEmpty();
    }
  }

  @Nested
  @DisplayName("Player of the team's tenant")
  class PlayerOfTheTeamTenant {

    @Test
    @DisplayName("given_memberOfTheTeamTenant_should_keepEverything")
    void given_memberOfTheTeamTenant_should_keepEverything() throws Exception {
      // Arrange
      String playerId = saveUser();
      tenantHelper.attachUserToTenant(playerId, tenantA);
      link(playerId, teamA);
      addToAudience(playerId);

      // Act
      runMigrationTwice();

      // Assert
      assertThat(tenantsOf(playerId)).containsExactly(tenantA);
      assertThat(teamsOf(playerId)).containsExactly(teamA);
      assertThat(audienceTeamsOf(playerId)).containsExactly(teamA);
    }
  }

  // -- Helpers --

  /** Walked one page at a time; a rerun changes nothing. */
  private void runMigrationTwice() throws Exception {
    try (Connection connection = dataSource.getConnection()) {
      migrate(small, connection);
      migrate(small, connection);
    }
  }

  private String saveTeam(String tenantId) {
    return tenantTx.execute(
        TxCtx.forTenant(tenantId),
        () -> {
          Team team = TeamFixture.createTeamWithName("team-players-" + UUID.randomUUID());
          team.setTenant(new Tenant(tenantId));
          return teamRepository.save(team).getId();
        });
  }

  /** A platform user who is a member of no tenant. */
  private String saveUser() {
    String email = "team-player-" + UUID.randomUUID() + "@test.invalid";
    String id = userRepository.save(UserFixture.getUser("Team", "Player", email)).getId();
    createdUserIds.add(id);
    return id;
  }

  private void link(String userId, String teamId) {
    jdbc.update("INSERT INTO users_teams (team_id, user_id) VALUES (?, ?)", teamId, userId);
  }

  private void addToAudience(String userId) {
    jdbc.update(
        "INSERT INTO exercises_teams_users (exercise_id, team_id, user_id) VALUES (?, ?, ?)",
        simulationA,
        teamA,
        userId);
  }

  private List<String> tenantsOf(String userId) {
    return jdbc.queryForList(
        "SELECT tenant_id FROM users_tenants WHERE user_id = ?", String.class, userId);
  }

  private List<String> teamsOf(String userId) {
    return jdbc.queryForList(
        "SELECT team_id FROM users_teams WHERE user_id = ?", String.class, userId);
  }

  private List<String> audienceTeamsOf(String userId) {
    return jdbc.queryForList(
        "SELECT team_id FROM exercises_teams_users WHERE user_id = ?", String.class, userId);
  }
}
