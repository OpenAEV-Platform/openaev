package io.openaev.importer;

import static io.openaev.rest.exercise.ExerciseApi.EXERCISE_URI;
import static io.openaev.service.ImportService.EXPORT_ENTRY_EXERCISE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.IntegrationTest;
import io.openaev.context.TenantContext;
import io.openaev.database.audit.BaseEvent;
import io.openaev.database.model.AttackPattern;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Document;
import io.openaev.database.model.Domain;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Injector;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.SecurityPlatform;
import io.openaev.database.model.Tag;
import io.openaev.database.model.Team;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.AttackPatternRepository;
import io.openaev.database.repository.DocumentRepository;
import io.openaev.database.repository.DomainRepository;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.database.repository.InjectorContractRepository;
import io.openaev.database.repository.InjectorRepository;
import io.openaev.database.repository.SecurityPlatformRepository;
import io.openaev.database.repository.TagRepository;
import io.openaev.database.repository.TeamRepository;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.integration.impl.injectors.openaev.OpenaevInjectorIntegrationFactory;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.constants.Constants;
import io.openaev.utils.fixtures.BuiltinConnectorRegistration;
import io.openaev.utils.fixtures.DocumentFixture;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.InjectorFixture;
import io.openaev.utils.fixtures.SecurityPlatformFixture;
import io.openaev.utils.fixtures.TagFixture;
import io.openaev.utils.fixtures.TeamFixture;
import io.openaev.utils.fixtures.files.AttackPatternFixture;
import io.openaev.utils.mockUser.WithMockUser;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.hibernate.Session;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

/**
 * A chaining step imported into a simulation carries references the bundle does not resolve by
 * itself: a document id in its {@code inject_documents} that the bundle does not ship (a re-import
 * on the same instance), or the security platform of a detection remediation of its embedded
 * payload, by id or by collector type. The importer resolves them against the database. Those ids
 * and names come from the import file, so the lookups must be confined to the tenant the import
 * writes into, the parent's tenant: the injects import endpoints pass the caller's whole scope, and
 * a caller who is a member of several tenants and sends no selector would otherwise bind a row of
 * one of its other tenants into the imported step.
 *
 * <p>The stored rows are read back with raw JDBC on the test connection, so the statement inspector
 * never rewrites the ground-truth read. {@code domains} is armed next to {@code documents} and
 * {@code assets} because the import resolves the preset domain by name and relies on the scope to
 * get a single row.
 */
@Transactional
@RecordApplicationEvents
@WithMockUser(isAdmin = true)
@DisplayName("The injects import resolves unbundled step references in the tenant it writes into")
class InjectImportStepReferenceScopeTest extends IntegrationTest {

  private static final String MISSING_CONTRACT_WITH_PAYLOAD_FIXTURE =
      "src/test/resources/importer-v1/import-scenario-workflow-step-missing-contract-with-payload.json";

  @Autowired private BuiltinConnectorRegistration builtinConnectorRegistration;
  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private ExerciseRepository exerciseRepository;
  @Autowired private DocumentRepository documentRepository;
  @Autowired private InjectorContractRepository injectorContractRepository;
  @Autowired private SecurityPlatformRepository securityPlatformRepository;
  @Autowired private TagRepository tagRepository;
  @Autowired private TeamRepository teamRepository;
  @Autowired private DomainRepository domainRepository;
  @Autowired private InjectorRepository injectorRepository;
  @Autowired private AttackPatternRepository attackPatternRepository;
  @Autowired private ApplicationEvents events;
  @Autowired private OpenaevInjectorIntegrationFactory openaevInjectorIntegrationFactory;

  @MockitoBean private EnterpriseEditionService enterpriseEditionService;

  private final ObjectMapper mapper = new ObjectMapper();
  private String tenantA;
  private String tenantB;

  @BeforeEach
  void seedTwoMemberTenants() throws Exception {
    // The caller is a member of both tenants and sends no selector, so the request scope holds
    // both while the parent simulation, hence the write tenant, is in A.
    tenantA = tenantHelper.createTenantWithCurrentUser("inj-step-ref-a").getId();
    tenantB = tenantHelper.createTenantWithCurrentUser("inj-step-ref-b").getId();
    // Detection remediations are dropped from a payload create without an enterprise licence.
    Mockito.when(enterpriseEditionService.isEnterpriseLicenseInactive(Mockito.any()))
        .thenReturn(false);
  }

  @AfterEach
  void clearContext() {
    TenantContext.clearCurrentTenant();
  }

  @Nested
  @DisplayName("Step documents, caller in two tenants, no selector")
  class StepDocuments {

    @Test
    @DisplayName("given_stepDocumentOfAnotherMemberTenant_should_dropTheLink")
    void given_stepDocumentOfAnotherMemberTenant_should_dropTheLink() throws Exception {
      // Arrange
      String parentId = saveExercise(tenantA);
      String foreignDocumentId = saveDocument(tenantB);
      String contractId = persistStepContract(tenantA);
      String exerciseName = uniqueName();
      byte[] zip =
          exerciseWorkflowZip(exerciseName, stepWithDocument(contractId, foreignDocumentId));

      // Act
      importZip(parentId, zip).andExpect(status().isOk());

      // Assert
      assertThat(storedStepDocumentIds(exerciseName))
          .as("a document of another tenant of the caller must not be bound into the step")
          .doesNotContain(foreignDocumentId)
          .isEmpty();
    }

    @Test
    @DisplayName("given_stepDocumentOfTheWriteTenant_should_keepTheLink")
    void given_stepDocumentOfTheWriteTenant_should_keepTheLink() throws Exception {
      // Arrange
      String parentId = saveExercise(tenantA);
      String ownDocumentId = saveDocument(tenantA);
      String contractId = persistStepContract(tenantA);
      String exerciseName = uniqueName();
      byte[] zip = exerciseWorkflowZip(exerciseName, stepWithDocument(contractId, ownDocumentId));

      // Act
      importZip(parentId, zip).andExpect(status().isOk());

      // Assert
      // The fallback still resolves inside the write tenant, so a same-instance re-import keeps
      // its attachment.
      assertThat(storedStepDocumentIds(exerciseName)).containsExactly(ownDocumentId);
    }
  }

  @Nested
  @DisplayName(
      "Security platform of a step payload remediation, caller in two tenants, no selector")
  class StepPayloadSecurityPlatform {

    @BeforeEach
    void registerPayloadCapableInjector() throws Exception {
      // The step's contract is absent and its embedded payload is recreated on import, which the
      // importer only attempts when an injector of the contract's type exists in the write tenant.
      builtinConnectorRegistration.register(openaevInjectorIntegrationFactory, tenantA);
    }

    @Test
    @DisplayName("given_platformOfAnotherMemberTenantById_should_notBindIt")
    void given_platformOfAnotherMemberTenantById_should_notBindIt() throws Exception {
      // Arrange
      String parentId = saveExercise(tenantA);
      String foreignPlatformId = savePlatform(tenantB, "inj-step-ref-" + UUID.randomUUID());
      String payloadName = uniqueName();
      byte[] zip =
          exerciseWorkflowZip(
              uniqueName(), stepWithPayloadRemediation(payloadName, foreignPlatformId, ""));

      // Act
      importZip(parentId, zip).andExpect(status().isOk());

      // Assert
      // The id resolves to nothing in the write tenant and no collector type names a fallback, so
      // the remediation is skipped rather than bound to the other tenant's platform.
      assertThat(boundRemediationPlatforms(payloadName))
          .as("a platform of another tenant of the caller must not be bound by id")
          .isEmpty();
    }

    @Test
    @DisplayName("given_platformOfTheWriteTenantById_should_bindIt")
    void given_platformOfTheWriteTenantById_should_bindIt() throws Exception {
      // Arrange
      String parentId = saveExercise(tenantA);
      String ownPlatformId = savePlatform(tenantA, "inj-step-ref-" + UUID.randomUUID());
      String payloadName = uniqueName();
      byte[] zip =
          exerciseWorkflowZip(
              uniqueName(), stepWithPayloadRemediation(payloadName, ownPlatformId, ""));

      // Act
      importZip(parentId, zip).andExpect(status().isOk());

      // Assert
      assertThat(boundRemediationPlatforms(payloadName))
          .containsExactly(tenantA + "|" + ownPlatformId);
    }

    @Test
    @DisplayName(
        "given_platformOfAnotherMemberTenantByCollectorType_should_createOneInTheWriteTenant")
    void given_platformOfAnotherMemberTenantByCollectorType_should_createOneInTheWriteTenant()
        throws Exception {
      // Arrange
      // The collector type humanizes to the platform name, so a same-name platform of the other
      // tenant would match a lookup that is not confined to the write tenant.
      String suffix = String.valueOf(System.nanoTime());
      String foreignPlatformId = savePlatform(tenantB, "Acme Sensor " + suffix);
      String parentId = saveExercise(tenantA);
      String payloadName = uniqueName();
      byte[] zip =
          exerciseWorkflowZip(
              uniqueName(),
              stepWithPayloadRemediation(payloadName, "", "openaev_acme_sensor_" + suffix));

      // Act
      importZip(parentId, zip).andExpect(status().isOk());

      // Assert
      List<String> bound = boundRemediationPlatforms(payloadName);
      assertThat(bound)
          .as("the remediation is bound to a platform created in the write tenant")
          .hasSize(1);
      assertThat(bound.getFirst())
          .startsWith(tenantA + "|")
          .doesNotEndWith("|" + foreignPlatformId);
    }
  }

  @Nested
  @DisplayName("Tags, teams, domains and players named by a step, ambient tenant on another tenant")
  class StepNamedReferences {

    @BeforeEach
    void leaveAnotherTenantAmbient() {
      // The simulation, hence the write tenant, is A while the thread of the request carries B.
      TenantContext.setCurrentTenant(tenantB);
      assertThat(TenantContext.getCurrentTenant()).isEqualTo(tenantB);
    }

    @Test
    @DisplayName("given_stepTagOfTheAmbientTenant_should_dropItAndRetainTheTagOfTheWriteTenant")
    void given_stepTagOfTheAmbientTenant_should_dropItAndRetainTheTagOfTheWriteTenant()
        throws Exception {
      // Arrange
      String parentId = saveExercise(tenantA);
      String ownTagId = saveTag(tenantA);
      String ambientTagId = saveTag(tenantB);
      String contractId = persistStepContract(tenantA);
      String exerciseName = uniqueName();
      byte[] zip =
          exerciseWorkflowZip(
              exerciseName,
              stepNaming(
                  contractId,
                  stepData ->
                      stepData.set(
                          "inject_tags",
                          mapper.createArrayNode().add(ownTagId).add(ambientTagId))));

      // Act
      importZip(parentId, zip).andExpect(status().isOk());

      // Assert
      assertThat(storedStepArray(exerciseName, "inject_tags"))
          .as("a tag is bound into the step only when the write tenant holds it")
          .containsExactly(ownTagId);
    }

    @Test
    @DisplayName("given_stepTeamOfTheAmbientTenant_should_dropItAndRetainTheTeamOfTheWriteTenant")
    void given_stepTeamOfTheAmbientTenant_should_dropItAndRetainTheTeamOfTheWriteTenant()
        throws Exception {
      // Arrange
      String parentId = saveExercise(tenantA);
      String ownTeamId = saveTeam(tenantA);
      String ambientTeamId = saveTeam(tenantB);
      String contractId = persistStepContract(tenantA);
      String exerciseName = uniqueName();
      byte[] zip =
          exerciseWorkflowZip(
              exerciseName,
              stepNaming(
                  contractId,
                  stepData ->
                      stepData.set(
                          "inject_teams",
                          mapper.createArrayNode().add(ownTeamId).add(ambientTeamId))));

      // Act
      importZip(parentId, zip).andExpect(status().isOk());

      // Assert
      assertThat(storedStepArray(exerciseName, "inject_teams"))
          .as("a team is bound into the step only when the write tenant holds it")
          .containsExactly(ownTeamId);
    }

    @Test
    @DisplayName("given_stepNamingAnUnknownDomain_should_createItInTheWriteTenant")
    void given_stepNamingAnUnknownDomain_should_createItInTheWriteTenant() throws Exception {
      // Arrange
      String parentId = saveExercise(tenantA);
      String contractId = persistStepContract(tenantA);
      String domainName = "step-domain-" + UUID.randomUUID();
      byte[] zip =
          exerciseWorkflowZip(
              uniqueName(),
              stepNaming(
                  contractId,
                  stepData -> {
                    ObjectNode domain = mapper.createObjectNode();
                    domain.put("domain_id", UUID.randomUUID().toString());
                    domain.put("domain_name", domainName);
                    domain.put("domain_color", "#112233");
                    stepData.set("inject_contract_domains", mapper.createArrayNode().add(domain));
                  }));

      // Act
      importZip(parentId, zip).andExpect(status().isOk());

      // Assert
      assertThat(column("SELECT tenant_id FROM domains WHERE domain_name = ?", domainName))
          .as("the domain is created in the tenant the import writes into")
          .containsExactly(tenantA);
    }

    @Test
    @DisplayName("given_workflowRuleNamingAnUnknownPlayer_should_createThePlayerInTheWriteTenant")
    void given_workflowRuleNamingAnUnknownPlayer_should_createThePlayerInTheWriteTenant()
        throws Exception {
      // Arrange
      String parentId = saveExercise(tenantA);
      String contractId = persistStepContract(tenantA);
      String email = "step.player." + UUID.randomUUID() + "@example.com";
      byte[] zip =
          exerciseWorkflowZip(
              uniqueName(),
              stepNaming(contractId, stepData -> {}),
              workflow -> {
                ObjectNode rule = mapper.createObjectNode();
                rule.put("workflow_scope_rule_source", "PLAYER");
                rule.put("workflow_scope_rule_selected_mode", "ALLOWLIST");
                rule.put("workflow_scope_rule_value", UUID.randomUUID().toString());
                rule.put("workflow_scope_rule_value_label", email);
                workflow.set("workflow_scope_rules", mapper.createArrayNode().add(rule));
              });

      // Act
      importZip(parentId, zip).andExpect(status().isOk());

      // Assert
      assertThat(
              column(
                  "SELECT ut.tenant_id FROM users u JOIN users_tenants ut ON ut.user_id ="
                      + " u.user_id WHERE u.user_email = ?",
                  email))
          .as("the player is a member of the tenant the import writes into only")
          .containsExactly(tenantA);
    }

    /** A step of an existing contract of the write tenant, shaped further by {@code more}. */
    private Consumer<ObjectNode> stepNaming(String contractId, Consumer<ObjectNode> more) {
      return stepData -> {
        ObjectNode contract = mapper.createObjectNode();
        contract.put("injector_contract_id", contractId);
        stepData.set("inject_injector_contract", contract);
        more.accept(stepData);
      };
    }

    private String saveTag(String tenantId) {
      Tag tag = TagFixture.getTagWithText("step-tag-" + UUID.randomUUID());
      tag.setTenant(new Tenant(tenantId));
      String id = tagRepository.save(tag).getId();
      entityManager.flush();
      entityManager.clear();
      return id;
    }

    private String saveTeam(String tenantId) {
      Team team = TeamFixture.createTeamWithName("step-team-" + UUID.randomUUID());
      team.setTenant(new Tenant(tenantId));
      String id = teamRepository.save(team).getId();
      entityManager.flush();
      entityManager.clear();
      return id;
    }

    private List<String> storedStepArray(String exerciseName, String field) throws Exception {
      List<String> stepData =
          column(
              "SELECT s.step_data::text FROM steps s"
                  + " JOIN workflows w ON s.step_workflow_id = w.workflow_id"
                  + " JOIN exercises e ON w.workflow_simulation_id = e.exercise_id"
                  + " WHERE e.exercise_name = ? AND s.step_template_id IS NULL",
              exerciseName + Constants.IMPORTED_OBJECT_NAME_SUFFIX);
      assertThat(stepData).as("exactly one step is imported").hasSize(1);
      List<String> ids = new ArrayList<>();
      for (JsonNode id : mapper.readTree(stepData.getFirst()).path(field)) {
        ids.add(id.asText());
      }
      return ids;
    }
  }

  @Nested
  @DisplayName("Domain named by id, caller in two tenants, no selector")
  class StepDomainById {

    @Test
    @DisplayName("given_stepDomainIdOfAnotherMemberTenant_should_notLinkIt")
    void given_stepDomainIdOfAnotherMemberTenant_should_notLinkIt() throws Exception {
      // Arrange
      String parentId = saveExercise(tenantA);
      String contractId = persistStepContract(tenantA);
      Domain foreign = new Domain();
      foreign.setName("step-domain-" + UUID.randomUUID());
      foreign.setColor("#445566");
      foreign.setTenant(new Tenant(tenantB));
      String foreignDomainId = domainRepository.save(foreign).getId();
      entityManager.flush();
      entityManager.clear();
      String exerciseName = uniqueName();
      byte[] zip =
          exerciseWorkflowZip(
              exerciseName,
              stepData -> {
                ObjectNode contract = mapper.createObjectNode();
                contract.put("injector_contract_id", contractId);
                contract.set(
                    "injector_contract_domains", mapper.createArrayNode().add(foreignDomainId));
                stepData.set("inject_injector_contract", contract);
              });

      // Act
      importZip(parentId, zip).andExpect(status().isOk());

      // Assert
      assertThat(storedContractDomainIds(exerciseName))
          .as("a domain of another tenant of the caller is not linked by its id")
          .doesNotContain(foreignDomainId);
    }

    @Test
    @DisplayName(
        "given_stepDomainObjectWithIdOfAnotherMemberTenant_should_linkADomainOfTheWriteTenant")
    void given_stepDomainObjectWithIdOfAnotherMemberTenant_should_linkADomainOfTheWriteTenant()
        throws Exception {
      // Arrange
      String parentId = saveExercise(tenantA);
      String contractId = persistStepContract(tenantA);
      Domain foreign = new Domain();
      foreign.setName("step-domain-" + UUID.randomUUID());
      foreign.setColor("#445566");
      foreign.setTenant(new Tenant(tenantB));
      String foreignDomainId = domainRepository.save(foreign).getId();
      entityManager.flush();
      entityManager.clear();
      String exerciseName = uniqueName();
      byte[] zip =
          exerciseWorkflowZip(
              exerciseName,
              stepData -> {
                ObjectNode domain = mapper.createObjectNode();
                domain.put("domain_id", foreignDomainId);
                domain.put("domain_name", foreign.getName());
                domain.put("domain_color", foreign.getColor());
                stepData.set("inject_contract_domains", mapper.createArrayNode().add(domain));
                ObjectNode contract = mapper.createObjectNode();
                contract.put("injector_contract_id", contractId);
                contract.set(
                    "injector_contract_domains", mapper.createArrayNode().add(foreignDomainId));
                stepData.set("inject_injector_contract", contract);
              });

      // Act
      importZip(parentId, zip).andExpect(status().isOk());

      // Assert
      List<String> linked = storedContractDomainIds(exerciseName);
      assertThat(linked).hasSize(1).doesNotContain(foreignDomainId);
      assertThat(column("SELECT tenant_id FROM domains WHERE domain_id = ?", linked.getFirst()))
          .containsExactly(tenantA);
    }

    private List<String> storedContractDomainIds(String exerciseName) throws Exception {
      List<String> stepData =
          column(
              "SELECT s.step_data::text FROM steps s"
                  + " JOIN workflows w ON s.step_workflow_id = w.workflow_id"
                  + " JOIN exercises e ON w.workflow_simulation_id = e.exercise_id"
                  + " WHERE e.exercise_name = ? AND s.step_template_id IS NULL",
              exerciseName + Constants.IMPORTED_OBJECT_NAME_SUFFIX);
      assertThat(stepData).as("exactly one step is imported").hasSize(1);
      List<String> ids = new ArrayList<>();
      for (JsonNode id :
          mapper
              .readTree(stepData.getFirst())
              .path("inject_injector_contract")
              .path("injector_contract_domains")) {
        ids.add(id.asText());
      }
      return ids;
    }
  }

  @Nested
  @DisplayName("Contract of the write tenant, header route, ambient tenant on the default one")
  class StepContractOfTheWriteTenant {

    @BeforeEach
    void leaveTheDefaultTenantAmbient() {
      // A request on the header route runs with no thread-local tenant: the fallback is the
      // default.
      TenantContext.clearCurrentTenant();
      assertThat(TenantContext.getCurrentTenant()).isEqualTo(Tenant.DEFAULT_TENANT_UUID);
    }

    @Test
    @DisplayName("given_contractOnlyInTheWriteTenant_should_rebuildTheStepFromThatContract")
    void given_contractOnlyInTheWriteTenant_should_rebuildTheStepFromThatContract()
        throws Exception {
      // Arrange
      String parentId = saveExercise(tenantA);
      Injector injector =
          InjectorFixture.createInjector(
              UUID.randomUUID().toString(), "step-injector", "step-type-" + UUID.randomUUID());
      injector.setTenantId(tenantA);
      injectorRepository.save(injector);
      AttackPattern attackPattern = AttackPatternFixture.createDefaultAttackPattern(tenantA);
      String attackPatternId = attackPatternRepository.save(attackPattern).getId();
      String contractId = persistStepContract(tenantA);
      entityManager.flush();
      InjectorContract contract = injectorContractRepository.findById(contractId).orElseThrow();
      contract.addInjector(injector);
      contract.setAttackPatterns(
          List.of(attackPatternRepository.findById(attackPatternId).orElseThrow()));
      injectorContractRepository.save(contract);
      entityManager.flush();
      entityManager.clear();
      String exerciseName = uniqueName();
      byte[] zip =
          exerciseWorkflowZip(
              exerciseName,
              stepData -> {
                ObjectNode contractNode = mapper.createObjectNode();
                contractNode.put("injector_contract_id", contractId);
                stepData.set("inject_injector_contract", contractNode);
              });

      // Act
      importZip(parentId, zip, tenantA).andExpect(status().isOk());

      // Assert
      JsonNode stored = storedStepData(exerciseName);
      assertThat(stored.path("inject_injector").asText())
          .as("the injector of the step comes from the contract of the write tenant")
          .isEqualTo(injector.getId());
      assertThat(stored.path("inject_attack_patterns"))
          .extracting(node -> node.path("attack_pattern_id").asText())
          .containsExactly(attackPatternId);
    }
  }

  @Nested
  @DisplayName("Entity events of an import, caller in two tenants, no selector")
  class ImportEvents {

    @Test
    @DisplayName(
        "given_parentInOneOfTwoScopeTenants_should_attributeTheEventsOfTheImportedRowsToIt")
    void given_parentInOneOfTwoScopeTenants_should_attributeTheEventsOfTheImportedRowsToIt()
        throws Exception {
      // Arrange
      TenantContext.clearCurrentTenant();
      String parentId = saveExercise(tenantA);
      String contractId = persistStepContract(tenantA);
      byte[] zip =
          exerciseWorkflowZip(
              uniqueName(),
              stepData -> {
                ObjectNode contract = mapper.createObjectNode();
                contract.put("injector_contract_id", contractId);
                stepData.set("inject_injector_contract", contract);
              });
      events.clear();

      // Act
      importZip(parentId, zip).andExpect(status().isOk());

      // Assert
      assertThat(events.stream(BaseEvent.class).map(BaseEvent::getTenantId).toList())
          .as("a scope of two tenants pins none: the events take the tenant of the parent")
          .isNotEmpty()
          .containsOnly(tenantA);
    }
  }

  @Nested
  @DisplayName("Payload reuse, non-admin caller, header route, ambient tenant on the default one")
  class PayloadReuse {

    @BeforeEach
    void registerInjectorAndLeaveTheDefaultTenantAmbient() throws Exception {
      builtinConnectorRegistration.register(openaevInjectorIntegrationFactory, tenantA);
      // The caller is a member of A only: the header route names A while the thread of the request
      // carries no tenant, so the ambient tenant falls back to the default one.
      tenantHelper.detachCurrentUserFromTenant(tenantB);
      tenantHelper.grantCapabilitiesInTenant(tenantA, Set.of(Capability.MANAGE_ASSESSMENT));
      TenantContext.clearCurrentTenant();
      assertThat(TenantContext.getCurrentTenant()).isEqualTo(Tenant.DEFAULT_TENANT_UUID);
    }

    @Test
    @WithMockUser
    @DisplayName("given_readRightInTheWriteTenantOnly_should_reuseTheSameContentPayload")
    void given_readRightInTheWriteTenantOnly_should_reuseTheSameContentPayload() throws Exception {
      // Arrange
      tenantHelper.grantCapabilitiesInTenant(tenantA, Set.of(Capability.ACCESS_THREAT_ARSENALS));
      TenantContext.clearCurrentTenant();
      String parentId = saveExercise(tenantA);
      String payloadName = uniqueName();
      importPayloadStep(parentId, payloadName);

      // Act
      importPayloadStep(parentId, payloadName);

      // Assert
      assertThat(column("SELECT tenant_id FROM payloads WHERE payload_name = ?", payloadName))
          .as("the payload the caller can read in the write tenant is reused, not duplicated")
          .containsExactly(tenantA);
    }

    @Test
    @WithMockUser
    @DisplayName("given_readRightInTheDefaultTenantOnly_should_createACopyOfThePayload")
    void given_readRightInTheDefaultTenantOnly_should_createACopyOfThePayload() throws Exception {
      // Arrange
      tenantHelper.grantCapabilitiesInTenant(
          Tenant.DEFAULT_TENANT_UUID, Set.of(Capability.ACCESS_THREAT_ARSENALS));
      TenantContext.clearCurrentTenant();
      String parentId = saveExercise(tenantA);
      String payloadName = uniqueName();
      importPayloadStep(parentId, payloadName);

      // Act
      importPayloadStep(parentId, payloadName);

      // Assert
      assertThat(column("SELECT tenant_id FROM payloads WHERE payload_name = ?", payloadName))
          .as("a right held in another tenant than the write tenant does not allow the reuse")
          .containsExactly(tenantA, tenantA);
    }

    private void importPayloadStep(String parentId, String payloadName) throws Exception {
      byte[] zip =
          exerciseWorkflowZip(uniqueName(), stepWithPayloadRemediation(payloadName, "", ""));
      importZip(parentId, zip, tenantA).andExpect(status().isOk());
    }
  }

  // -- Helpers --

  private ResultActions importZip(String simulationId, byte[] zip) throws Exception {
    return mvc.perform(
        multipart(EXERCISE_URI + "/{simulationId}/injects/import", simulationId)
            .file(new MockMultipartFile("file", zip))
            .with(csrf()));
  }

  /** The same import on the route that names its tenant in the {@code X-Tenant-Ids} header. */
  private ResultActions importZip(String simulationId, byte[] zip, String tenantHeader)
      throws Exception {
    return mvc.perform(
        multipart(EXERCISE_URI + "/{simulationId}/injects/import", simulationId)
            .file(new MockMultipartFile("file", zip))
            .header("X-Tenant-Ids", tenantHeader)
            .with(csrf()));
  }

  private JsonNode storedStepData(String exerciseName) throws Exception {
    List<String> stepData =
        column(
            "SELECT s.step_data::text FROM steps s"
                + " JOIN workflows w ON s.step_workflow_id = w.workflow_id"
                + " JOIN exercises e ON w.workflow_simulation_id = e.exercise_id"
                + " WHERE e.exercise_name = ? AND s.step_template_id IS NULL",
            exerciseName + Constants.IMPORTED_OBJECT_NAME_SUFFIX);
    assertThat(stepData).as("exactly one step is imported").hasSize(1);
    return mapper.readTree(stepData.getFirst());
  }

  /** A step of an existing contract referencing {@code documentId} with no bundled file. */
  private Consumer<ObjectNode> stepWithDocument(String contractId, String documentId) {
    return stepData -> {
      ObjectNode contract = mapper.createObjectNode();
      contract.put("injector_contract_id", contractId);
      stepData.set("inject_injector_contract", contract);
      // The link-object shape the exporter writes into step data.
      ObjectNode link = mapper.createObjectNode();
      link.put("document_id", documentId);
      link.put("document_attached", true);
      stepData.set("inject_documents", mapper.createArrayNode().add(link));
    };
  }

  /**
   * A step of a contract absent from this instance, carrying its recreatable payload whose one
   * detection remediation names a platform by id, by collector type, or both.
   */
  private Consumer<ObjectNode> stepWithPayloadRemediation(
      String payloadName, String platformId, String collectorType) {
    return stepData -> {
      ObjectNode contract;
      try {
        contract =
            (ObjectNode)
                mapper
                    .readTree(Files.readAllBytes(Paths.get(MISSING_CONTRACT_WITH_PAYLOAD_FIXTURE)))
                    .at("/scenario_workflow/workflow_steps/0/step_data/inject_injector_contract")
                    .deepCopy();
      } catch (java.io.IOException e) {
        throw new IllegalStateException(e);
      }
      contract.put("injector_contract_id", UUID.randomUUID().toString());
      ObjectNode payload = (ObjectNode) contract.get("injector_contract_payload");
      payload.put("payload_id", UUID.randomUUID().toString());
      payload.put("payload_name", payloadName);
      payload.put("payload_external_id", payloadName);
      ObjectNode remediation = mapper.createObjectNode();
      remediation.put("detection_remediation_values", "detection rule");
      remediation.put("detection_remediation_security_platform", platformId);
      remediation.put("detection_remediation_collector_type", collectorType);
      payload.set("payload_detection_remediations", mapper.createArrayNode().add(remediation));
      stepData.set("inject_injector_contract", contract);
    };
  }

  /** A minimal simulation export whose workflow carries one inject step, shaped by {@code step}. */
  private byte[] exerciseWorkflowZip(String exerciseName, Consumer<ObjectNode> step)
      throws Exception {
    return exerciseWorkflowZip(exerciseName, step, workflow -> {});
  }

  /** The same export, with the workflow node shaped further by {@code workflowShape}. */
  private byte[] exerciseWorkflowZip(
      String exerciseName, Consumer<ObjectNode> step, Consumer<ObjectNode> workflowShape)
      throws Exception {
    ObjectNode root = mapper.createObjectNode();
    root.put("export_version", 1);
    ObjectNode exerciseInfo = mapper.createObjectNode();
    exerciseInfo.put("exercise_id", UUID.randomUUID().toString());
    exerciseInfo.put("exercise_name", exerciseName);
    exerciseInfo.put("exercise_description", "");
    exerciseInfo.put("exercise_subtitle", "");
    exerciseInfo.put("exercise_message_header", "");
    exerciseInfo.put("exercise_message_footer", "");
    exerciseInfo.put("exercise_mail_from", "noreply@openaev.io");
    exerciseInfo.set("exercise_tags", mapper.createArrayNode());
    root.set("exercise_information", exerciseInfo);
    root.set("exercise_tags", mapper.createArrayNode());
    root.set("exercise_documents", mapper.createArrayNode());
    root.set("exercise_teams", mapper.createArrayNode());
    root.set("exercise_users", mapper.createArrayNode());
    root.set("exercise_organizations", mapper.createArrayNode());
    root.set("exercise_injects", mapper.createArrayNode());

    ObjectNode stepData = mapper.createObjectNode();
    stepData.put("inject_id", UUID.randomUUID().toString());
    stepData.put("inject_title", "step with an unbundled reference");
    step.accept(stepData);

    ObjectNode stepNode = mapper.createObjectNode();
    stepNode.put("step_id", "step-ref-0001");
    stepNode.put("step_action_class", "INJECT_EXECUTION");
    stepNode.put("step_limit_execution", 1);
    stepNode.set("step_data", stepData);
    stepNode.set("step_conditions", mapper.createArrayNode());

    ObjectNode workflow = mapper.createObjectNode();
    workflow.put("workflow_version", 2);
    workflow.put("workflow_rate_limit_enabled", false);
    workflow.put("workflow_timeout_enabled", false);
    workflow.put("workflow_safe_mode_enabled", false);
    workflow.set("workflow_scope_rules", mapper.createArrayNode());
    workflow.set("workflow_scope_variables", mapper.createArrayNode());
    workflow.set("workflow_steps", mapper.createArrayNode().add(stepNode));
    workflowShape.accept(workflow);
    root.set("exercise_workflow", workflow);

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

  private String saveExercise(String tenantId) {
    Exercise exercise = ExerciseFixture.createDefaultExercise();
    exercise.setTenant(new Tenant(tenantId));
    String id = exerciseRepository.save(exercise).getId();
    entityManager.flush();
    entityManager.clear();
    return id;
  }

  /** Flushed out of the persistence context, so the importer's lookup issues real SQL. */
  private String saveDocument(String tenantId) {
    Document document = DocumentFixture.getDocumentJpeg();
    document.setTarget("inj-step-ref-" + UUID.randomUUID() + ".jpg");
    document.setTenant(new Tenant(tenantId));
    String id = documentRepository.save(document).getId();
    entityManager.flush();
    entityManager.clear();
    return id;
  }

  private String savePlatform(String tenantId, String name) {
    SecurityPlatform platform = SecurityPlatformFixture.createDefault(name, "EDR");
    platform.setTenant(new Tenant(tenantId));
    String id = securityPlatformRepository.save(platform).getId();
    entityManager.flush();
    entityManager.clear();
    return id;
  }

  /** The step's contract must exist in the write tenant, or the importer skips the step. */
  private String persistStepContract(String tenantId) {
    InjectorContract contract = new InjectorContract();
    contract.setId(UUID.randomUUID().toString());
    contract.setTenant(new Tenant(tenantId));
    contract.setContent("{}");
    contract.setLabels(Map.of("en", "resolvable step contract"));
    contract.setCustom(false);
    contract.setManual(false);
    contract.setNeedsExecutor(false);
    contract.setPlatforms(new Endpoint.PLATFORM_TYPE[0]);
    String id = injectorContractRepository.save(contract).getId();
    entityManager.flush();
    entityManager.clear();
    return id;
  }

  private static String uniqueName() {
    return "inject-import-step-ref-" + UUID.randomUUID();
  }

  /** The document ids persisted in the imported step data, in either serialized shape. */
  private List<String> storedStepDocumentIds(String exerciseName) throws Exception {
    List<String> stepData =
        column(
            "SELECT s.step_data::text FROM steps s"
                + " JOIN workflows w ON s.step_workflow_id = w.workflow_id"
                + " JOIN exercises e ON w.workflow_simulation_id = e.exercise_id"
                + " WHERE e.exercise_name = ? AND s.step_template_id IS NULL",
            exerciseName + Constants.IMPORTED_OBJECT_NAME_SUFFIX);
    assertThat(stepData).as("exactly one step is imported").hasSize(1);
    List<String> ids = new ArrayList<>();
    JsonNode documents = mapper.readTree(stepData.getFirst()).get("inject_documents");
    if (documents instanceof ArrayNode links) {
      for (JsonNode link : links) {
        ids.add(link.isTextual() ? link.asText() : link.get("document_id").asText());
      }
    }
    return ids;
  }

  /**
   * {@code tenant|id} of every platform bound to the imported payload's remediations. The payload
   * is found by name: the import clears the external id of the payloads it recreates.
   */
  private List<String> boundRemediationPlatforms(String payloadName) {
    return column(
        "SELECT a.tenant_id || '|' || a.asset_id FROM detection_remediations dr"
            + " JOIN payloads p ON dr.detection_remediation_payload_id = p.payload_id"
            + " JOIN assets a ON dr.detection_remediation_security_platform = a.asset_id"
            + " WHERE p.payload_name = ?",
        payloadName);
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
