package io.openaev.importer;

import static io.openaev.rest.exercise.ExerciseApi.EXERCISE_URI;
import static io.openaev.service.ImportService.EXPORT_ENTRY_EXERCISE;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.utils.fixtures.ExerciseFixture;
import jakarta.persistence.EntityManager;
import java.io.ByteArrayOutputStream;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;

/**
 * Builds the minimal simulation export the import tests of this package send, and sends it to the
 * inject import of a simulation. The name ends in {@code TestHelper} so that the write and read
 * detectors read its frames as test code.
 */
final class SimulationExportTestHelper {

  private static final String TENANT_IDS_HEADER = "X-Tenant-Ids";

  private final ObjectMapper mapper = new ObjectMapper();
  private final MockMvc mvc;
  private final ExerciseRepository exerciseRepository;
  private final EntityManager entityManager;

  SimulationExportTestHelper(
      MockMvc mvc, ExerciseRepository exerciseRepository, EntityManager entityManager) {
    this.mvc = mvc;
    this.exerciseRepository = exerciseRepository;
    this.entityManager = entityManager;
  }

  /** A simulation of {@code tenantId}, flushed and cleared; returns its id. */
  String saveExercise(String tenantId) {
    Exercise exercise = ExerciseFixture.createDefaultExercise();
    exercise.setTenant(new Tenant(tenantId));
    String id = exerciseRepository.save(exercise).getId();
    entityManager.flush();
    entityManager.clear();
    return id;
  }

  /** One exported user with {@code email}, member of one exported team named {@code teamName}. */
  void addUserAndTeam(ObjectNode root, String email, String teamName) {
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

  /** An exported workflow with no rule, variable or step, then shaped by {@code workflowShape}. */
  void addWorkflow(ObjectNode root, Consumer<ObjectNode> workflowShape) {
    ObjectNode workflow = mapper.createObjectNode();
    workflow.put("workflow_version", 2);
    workflow.put("workflow_rate_limit_enabled", false);
    workflow.put("workflow_timeout_enabled", false);
    workflow.put("workflow_safe_mode_enabled", false);
    workflow.set("workflow_scope_rules", mapper.createArrayNode());
    workflow.set("workflow_scope_variables", mapper.createArrayNode());
    workflow.set("workflow_steps", mapper.createArrayNode());
    workflowShape.accept(workflow);
    root.set("exercise_workflow", workflow);
  }

  /** An allow-list scope rule; a null {@code label} is left out of the rule. */
  ObjectNode ruleNode(String source, String value, String label) {
    ObjectNode rule = mapper.createObjectNode();
    rule.put("workflow_scope_rule_source", source);
    rule.put("workflow_scope_rule_selected_mode", "ALLOWLIST");
    rule.put("workflow_scope_rule_value", value);
    if (label != null) {
      rule.put("workflow_scope_rule_value_label", label);
    }
    return rule;
  }

  /** An exported workflow whose only scope rule names one player. */
  void addPlayerRule(ObjectNode root, String ruleValue, String label) {
    addWorkflow(
        root,
        workflow ->
            workflow.set(
                "workflow_scope_rules",
                mapper.createArrayNode().add(ruleNode("PLAYER", ruleValue, label))));
  }

  /** The zip of a simulation export with empty collections, then shaped by {@code shape}. */
  byte[] exportZip(Consumer<ObjectNode> shape) throws Exception {
    ObjectNode root = mapper.createObjectNode();
    root.put("export_version", 1);
    ObjectNode info = mapper.createObjectNode();
    info.put("exercise_id", UUID.randomUUID().toString());
    info.put("exercise_name", "import-" + UUID.randomUUID());
    info.put("exercise_description", "");
    info.put("exercise_subtitle", "");
    info.put("exercise_message_header", "");
    info.put("exercise_message_footer", "");
    info.put("exercise_mail_from", "noreply@example.com");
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

  /** {@code writeTenant} is the value of {@code X-Tenant-Ids}; null sends no selector. */
  ResultActions importZip(String simulationId, String writeTenant, byte[] zip) throws Exception {
    MockMultipartHttpServletRequestBuilder request =
        multipart(EXERCISE_URI + "/{simulationId}/injects/import", simulationId)
            .file(new MockMultipartFile("file", zip));
    if (writeTenant != null) {
      request.header(TENANT_IDS_HEADER, writeTenant);
    }
    return mvc.perform(request.with(csrf()));
  }
}
