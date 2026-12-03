package io.openaev.importer;

import static io.openaev.rest.exercise.ExerciseApi.EXERCISE_URI;
import static io.openaev.service.ImportService.EXPORT_ENTRY_EXERCISE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.IntegrationTest;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.mockUser.WithMockUser;
import java.io.ByteArrayOutputStream;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.hibernate.Session;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/**
 * An account an import finds by e-mail joins the write tenant only when it is already a member of
 * it and is not a platform administrator, or when the caller is a platform administrator. The
 * e-mail is read in two places of the import: the users and teams of the export, and the player of
 * a workflow rule. An account the import may not bind is treated as the import treats any account
 * it may not add: the entry is skipped and the rest of the import is done. Memberships are read
 * back with raw JDBC on the test connection.
 */
@Transactional
@DisplayName("An import binds an account found by e-mail only when the caller may add it")
class ImportExistingAccountTenantTest extends IntegrationTest {

  private static final String TENANT_IDS_HEADER = "X-Tenant-Ids";

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private ExerciseRepository exerciseRepository;
  @Autowired private UserRepository userRepository;

  @MockitoBean private EnterpriseEditionService enterpriseEditionService;

  private final ObjectMapper mapper = new ObjectMapper();
  private String tenantA;
  private String tenantB;

  @BeforeEach
  void seedTwoTenants() throws Exception {
    tenantA = tenantHelper.createTenantWithCurrentUser("import-account-a").getId();
    tenantB = tenantHelper.createTenantWithCurrentUser("import-account-b").getId();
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
      return saveExercise(tenantA);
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
      importExport(parentId, root -> addUserAndTeam(root, existing.getEmail(), teamName));

      // Assert
      assertThat(membershipsOf(existing.getEmail())).containsExactly(tenantB);
      assertThat(teamUserEmails(teamName)).isEmpty();
      assertThat(teamsNamed(teamName)).as("the rest of the import is done").hasSize(1);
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
      importExport(parentId, root -> addUserAndTeam(root, administrator.getEmail(), teamName));

      // Assert
      assertThat(membershipsOf(administrator.getEmail())).containsExactly(tenantB);
      assertThat(teamUserEmails(teamName)).isEmpty();
      assertThat(teamsNamed(teamName)).as("the rest of the import is done").hasSize(1);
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
      importExport(parentId, root -> addUserAndTeam(root, administrator.getEmail(), teamName));

      // Assert
      assertThat(teamUserEmails(teamName)).isEmpty();
      assertThat(teamsNamed(teamName)).as("the rest of the import is done").hasSize(1);
    }

    @Test
    @DisplayName("given_exportedEmailOfAMemberOfTheWriteTenant_should_bindItToTheTeam")
    void given_exportedEmailOfAMemberOfTheWriteTenant_should_bindItToTheTeam() throws Exception {
      // Arrange
      String parentId = writeTenantOfTheCaller();
      User member = saveUser(false, uniqueEmail(), tenantA);
      String teamName = "import-account-team-" + UUID.randomUUID();

      // Act
      importExport(parentId, root -> addUserAndTeam(root, member.getEmail(), teamName));

      // Assert
      assertThat(teamUserEmails(teamName)).containsExactly(member.getEmail());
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
      assertThat(rulesNaming(existing.getId())).isZero();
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
      assertThat(rulesNaming(administrator.getId())).isZero();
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
      assertThat(rulesNaming(administrator.getId())).isZero();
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
      assertThat(rulesNaming(member.getId())).isEqualTo(1);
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
      String parentId = saveExercise(tenantA);
      User existing = saveUser(false, uniqueEmail(), tenantB);
      String teamName = "import-account-team-" + UUID.randomUUID();

      // Act
      importExport(parentId, root -> addUserAndTeam(root, existing.getEmail(), teamName));

      // Assert
      assertThat(membershipsOf(existing.getEmail())).containsExactlyInAnyOrder(tenantA, tenantB);
      assertThat(teamUserEmails(teamName)).containsExactly(existing.getEmail());
    }

    @Test
    @DisplayName("given_ruleEmailOfAUserOfAnotherTenant_should_attachItToTheWriteTenant")
    void given_ruleEmailOfAUserOfAnotherTenant_should_attachItToTheWriteTenant() throws Exception {
      // Arrange
      String parentId = saveExercise(tenantA);
      User existing = saveUser(false, uniqueEmail(), tenantB);

      // Act
      importPlayerRule(parentId, UUID.randomUUID().toString(), existing.getEmail());

      // Assert
      assertThat(membershipsOf(existing.getEmail())).containsExactlyInAnyOrder(tenantA, tenantB);
      assertThat(rulesNaming(existing.getId())).isEqualTo(1);
    }
  }

  // -- Helpers --

  private void addUserAndTeam(ObjectNode root, String email, String teamName) {
    String userId = UUID.randomUUID().toString();
    ObjectNode user = mapper.createObjectNode();
    user.put("user_id", userId);
    user.put("user_email", email);
    user.put("user_firstname", "Imported");
    user.put("user_lastname", "Player");
    user.put("user_organization", "");
    user.set("user_tags", mapper.createArrayNode());
    root.set("exercise_users", mapper.createArrayNode().add(user));
    ObjectNode team = mapper.createObjectNode();
    team.put("team_id", UUID.randomUUID().toString());
    team.put("team_name", teamName);
    team.put("team_description", "");
    team.set("team_tags", mapper.createArrayNode());
    team.set("team_users", mapper.createArrayNode().add(userId));
    root.set("exercise_teams", mapper.createArrayNode().add(team));
  }

  private void importPlayerRule(String parentId, String ruleValue, String label) throws Exception {
    importExport(
        parentId,
        root -> {
          ObjectNode workflow = mapper.createObjectNode();
          workflow.put("workflow_version", 2);
          workflow.put("workflow_rate_limit_enabled", false);
          workflow.put("workflow_timeout_enabled", false);
          workflow.put("workflow_safe_mode_enabled", false);
          ObjectNode rule = mapper.createObjectNode();
          rule.put("workflow_scope_rule_source", "PLAYER");
          rule.put("workflow_scope_rule_selected_mode", "ALLOWLIST");
          rule.put("workflow_scope_rule_value", ruleValue);
          rule.put("workflow_scope_rule_value_label", label);
          workflow.set("workflow_scope_rules", mapper.createArrayNode().add(rule));
          workflow.set("workflow_scope_variables", mapper.createArrayNode());
          workflow.set("workflow_steps", mapper.createArrayNode());
          root.set("exercise_workflow", workflow);
        });
  }

  /** The import of a minimal simulation export, naming the tenant of the parent as write tenant. */
  private void importExport(String parentId, Consumer<ObjectNode> shape) throws Exception {
    importZip(parentId, tenantOfSimulation(parentId), exportZip(shape)).andExpect(status().isOk());
  }

  private byte[] exportZip(Consumer<ObjectNode> shape) throws Exception {
    ObjectNode root = mapper.createObjectNode();
    root.put("export_version", 1);
    ObjectNode info = mapper.createObjectNode();
    info.put("exercise_id", UUID.randomUUID().toString());
    info.put("exercise_name", "import-account-" + UUID.randomUUID());
    info.put("exercise_description", "");
    info.put("exercise_subtitle", "");
    info.put("exercise_message_header", "");
    info.put("exercise_message_footer", "");
    info.put("exercise_mail_from", "noreply@openaev.io");
    info.set("exercise_tags", mapper.createArrayNode());
    root.set("exercise_information", info);
    root.set("exercise_tags", mapper.createArrayNode());
    root.set("exercise_documents", mapper.createArrayNode());
    root.set("exercise_teams", mapper.createArrayNode());
    root.set("exercise_users", mapper.createArrayNode());
    root.set("exercise_organizations", mapper.createArrayNode());
    root.set("exercise_injects", mapper.createArrayNode());
    shape.accept(root);

    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (ZipOutputStream zip = new ZipOutputStream(out)) {
      ZipEntry entry = new ZipEntry("exercise.json");
      entry.setComment(EXPORT_ENTRY_EXERCISE);
      zip.putNextEntry(entry);
      zip.write(mapper.writeValueAsBytes(root));
      zip.closeEntry();
    }
    return out.toByteArray();
  }

  /** {@code writeTenant} is the value of {@code X-Tenant-Ids}. */
  private ResultActions importZip(String simulationId, String writeTenant, byte[] zip)
      throws Exception {
    MockMultipartHttpServletRequestBuilder request =
        multipart(EXERCISE_URI + "/{simulationId}/injects/import", simulationId)
            .file(new MockMultipartFile("file", zip));
    request.header(TENANT_IDS_HEADER, writeTenant);
    return mvc.perform(request.with(csrf()));
  }

  private String tenantOfSimulation(String simulationId) {
    return column("SELECT tenant_id FROM exercises WHERE exercise_id = ?", simulationId).getFirst();
  }

  private String saveExercise(String tenantId) {
    Exercise exercise = ExerciseFixture.createDefaultExercise();
    exercise.setTenant(new Tenant(tenantId));
    String id = exerciseRepository.save(exercise).getId();
    entityManager.flush();
    entityManager.clear();
    return id;
  }

  /** A platform user that is a member of {@code tenantId} only. */
  private User saveUser(boolean administrator, String email, String tenantId) {
    User user =
        userRepository.save(UserFixture.getUser("Account", "Existing", email, administrator));
    tenantHelper.attachUserToTenant(user.getId(), tenantId);
    return user;
  }

  private static String uniqueEmail() {
    return "import-account-" + UUID.randomUUID() + "@example.org";
  }

  private List<String> membershipsOf(String email) {
    return column(
        "SELECT ut.tenant_id FROM users_tenants ut JOIN users u ON u.user_id = ut.user_id"
            + " WHERE u.user_email = ?",
        email);
  }

  private int rulesNaming(String userId) {
    return Integer.parseInt(
        column(
                "SELECT count(*) FROM workflow_scope_rules WHERE workflow_scope_rule_value = ?",
                userId)
            .getFirst());
  }

  private List<String> teamsNamed(String teamName) {
    return column("SELECT team_id FROM teams WHERE team_name = ?", teamName);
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
