package io.openaev.migration;

import static io.openaev.migration.MigrationTestHelper.contextOn;
import static io.openaev.migration.MigrationTestHelper.withConnection;
import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Team;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.database.repository.TeamRepository;
import io.openaev.database.repository.TenantRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.TeamFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.mockUser.WithMockUser;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * Verifies, on the live schema, that a team player who is a member of no tenant, as an import made
 * them, becomes a member of the tenant of each team they play in and keeps their links, while a
 * player who is a member of other tenants only leaves the team and its audience. The test
 * transaction rolls back what it touches.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("Migration V6_20261204100000000: team players outside the team's tenant")
class RemoveTeamPlayersOutsideTeamTenantMigrationTest extends IntegrationTest {

  @Autowired private V6_20261204100000000__Remove_team_players_outside_team_tenant migration;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private UserRepository userRepository;
  @Autowired private TeamRepository teamRepository;
  @Autowired private ExerciseRepository exerciseRepository;

  private String tenantA;
  private String tenantB;
  private String teamA;
  private String teamB;
  private String simulationA;

  @BeforeEach
  void seedTwoTenantsWithATeamEach() throws Exception {
    tenantA = tenantHelper.createTenant("team-players-a").getId();
    tenantB = tenantHelper.createTenant("team-players-b").getId();
    teamA = saveTeam(tenantA);
    teamB = saveTeam(tenantB);
    Exercise simulation = ExerciseFixture.createDefaultExercise();
    simulation.setTenant(new Tenant(tenantA));
    simulationA = exerciseRepository.save(simulation).getId();
    entityManager.flush();
  }

  @Nested
  @DisplayName("Player of no tenant, as an import created them")
  class PlayerOfNoTenant {

    @Test
    @DisplayName("given_playerOfNoTenantInTeamsOfTwoTenants_should_joinBothTenantsAndKeepTheLinks")
    void given_playerOfNoTenantInTeamsOfTwoTenants_should_joinBothTenantsAndKeepTheLinks() {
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
    void given_playerOfAnotherTenantOnly_should_leaveTheTeamAndItsAudience() {
      // Arrange
      String playerId = saveUser();
      tenantRepository.addUserToTenant(playerId, tenantB);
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
    void given_memberOfTheTeamTenant_should_keepEverything() {
      // Arrange
      String playerId = saveUser();
      tenantRepository.addUserToTenant(playerId, tenantA);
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

  /** A rerun changes nothing: the second run finds every player of a team in its tenant. */
  private void runMigrationTwice() {
    withConnection(entityManager, connection -> migration.migrate(contextOn(connection)));
    withConnection(entityManager, connection -> migration.migrate(contextOn(connection)));
  }

  private String saveTeam(String tenantId) {
    Team team = TeamFixture.createTeamWithName("team-players-" + UUID.randomUUID());
    team.setTenant(new Tenant(tenantId));
    return teamRepository.save(team).getId();
  }

  /** A platform user who is a member of no tenant. */
  private String saveUser() {
    String email = "team-player-" + UUID.randomUUID() + "@test.invalid";
    String id = userRepository.save(UserFixture.getUser("Team", "Player", email)).getId();
    entityManager.flush();
    return id;
  }

  private void link(String userId, String teamId) {
    update("INSERT INTO users_teams (user_id, team_id) VALUES (?, ?)", userId, teamId);
  }

  private void addToAudience(String userId) {
    update(
        "INSERT INTO exercises_teams_users (exercise_id, team_id, user_id) VALUES (?, ?, ?)",
        simulationA,
        teamA,
        userId);
  }

  private List<String> tenantsOf(String userId) {
    return column("SELECT tenant_id FROM users_tenants WHERE user_id = ?", userId);
  }

  private List<String> teamsOf(String userId) {
    return column("SELECT team_id FROM users_teams WHERE user_id = ?", userId);
  }

  private List<String> audienceTeamsOf(String userId) {
    return column("SELECT team_id FROM exercises_teams_users WHERE user_id = ?", userId);
  }

  private void update(String sql, String... parameters) {
    withConnection(
        entityManager,
        connection -> {
          try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
              statement.setString(i + 1, parameters[i]);
            }
            statement.executeUpdate();
          }
        });
  }

  /** Raw JDBC on the test connection: the statement inspector never rewrites it. */
  private List<String> column(String sql, String... parameters) {
    List<String> values = new ArrayList<>();
    withConnection(
        entityManager,
        connection -> {
          try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
              statement.setString(i + 1, parameters[i]);
            }
            try (ResultSet resultSet = statement.executeQuery()) {
              while (resultSet.next()) {
                values.add(resultSet.getString(1));
              }
            }
          }
        });
    return values;
  }
}
