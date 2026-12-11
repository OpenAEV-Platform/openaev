package io.openaev.importer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.IntegrationTest;
import io.openaev.database.model.Capability;
import io.openaev.database.model.User;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.mockUser.WithMockUser;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.hibernate.Session;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

/**
 * The users and players an import names are platform identities: {@code users} has no tenant column
 * and a membership is a row of {@code users_tenants}. A simulation import writes into the tenant of
 * its parent, so a user it binds to a team or to a workflow rule is a member of that tenant, as for
 * a player created through the player API. The caller is a member of two tenants and names the
 * write tenant in {@code X-Tenant-Ids}, as the endpoint requires of a caller of several tenants.
 * The parent, hence the write tenant, is in A. Memberships are read back with raw JDBC on the test
 * connection.
 */
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("A simulation import resolves its users and players in the tenant it writes into")
class ImportUserWriteTenantTest extends IntegrationTest {

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private ExerciseRepository exerciseRepository;
  @Autowired private UserRepository userRepository;

  @MockitoBean private EnterpriseEditionService enterpriseEditionService;

  private final ObjectMapper mapper = new ObjectMapper();
  private SimulationExportTestHelper exports;
  private String tenantA;
  private String tenantB;

  @BeforeEach
  void seedTwoMemberTenants() throws Exception {
    tenantA = tenantHelper.createTenantWithCurrentUser("import-user-a").getId();
    tenantB = tenantHelper.createTenantWithCurrentUser("import-user-b").getId();
    exports = new SimulationExportTestHelper(mvc, exerciseRepository, entityManager);
    // A workflow import is an enterprise feature.
    Mockito.when(enterpriseEditionService.isEnterpriseLicenseInactive(Mockito.any()))
        .thenReturn(false);
  }

  @Nested
  @DisplayName("Workflow rule naming a player")
  class WorkflowPlayerRule {

    @Test
    @DisplayName("given_emailOfAMemberOfAnotherTenantOnly_should_attachThePlayerToTheWriteTenant")
    void given_emailOfAMemberOfAnotherTenantOnly_should_attachThePlayerToTheWriteTenant()
        throws Exception {
      // Arrange
      String parentId = exports.saveExercise(tenantA);
      User existing = saveUser("Bea", "Bravo", uniqueEmail(), tenantB);

      // Act
      importPlayerRule(parentId, UUID.randomUUID().toString(), existing.getEmail());

      // Assert
      assertThat(membershipsOf(existing.getEmail()))
          .as("an existing platform identity joins the write tenant, as through the player API")
          .containsExactlyInAnyOrder(tenantA, tenantB);
      assertThat(rulesNaming(existing.getId())).isEqualTo(1);
    }

    @Test
    @DisplayName("given_emailOfAMemberOfTheWriteTenant_should_bindThePlayerWithoutOtherMembership")
    void given_emailOfAMemberOfTheWriteTenant_should_bindThePlayerWithoutOtherMembership()
        throws Exception {
      // Arrange
      String parentId = exports.saveExercise(tenantA);
      User existing = saveUser("Alba", "Alpha", uniqueEmail(), tenantA);

      // Act
      importPlayerRule(parentId, UUID.randomUUID().toString(), existing.getEmail());

      // Assert
      assertThat(membershipsOf(existing.getEmail())).containsExactly(tenantA);
      assertThat(rulesNaming(existing.getId())).isEqualTo(1);
    }

    @Test
    @DisplayName(
        "given_displayNameOfAMemberOfAnotherTenantOnly_should_createAPlayerInTheWriteTenant")
    void given_displayNameOfAMemberOfAnotherTenantOnly_should_createAPlayerInTheWriteTenant()
        throws Exception {
      // Arrange
      String parentId = exports.saveExercise(tenantA);
      String firstname = "Name" + UUID.randomUUID().toString().substring(0, 8);
      User foreign = saveUser(firstname, "Foreigner", uniqueEmail(), tenantB);

      // Act
      importPlayerRule(parentId, UUID.randomUUID().toString(), firstname + " Foreigner");

      // Assert
      assertThat(membershipsOf(foreign.getEmail()))
          .as("a name is not an identity: the member of B is not pulled into A")
          .containsExactly(tenantB);
      assertThat(rulesNaming(foreign.getId())).isZero();
      assertThat(
              column(
                  "SELECT tenant_id FROM users_tenants ut JOIN users u ON u.user_id = ut.user_id"
                      + " WHERE u.user_firstname = ? AND u.user_id <> ?",
                  firstname,
                  foreign.getId()))
          .as("the rule is served by a new player of the write tenant")
          .containsExactly(tenantA);
    }

    @Test
    @DisplayName("given_idOfAMemberOfAnotherTenantOnly_should_createAPlayerInTheWriteTenant")
    void given_idOfAMemberOfAnotherTenantOnly_should_createAPlayerInTheWriteTenant()
        throws Exception {
      // Arrange
      String parentId = exports.saveExercise(tenantA);
      User foreign = saveUser("Ida", "Indigo", uniqueEmail(), tenantB);

      // Act
      importPlayerRule(parentId, foreign.getId(), null);

      // Assert
      assertThat(membershipsOf(foreign.getEmail()))
          .as("an id read in the import file does not pull a member of B into A")
          .containsExactly(tenantB);
      assertThat(rulesNaming(foreign.getId())).isZero();
    }

    @Test
    @DisplayName("given_idOfAMemberOfTheWriteTenant_should_bindThatPlayer")
    void given_idOfAMemberOfTheWriteTenant_should_bindThatPlayer() throws Exception {
      // Arrange
      String parentId = exports.saveExercise(tenantA);
      User member = saveUser("Ines", "Indigo", uniqueEmail(), tenantA);
      String usersBefore = column("SELECT count(*) FROM users").getFirst();

      // Act
      importPlayerRule(parentId, member.getId(), null);

      // Assert
      assertThat(rulesNaming(member.getId()))
          .as("the id of a member of the write tenant is resolved in that tenant")
          .isEqualTo(1);
      assertThat(membershipsOf(member.getEmail())).containsExactly(tenantA);
      assertThat(column("SELECT count(*) FROM users").getFirst())
          .as("no new player is created for an id that names a member")
          .isEqualTo(usersBefore);
    }

    @Test
    @DisplayName("given_sameNameOnlyRuleImportedIntoTwoTenants_should_giveEachTenantItsOwnPlayer")
    void given_sameNameOnlyRuleImportedIntoTwoTenants_should_giveEachTenantItsOwnPlayer()
        throws Exception {
      // Arrange
      String firstname = "Twin" + UUID.randomUUID().toString().substring(0, 8);
      String name = firstname + " Bravo";
      String parentOfB = exports.saveExercise(tenantB);
      String parentOfA = exports.saveExercise(tenantA);

      // Act
      importPlayerRule(parentOfB, UUID.randomUUID().toString(), name);
      List<String> playersOfB = playerIdsNamed(firstname);
      importPlayerRule(parentOfA, UUID.randomUUID().toString(), name);
      List<String> players = playerIdsNamed(firstname);

      // Assert
      assertThat(playersOfB).as("the import into B creates a player").hasSize(1);
      assertThat(players)
          .as("the import into A creates a player of its own")
          .hasSize(2)
          .containsAll(playersOfB);
      String playerOfA = players.stream().filter(id -> !playersOfB.contains(id)).findFirst().get();
      assertThat(membershipsOfUser(playersOfB.getFirst()))
          .as("the player created for B is not attached to A")
          .containsExactly(tenantB);
      assertThat(membershipsOfUser(playerOfA)).containsExactly(tenantA);
      assertThat(rulesNaming(playerOfA)).as("the rule of A is bound").isEqualTo(1);
      assertThat(rulesNaming(playersOfB.getFirst())).isEqualTo(1);
    }

    @Test
    @DisplayName("given_sameSingleWordNameImportedTwiceIntoTheWriteTenant_should_reuseThePlayer")
    void given_sameSingleWordNameImportedTwiceIntoTheWriteTenant_should_reuseThePlayer()
        throws Exception {
      // Arrange
      String name = "solo" + UUID.randomUUID().toString().substring(0, 8);
      String parentId = exports.saveExercise(tenantA);

      // Act
      importPlayerRule(parentId, UUID.randomUUID().toString(), name);
      importPlayerRule(parentId, UUID.randomUUID().toString(), name);

      // Assert
      List<String> players =
          column(
              "SELECT u.user_id FROM users u JOIN users_tenants ut ON ut.user_id = u.user_id"
                  + " WHERE u.user_email LIKE ? AND ut.tenant_id = ?",
              name + "%@openaev.import",
              tenantA);
      assertThat(players).as("the second import binds the player the first created").hasSize(1);
      assertThat(rulesNaming(players.getFirst())).isEqualTo(2);
    }

    @Test
    @DisplayName("given_nameOnlyRuleOfAMemberOfTheWriteTenant_should_bindThatMember")
    void given_nameOnlyRuleOfAMemberOfTheWriteTenant_should_bindThatMember() throws Exception {
      // Arrange
      String parentId = exports.saveExercise(tenantA);
      String firstname = "Mia" + UUID.randomUUID().toString().substring(0, 8);
      User member = saveUser(firstname, "Mauve", uniqueEmail(), tenantA);
      String usersBefore = column("SELECT count(*) FROM users").getFirst();

      // Act
      importPlayerRule(parentId, UUID.randomUUID().toString(), firstname + " Mauve");

      // Assert
      assertThat(rulesNaming(member.getId()))
          .as("the name is resolved among the members of the write tenant")
          .isEqualTo(1);
      assertThat(column("SELECT count(*) FROM users").getFirst())
          .as("no new player is created for a name that matches a member")
          .isEqualTo(usersBefore);
    }

    @Test
    @DisplayName("given_teamMemberLabelOfAMemberOfAnotherTenantOnly_should_notLinkItToTheTeam")
    void given_teamMemberLabelOfAMemberOfAnotherTenantOnly_should_notLinkItToTheTeam()
        throws Exception {
      // Arrange
      String parentId = exports.saveExercise(tenantA);
      String firstname = "Team" + UUID.randomUUID().toString().substring(0, 8);
      User foreign = saveUser(firstname, "Member", uniqueEmail(), tenantB);
      String teamName = "import-user-team-" + UUID.randomUUID();
      String teamId = UUID.randomUUID().toString();

      // Act
      importWorkflow(
          parentId,
          workflow -> {
            ObjectNode rule = exports.ruleNode("TEAM", teamId, teamName);
            workflow.set("workflow_scope_rules", mapper.createArrayNode().add(rule));
            ObjectNode member = mapper.createObjectNode();
            member.put("user_id", foreign.getId());
            member.put("user_firstname", firstname);
            member.put("user_lastname", "Member");
            ObjectNode companion = mapper.createObjectNode();
            companion.put("workflow_scope_rule_value", teamId);
            companion.set("workflow_scope_rule_team_member", mapper.createArrayNode().add(member));
            workflow.set(
                "workflow_scope_rule_team_members", mapper.createArrayNode().add(companion));
          });

      // Assert
      assertThat(membershipsOf(foreign.getEmail())).containsExactly(tenantB);
      assertThat(
              column(
                  "SELECT ut.user_id FROM users_teams ut JOIN teams t ON t.team_id = ut.team_id"
                      + " WHERE t.team_name = ?",
                  teamName))
          .as("the team of the write tenant holds a player of its own, never the one of B")
          .hasSize(1)
          .doesNotContain(foreign.getId());
    }
  }

  @Nested
  @DisplayName("Users and teams of the export")
  class ExportedUsers {

    @Test
    @DisplayName("given_exportedUserWithTheEmailOfAMemberOfAnotherTenant_should_attachItToTheTeam")
    void given_exportedUserWithTheEmailOfAMemberOfAnotherTenant_should_attachItToTheTeam()
        throws Exception {
      // Arrange
      String parentId = exports.saveExercise(tenantA);
      User existing = saveUser("Eve", "Echo", uniqueEmail(), tenantB);
      String teamName = "import-user-team-" + UUID.randomUUID();

      // Act
      importExport(parentId, root -> exports.addUserAndTeam(root, existing.getEmail(), teamName));

      // Assert
      assertThat(membershipsOf(existing.getEmail()))
          .as("the player of the team is a member of the tenant of the team")
          .containsExactlyInAnyOrder(tenantA, tenantB);
      assertThat(teamUserEmails(teamName)).containsExactly(existing.getEmail());
    }

    @Test
    @DisplayName("given_exportedUserUnknownToThePlatform_should_createItInTheWriteTenant")
    void given_exportedUserUnknownToThePlatform_should_createItInTheWriteTenant() throws Exception {
      // Arrange
      String parentId = exports.saveExercise(tenantA);
      String email = uniqueEmail();
      String teamName = "import-user-team-" + UUID.randomUUID();

      // Act
      importExport(parentId, root -> exports.addUserAndTeam(root, email, teamName));

      // Assert
      assertThat(membershipsOf(email)).containsExactly(tenantA);
      assertThat(teamUserEmails(teamName)).containsExactly(email);
    }
  }

  @Nested
  @DisplayName("Service account emails")
  class ReservedEmails {

    @Test
    @DisplayName("given_workflowRuleNamingAServiceAccountEmail_should_notAttachNorBindIt")
    void given_workflowRuleNamingAServiceAccountEmail_should_notAttachNorBindIt() throws Exception {
      // Arrange
      String parentId = exports.saveExercise(tenantA);
      User account = saveUser("Svc", "Account", reservedEmail(), tenantB);

      // Act
      importPlayerRule(parentId, UUID.randomUUID().toString(), account.getEmail());

      // Assert
      assertThat(membershipsOf(account.getEmail()))
          .as("a service account is not a player: the import does not add it to the tenant")
          .containsExactly(tenantB);
      assertThat(rulesNaming(account.getId())).isZero();
    }

    @Test
    @DisplayName("given_exportedUserWithAServiceAccountEmail_should_notAttachNorLinkItToTheTeam")
    void given_exportedUserWithAServiceAccountEmail_should_notAttachNorLinkItToTheTeam()
        throws Exception {
      // Arrange
      String parentId = exports.saveExercise(tenantA);
      User account = saveUser("Svc", "Account", reservedEmail(), tenantB);
      String teamName = "import-user-team-" + UUID.randomUUID();

      // Act
      importExport(parentId, root -> exports.addUserAndTeam(root, account.getEmail(), teamName));

      // Assert
      assertThat(membershipsOf(account.getEmail())).containsExactly(tenantB);
      assertThat(teamUserEmails(teamName)).isEmpty();
    }

    @Test
    @DisplayName("given_exportedServiceAccountEmailUnknownToThePlatform_should_notCreateTheUser")
    void given_exportedServiceAccountEmailUnknownToThePlatform_should_notCreateTheUser()
        throws Exception {
      // Arrange
      String parentId = exports.saveExercise(tenantA);
      String email = reservedEmail();
      String teamName = "import-user-team-" + UUID.randomUUID();

      // Act
      importExport(parentId, root -> exports.addUserAndTeam(root, email, teamName));

      // Assert
      assertThat(membershipsOf(email)).isEmpty();
      assertThat(teamUserEmails(teamName)).isEmpty();
    }

    private String reservedEmail() {
      return "connector-catalog-" + UUID.randomUUID() + "@openaev.invalid";
    }
  }

  @Nested
  @DisplayName("Caller of several tenants naming no write tenant")
  class NoWriteTenant {

    @Test
    @DisplayName("given_callerOfTwoTenantsWithNoSelector_should_answer400AndWriteNothing")
    void given_callerOfTwoTenantsWithNoSelector_should_answer400AndWriteNothing() throws Exception {
      // Arrange
      String parentId = exports.saveExercise(tenantA);
      String email = uniqueEmail();
      String teamName = "import-user-team-" + UUID.randomUUID();
      byte[] zip = exports.exportZip(root -> exports.addUserAndTeam(root, email, teamName));

      // Act
      ResultActions result = exports.importZip(parentId, null, zip);

      // Assert
      result.andExpect(status().isBadRequest());
      assertThat(membershipsOf(email)).as("no user is created").isEmpty();
      assertThat(column("SELECT team_id FROM teams WHERE team_name = ?", teamName))
          .as("no team is created")
          .isEmpty();
    }
  }

  @Nested
  @WithMockUser
  @DisplayName("A caller who is not an administrator")
  class PlayerRight {

    @Test
    @DisplayName("given_callerWithThePlayerRight_should_bindAnExistingMemberOfTheWriteTenant")
    void given_callerWithThePlayerRight_should_bindAnExistingMemberOfTheWriteTenant()
        throws Exception {
      // Arrange
      String parentId = exports.saveExercise(tenantA);
      // The caller's rights are taken in every tenant of the request scope: leave it in A only.
      tenantHelper.detachCurrentUserFromTenant(tenantB);
      tenantHelper.grantCapabilitiesInTenant(
          tenantA, Set.of(Capability.MANAGE_ASSESSMENT, Capability.MANAGE_TEAMS_AND_PLAYERS));
      User existing = saveUser("Pia", "Player", uniqueEmail(), tenantB);
      // The account found by e-mail is a member of the write tenant, so a caller who is not an
      // administrator binds it to the team and the rule.
      tenantHelper.attachUserToTenant(existing.getId(), tenantA);
      String teamName = "import-user-team-" + UUID.randomUUID();

      // Act
      importExport(parentId, root -> exports.addUserAndTeam(root, existing.getEmail(), teamName));
      importPlayerRule(parentId, UUID.randomUUID().toString(), existing.getEmail());

      // Assert
      assertThat(membershipsOf(existing.getEmail())).containsExactlyInAnyOrder(tenantA, tenantB);
      assertThat(teamUserEmails(teamName)).containsExactly(existing.getEmail());
      assertThat(rulesNaming(existing.getId())).isEqualTo(1);
    }

    @Test
    @DisplayName("given_callerWithOnlyTheSimulationRight_should_notAttachNorBindAnExistingPlayer")
    void given_callerWithOnlyTheSimulationRight_should_notAttachNorBindAnExistingPlayer()
        throws Exception {
      // Arrange
      String parentId = exports.saveExercise(tenantA);
      // The caller's rights are taken in every tenant of the request scope: leave it in A only.
      tenantHelper.detachCurrentUserFromTenant(tenantB);
      tenantHelper.grantCapabilitiesInTenant(tenantA, Set.of(Capability.MANAGE_ASSESSMENT));
      User existing = saveUser("Sam", "Simulation", uniqueEmail(), tenantB);
      String teamName = "import-user-team-" + UUID.randomUUID();

      // Act
      importExport(parentId, root -> exports.addUserAndTeam(root, existing.getEmail(), teamName));
      importPlayerRule(parentId, UUID.randomUUID().toString(), existing.getEmail());

      // Assert
      assertThat(membershipsOf(existing.getEmail()))
          .as(
              "the account is not a member of the write tenant, and the caller lacks the player"
                  + " right")
          .containsExactly(tenantB);
      assertThat(teamUserEmails(teamName)).isEmpty();
      assertThat(rulesNaming(existing.getId())).isZero();
    }

    @Test
    @DisplayName("given_callerWithOnlyTheSimulationRight_should_createTheUsersOfTheExport")
    void given_callerWithOnlyTheSimulationRight_should_createTheUsersOfTheExport()
        throws Exception {
      // Arrange
      String parentId = exports.saveExercise(tenantA);
      // The caller's rights are taken in every tenant of the request scope: leave it in A only.
      tenantHelper.detachCurrentUserFromTenant(tenantB);
      tenantHelper.grantCapabilitiesInTenant(tenantA, Set.of(Capability.MANAGE_ASSESSMENT));
      String email = uniqueEmail();
      String teamName = "import-user-team-" + UUID.randomUUID();

      // Act
      importExport(parentId, root -> exports.addUserAndTeam(root, email, teamName));

      // Assert
      assertThat(membershipsOf(email)).containsExactly(tenantA);
      assertThat(teamUserEmails(teamName)).containsExactly(email);
    }
  }

  // -- Helpers --

  private void importPlayerRule(String parentId, String ruleValue, String label) throws Exception {
    importExport(parentId, root -> exports.addPlayerRule(root, ruleValue, label));
  }

  private void importWorkflow(String parentId, Consumer<ObjectNode> workflowShape)
      throws Exception {
    importExport(parentId, root -> exports.addWorkflow(root, workflowShape));
  }

  /** The import of a minimal simulation export, naming the tenant of the parent as write tenant. */
  private void importExport(String parentId, Consumer<ObjectNode> shape) throws Exception {
    exports
        .importZip(parentId, tenantOfSimulation(parentId), exports.exportZip(shape))
        .andExpect(status().isOk());
  }

  private String tenantOfSimulation(String simulationId) {
    return column("SELECT tenant_id FROM exercises WHERE exercise_id = ?", simulationId).getFirst();
  }

  /** A platform user that is a member of {@code tenantId} only. */
  private User saveUser(String firstname, String lastname, String email, String tenantId) {
    User user = userRepository.save(UserFixture.getUser(firstname, lastname, email));
    tenantHelper.attachUserToTenant(user.getId(), tenantId);
    return user;
  }

  private static String uniqueEmail() {
    return "import-user-" + UUID.randomUUID() + "@example.org";
  }

  private List<String> membershipsOf(String email) {
    return column(
        "SELECT ut.tenant_id FROM users_tenants ut JOIN users u ON u.user_id = ut.user_id"
            + " WHERE u.user_email = ?",
        email);
  }

  private List<String> playerIdsNamed(String firstname) {
    return column("SELECT user_id FROM users WHERE user_firstname = ?", firstname);
  }

  private List<String> membershipsOfUser(String userId) {
    return column("SELECT tenant_id FROM users_tenants WHERE user_id = ?", userId);
  }

  private int rulesNaming(String userId) {
    return Integer.parseInt(
        column(
                "SELECT count(*) FROM workflow_scope_rules WHERE workflow_scope_rule_value = ?",
                userId)
            .getFirst());
  }

  private List<String> teamUserEmails(String teamName) {
    return column(
        "SELECT u.user_email FROM users_teams ut JOIN teams t ON t.team_id = ut.team_id"
            + " JOIN users u ON u.user_id = ut.user_id WHERE t.team_name = ?",
        teamName);
  }

  /** Raw JDBC on the test connection: the statement inspector never rewrites it. */
  private List<String> column(String sql, String... parameters) {
    entityManager.flush();
    return entityManager
        .unwrap(Session.class)
        .doReturningWork(
            connection -> {
              List<String> values = new ArrayList<>();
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
              return values;
            });
  }
}
