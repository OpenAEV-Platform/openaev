package io.openaev.importer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Team;
import io.openaev.database.model.User;
import io.openaev.database.model.Workflow;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.database.repository.TeamRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.database.repository.WorkflowRepository;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * An account an import finds by e-mail joins the write tenant only when it is already a member of
 * it and is not a platform administrator, or when the caller is a platform administrator. The
 * e-mail is read in two places of the import: the users and teams of the export, and the player of
 * a workflow rule. An account the import may not bind is treated as the import treats any account
 * it may not add: the entry is skipped and the rest of the import is done. The rows are read back
 * through the repositories, in the scope of the write tenant, after a flush and a clear.
 */
@TestInstance(PER_CLASS)
@Transactional
@DisplayName("An import binds an account found by e-mail only when the caller may add it")
class ImportExistingAccountTenantTest extends IntegrationTest {

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private ExerciseRepository exerciseRepository;
  @Autowired private UserRepository userRepository;
  @Autowired private TeamRepository teamRepository;
  @Autowired private WorkflowRepository workflowRepository;
  @Autowired private TenantScopedTransaction tenantTx;

  @MockitoBean private EnterpriseEditionService enterpriseEditionService;

  /**
   * The teams of the write tenant that carry the name of the test, and the e-mails of their users.
   */
  private record ImportedTeams(int count, List<String> userEmails) {}

  /** The workflows of the write tenant, and how many of their scope rules name one user. */
  private record ImportedRules(int workflows, int naming) {}

  private SimulationExportTestHelper exports;
  private String tenantA;
  private String tenantB;

  @BeforeEach
  void seedTwoTenants() throws Exception {
    tenantA = tenantHelper.createTenantWithCurrentUser("import-account-a").getId();
    tenantB = tenantHelper.createTenantWithCurrentUser("import-account-b").getId();
    exports = new SimulationExportTestHelper(mvc, exerciseRepository, entityManager);
    // A workflow import is an enterprise feature.
    Mockito.when(enterpriseEditionService.isEnterpriseLicenseInactive(Mockito.any()))
        .thenReturn(false);
  }

  @Nested
  @WithMockUser
  @DisplayName("A caller who is not a platform administrator")
  class NonAdministratorCaller {

    /** The caller holds the player and simulation rights of A, and is a member of A only. */
    private String writeTenantOfTheCaller() {
      tenantHelper.detachCurrentUserFromTenant(tenantB);
      tenantHelper.grantCapabilitiesInTenant(
          tenantA, Set.of(Capability.MANAGE_ASSESSMENT, Capability.MANAGE_TEAMS_AND_PLAYERS));
      return exports.saveExercise(tenantA);
    }

    @Test
    @DisplayName("given_exportedEmailOfAUserOfAnotherTenant_should_notAttachItToTheWriteTenant")
    void given_exportedEmailOfAUserOfAnotherTenant_should_notAttachItToTheWriteTenant()
        throws Exception {
      // Arrange
      String parentId = writeTenantOfTheCaller();
      User existing = saveUser(false, uniqueEmail(), tenantB);
      String teamName = "import-account-team-" + UUID.randomUUID();

      // Act
      importExport(parentId, root -> exports.addUserAndTeam(root, existing.getEmail(), teamName));

      // Assert
      assertThat(membershipsOf(existing.getEmail())).containsExactly(tenantB);
      ImportedTeams teams = teamsNamed(teamName);
      assertThat(teams.count()).as("the rest of the import is done").isEqualTo(1);
      assertThat(teams.userEmails()).isEmpty();
    }

    @Test
    @DisplayName("given_exportedEmailOfAPlatformAdministrator_should_notAttachItToTheWriteTenant")
    void given_exportedEmailOfAPlatformAdministrator_should_notAttachItToTheWriteTenant()
        throws Exception {
      // Arrange
      String parentId = writeTenantOfTheCaller();
      User administrator = saveUser(true, uniqueEmail(), tenantB);
      String teamName = "import-account-team-" + UUID.randomUUID();

      // Act
      importExport(
          parentId, root -> exports.addUserAndTeam(root, administrator.getEmail(), teamName));

      // Assert
      assertThat(membershipsOf(administrator.getEmail())).containsExactly(tenantB);
      ImportedTeams teams = teamsNamed(teamName);
      assertThat(teams.count()).as("the rest of the import is done").isEqualTo(1);
      assertThat(teams.userEmails()).isEmpty();
    }

    @Test
    @DisplayName(
        "given_exportedEmailOfAPlatformAdministratorWhoIsAMemberOfTheWriteTenant_should_notBindIt")
    void given_exportedEmailOfAPlatformAdministratorWhoIsAMemberOfTheWriteTenant_should_notBindIt()
        throws Exception {
      // Arrange
      String parentId = writeTenantOfTheCaller();
      User administrator = saveUser(true, uniqueEmail(), tenantA);
      String teamName = "import-account-team-" + UUID.randomUUID();

      // Act
      importExport(
          parentId, root -> exports.addUserAndTeam(root, administrator.getEmail(), teamName));

      // Assert
      ImportedTeams teams = teamsNamed(teamName);
      assertThat(teams.count()).as("the rest of the import is done").isEqualTo(1);
      assertThat(teams.userEmails()).isEmpty();
    }

    @Test
    @DisplayName("given_exportedEmailOfAMemberOfTheWriteTenant_should_bindItToTheTeam")
    void given_exportedEmailOfAMemberOfTheWriteTenant_should_bindItToTheTeam() throws Exception {
      // Arrange
      String parentId = writeTenantOfTheCaller();
      User member = saveUser(false, uniqueEmail(), tenantA);
      String teamName = "import-account-team-" + UUID.randomUUID();

      // Act
      importExport(parentId, root -> exports.addUserAndTeam(root, member.getEmail(), teamName));

      // Assert
      assertThat(teamsNamed(teamName).userEmails()).containsExactly(member.getEmail());
      assertThat(membershipsOf(member.getEmail())).containsExactly(tenantA);
    }

    @Test
    @DisplayName("given_ruleEmailOfAUserOfAnotherTenant_should_notAttachItToTheWriteTenant")
    void given_ruleEmailOfAUserOfAnotherTenant_should_notAttachItToTheWriteTenant()
        throws Exception {
      // Arrange
      String parentId = writeTenantOfTheCaller();
      User existing = saveUser(false, uniqueEmail(), tenantB);

      // Act
      importPlayerRule(parentId, UUID.randomUUID().toString(), existing.getEmail());

      // Assert
      assertThat(membershipsOf(existing.getEmail())).containsExactly(tenantB);
      ImportedRules rules = rulesNaming(existing.getId());
      assertThat(rules.workflows())
          .as("witness: the read finds the imported workflow")
          .isPositive();
      assertThat(rules.naming()).isZero();
    }

    @Test
    @DisplayName("given_ruleEmailOfAPlatformAdministrator_should_notAttachItToTheWriteTenant")
    void given_ruleEmailOfAPlatformAdministrator_should_notAttachItToTheWriteTenant()
        throws Exception {
      // Arrange
      String parentId = writeTenantOfTheCaller();
      User administrator = saveUser(true, uniqueEmail(), tenantB);

      // Act
      importPlayerRule(parentId, UUID.randomUUID().toString(), administrator.getEmail());

      // Assert
      assertThat(membershipsOf(administrator.getEmail())).containsExactly(tenantB);
      ImportedRules rules = rulesNaming(administrator.getId());
      assertThat(rules.workflows())
          .as("witness: the read finds the imported workflow")
          .isPositive();
      assertThat(rules.naming()).isZero();
    }

    @Test
    @DisplayName(
        "given_ruleEmailOfAPlatformAdministratorWhoIsAMemberOfTheWriteTenant_should_notBindIt")
    void given_ruleEmailOfAPlatformAdministratorWhoIsAMemberOfTheWriteTenant_should_notBindIt()
        throws Exception {
      // Arrange
      String parentId = writeTenantOfTheCaller();
      User administrator = saveUser(true, uniqueEmail(), tenantA);

      // Act
      importPlayerRule(parentId, UUID.randomUUID().toString(), administrator.getEmail());

      // Assert
      ImportedRules rules = rulesNaming(administrator.getId());
      assertThat(rules.workflows())
          .as("witness: the read finds the imported workflow")
          .isPositive();
      assertThat(rules.naming()).isZero();
    }

    @Test
    @DisplayName("given_ruleEmailOfAMemberOfTheWriteTenant_should_bindIt")
    void given_ruleEmailOfAMemberOfTheWriteTenant_should_bindIt() throws Exception {
      // Arrange
      String parentId = writeTenantOfTheCaller();
      User member = saveUser(false, uniqueEmail(), tenantA);

      // Act
      importPlayerRule(parentId, UUID.randomUUID().toString(), member.getEmail());

      // Assert
      assertThat(rulesNaming(member.getId()).naming()).isEqualTo(1);
      assertThat(membershipsOf(member.getEmail())).containsExactly(tenantA);
    }
  }

  @Nested
  @WithMockUser(isAdmin = true)
  @DisplayName("A caller who is a platform administrator")
  class AdministratorCaller {

    @Test
    @DisplayName("given_exportedEmailOfAUserOfAnotherTenant_should_attachItToTheWriteTenant")
    void given_exportedEmailOfAUserOfAnotherTenant_should_attachItToTheWriteTenant()
        throws Exception {
      // Arrange
      String parentId = exports.saveExercise(tenantA);
      User existing = saveUser(false, uniqueEmail(), tenantB);
      String teamName = "import-account-team-" + UUID.randomUUID();

      // Act
      importExport(parentId, root -> exports.addUserAndTeam(root, existing.getEmail(), teamName));

      // Assert
      assertThat(membershipsOf(existing.getEmail())).containsExactlyInAnyOrder(tenantA, tenantB);
      assertThat(teamsNamed(teamName).userEmails()).containsExactly(existing.getEmail());
    }

    @Test
    @DisplayName("given_ruleEmailOfAUserOfAnotherTenant_should_attachItToTheWriteTenant")
    void given_ruleEmailOfAUserOfAnotherTenant_should_attachItToTheWriteTenant() throws Exception {
      // Arrange
      String parentId = exports.saveExercise(tenantA);
      User existing = saveUser(false, uniqueEmail(), tenantB);

      // Act
      importPlayerRule(parentId, UUID.randomUUID().toString(), existing.getEmail());

      // Assert
      assertThat(membershipsOf(existing.getEmail())).containsExactlyInAnyOrder(tenantA, tenantB);
      assertThat(rulesNaming(existing.getId()).naming()).isEqualTo(1);
    }
  }

  // -- Helpers --

  private void importPlayerRule(String parentId, String ruleValue, String label) throws Exception {
    importExport(parentId, root -> exports.addPlayerRule(root, ruleValue, label));
  }

  /** The import of a minimal simulation export into a simulation of A, naming A as write tenant. */
  private void importExport(String parentId, Consumer<ObjectNode> shape) throws Exception {
    exports.importZip(parentId, tenantA, exports.exportZip(shape)).andExpect(status().isOk());
  }

  /** A platform user that is a member of {@code tenantId} only. */
  private User saveUser(boolean administrator, String email, String tenantId) {
    User user =
        userRepository.save(UserFixture.getUser("Account", "Existing", email, administrator));
    tenantHelper.attachUserToTenant(user.getId(), tenantId);
    return user;
  }

  private static String uniqueEmail() {
    return "import-account-" + UUID.randomUUID() + "@example.com";
  }

  private List<String> membershipsOf(String email) {
    return read(() -> userRepository.findTenantIdsByEmailIgnoreCase(email));
  }

  private ImportedRules rulesNaming(String userId) {
    return read(
        () -> {
          List<Workflow> workflows = workflowRepository.findAll();
          long naming =
              workflows.stream()
                  .flatMap(workflow -> workflow.getWorkflowScopeRules().stream())
                  .filter(rule -> userId.equals(rule.getRuleValue()))
                  .count();
          return new ImportedRules(workflows.size(), (int) naming);
        });
  }

  private ImportedTeams teamsNamed(String teamName) {
    return read(
        () -> {
          List<Team> teams =
              teamRepository.findAllByNameIgnoreCaseAndTenantIdIn(teamName, List.of(tenantA));
          return new ImportedTeams(
              teams.size(),
              teams.stream()
                  .flatMap(team -> team.getUsers().stream())
                  .map(User::getEmail)
                  .toList());
        });
  }

  /** Every row the import writes belongs to tenant A, where the parent simulation lives. */
  private <T> T read(Supplier<T> work) {
    entityManager.flush();
    entityManager.clear();
    return tenantTx.executeOnCurrentTransaction(TxCtx.forTenant(tenantA), work::get);
  }
}
