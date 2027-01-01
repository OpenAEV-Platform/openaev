package io.openaev.service.chaining;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.ChainingMappedType;
import io.openaev.database.model.Condition;
import io.openaev.database.model.ConditionType;
import io.openaev.database.model.MappingType;
import io.openaev.database.model.PrimitiveType;
import io.openaev.database.model.ScopeRuleSelectedMode;
import io.openaev.database.model.ScopeRuleSource;
import io.openaev.database.model.ScopeRuleValueType;
import io.openaev.database.model.Step;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.Workflow;
import io.openaev.database.model.WorkflowScopeRule;
import io.openaev.database.model.WorkflowStatus;
import io.openaev.database.repository.WorkflowRepository;
import io.openaev.database.repository.WorkflowScopeRuleRepository;
import io.openaev.rest.exception.ChainingException;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.StepFixture;
import io.openaev.utils.fixtures.WorkflowFixture;
import io.openaev.utils.fixtures.composers.ConditionComposer;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.StepComposer;
import io.openaev.utils.fixtures.composers.WorkflowComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * A root discovery step made in the editor gets its {@code domain} field linked to the {@code
 * domain} values of the global state (a GLOBAL {@code MAPPER}, see {@link StepAutoLinkService}).
 * With no such value in the state, the step must still run, on the scope (#10350).
 *
 * <p>Deliberately NOT {@code @Transactional}: each engine call opens its own transaction.
 */
@WithMockUser(isAdmin = true)
@DisplayName("Root step whose field is linked to the global state")
class RootStepWithoutPoolValueIntegrationTest extends IntegrationTest {

  private static final String SCOPE_DOMAIN = "example.com";
  private static final String FOUND_DOMAIN = "found.example.com";

  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private StepService stepService;
  @Autowired private WorkflowStateService workflowStateService;
  @Autowired private WorkflowRepository workflowRepository;
  @Autowired private WorkflowScopeRuleRepository workflowScopeRuleRepository;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private WorkflowComposer workflowComposer;
  @Autowired private StepComposer stepComposer;
  @Autowired private ConditionComposer conditionComposer;

  private String tenantId;
  private String workflowId;
  private String templateId;

  @BeforeEach
  void launchARunScopedOnADomain() throws Exception {
    tenantId = tenantHelper.createTenant("root-step-no-pool-" + UUID.randomUUID()).getId();
    inTenant(
        () -> {
          Workflow run =
              workflowComposer
                  .forWorkflow(WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN))
                  .withSimulation(
                      exerciseComposer
                          .forExercise(ExerciseFixture.createDefaultExercise())
                          .withTenant(new Tenant(tenantId)))
                  .persist()
                  .get();
          allowDomain(run, SCOPE_DOMAIN);
          workflowId = run.getId();
          templateId = discoveryTemplateLinkedToTheDomainPool(run).getId();
          return null;
        });
  }

  @AfterEach
  void cleanup() {
    tenantHelper.deleteCommittedTenants(tenantId);
  }

  @Test
  @DisplayName(
      "given no domain in the global state, the root step runs once, on the scope domain, with"
          + " its domain field left empty")
  void given_noDomainInTheState_should_runOnTheScopeDomain() {
    // Act
    List<Step> readySteps = readyTheTemplate();

    // Assert: the unresolved mapper gives one batch with no value, expanded on the scope target
    assertThat(readySteps).hasSize(1);
    Step readyStep = readySteps.getFirst();
    assertThat(input(readyStep).has(PrimitiveType.Domain.name())).isFalse();
    JsonObject target =
        JsonParser.parseString(readyStep.getData())
            .getAsJsonObject()
            .getAsJsonObject("_chaining_target");
    assertThat(target.get("type").getAsString()).isEqualTo("MANUAL");
    assertThat(target.get("manual").getAsString()).isEqualTo(SCOPE_DOMAIN);
  }

  @Test
  @DisplayName("given a domain in the global state, the root step gets it in its domain field")
  void given_aDomainInTheState_should_giveItToTheField() {
    // Arrange: a domain the scope does not allow never enters the state
    inTenant(
        () -> {
          allowDomain(workflowRepository.findById(workflowId).orElseThrow(), FOUND_DOMAIN);
          return null;
        });
    inTenant(
        () -> {
          JsonObject output = new JsonObject();
          JsonArray domains = new JsonArray();
          domains.add(FOUND_DOMAIN);
          output.add(PrimitiveType.Domain.name(), domains);
          workflowStateService.syncState(
              output,
              Map.of(
                  PrimitiveType.Domain.name(), ChainingMappedType.primitive(PrimitiveType.Domain)),
              workflowRepository.findById(workflowId).orElseThrow());
          return null;
        });

    // Act
    List<Step> readySteps = readyTheTemplate();

    // Assert
    assertThat(readySteps)
        .isNotEmpty()
        .allSatisfy(
            step ->
                assertThat(input(step).get(PrimitiveType.Domain.name()).getAsString())
                    .isEqualTo(FOUND_DOMAIN));
  }

  private void allowDomain(Workflow run, String domain) {
    workflowScopeRuleRepository.save(
        WorkflowScopeRule.builder()
            .tenant(new Tenant(tenantId))
            .workflow(run)
            .selectedMode(ScopeRuleSelectedMode.ALLOWLIST)
            .ruleSource(ScopeRuleSource.MANUAL)
            .valueType(ScopeRuleValueType.DOMAIN)
            .ruleValue(domain)
            .build());
  }

  /**
   * A step template with no parent and no event, its {@code domain} field linked to the global
   * state as {@link StepAutoLinkService} links a field typed {@code domain}.
   */
  private Step discoveryTemplateLinkedToTheDomainPool(Workflow run) {
    Step template = StepFixture.getDefaultStepTemplate();
    template.setWorkflow(run);
    StepComposer.Composer composed = stepComposer.forStep(template).persist();
    Condition domainMapper = new Condition();
    domainMapper.setType(ConditionType.MAPPER);
    domainMapper.setMappingType(MappingType.GLOBAL);
    domainMapper.setKey("domain");
    domainMapper.setKeyTypes(List.of(PrimitiveType.Domain));
    domainMapper.setWorkflowId(run.getId());
    conditionComposer.forCondition(domainMapper).withStep(composed).persist();
    return composed.get();
  }

  /** Readies the template as the run's evaluation does, minus the queue publication. */
  private List<Step> readyTheTemplate() {
    return inTenant(
        () -> {
          Workflow run = workflowRepository.findById(workflowId).orElseThrow();
          try {
            return stepService.createReadySteps(
                stepService.findStepTemplateById(templateId), run, null);
          } catch (ChainingException e) {
            throw new IllegalStateException(e);
          }
        });
  }

  private static JsonObject input(Step step) {
    return JsonParser.parseString(step.getInput()).getAsJsonObject();
  }

  private <T> T inTenant(Supplier<T> work) {
    return tenantTx.execute(TxCtx.forTenant(tenantId), work);
  }
}
