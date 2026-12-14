package io.openaev.service.chaining;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Asset;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.ScopeRuleSelectedMode;
import io.openaev.database.model.ScopeRuleSource;
import io.openaev.database.model.ScopeRuleValueType;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.Workflow;
import io.openaev.database.model.WorkflowScopeRule;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.WorkflowFixture;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.fixtures.composers.WorkflowComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * A manual target value stands for an endpoint of the workflow tenant only. The workflow lives in
 * tenant A; tenant B holds an endpoint with the same IP and hostname, and the scope holds both
 * tenants.
 */
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("Manual targets resolve to endpoints of the workflow tenant only")
class ScopeManualTargetEndpointTenantTest extends IntegrationTest {

  private static final String DOMAIN = "filigran.io";
  private static final String HOSTNAME = "www.filigran.io";
  private static final String IP = "10.20.30.40";
  // Stored in upper case on the endpoint, delivered in lower case by a discovery
  private static final String IPV6_STORED = "2001:DB8::40";
  private static final String IPV6_DISCOVERED = "2001:db8::40";

  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private ScopeService scopeService;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private WorkflowComposer workflowComposer;

  private String tenantA;
  private String tenantB;
  private String workflowId;
  private String endpointInA;

  @BeforeEach
  void seedWorkflowOfTenantAAndSameEndpointInBothTenants() throws Exception {
    endpointComposer.reset();
    scenarioComposer.reset();
    workflowComposer.reset();
    tenantA = tenantHelper.createTenantWithCurrentUser("manual-target-a").getId();
    tenantB = tenantHelper.createTenantWithCurrentUser("manual-target-b").getId();
    endpointInA = saveEndpoint(tenantA, "manual-target-own");
    saveEndpoint(tenantB, "manual-target-foreign");

    Scenario scenario = ScenarioFixture.getScenario();
    scenario.setTenant(new Tenant(tenantA));
    Workflow workflow = WorkflowFixture.getDefaultWorkflowTemplate();
    workflow
        .getWorkflowScopeRules()
        .addAll(
            List.of(
                allowRule(workflow, ScopeRuleValueType.DOMAIN, DOMAIN),
                allowRule(workflow, ScopeRuleValueType.IP, IP),
                allowRule(workflow, ScopeRuleValueType.IP, IPV6_DISCOVERED)));
    workflowComposer
        .forWorkflow(workflow)
        .withScenario(scenarioComposer.forScenario(scenario))
        .persist();
    workflowId = workflow.getId();
    entityManager.flush();
    entityManager.clear();
  }

  @Test
  @DisplayName(
      "given an IP matching an in-scope endpoint in both tenants when resolving the manual targets"
          + " then only the endpoint of the workflow tenant is targeted")
  void given_ipMatchingEndpointsOfBothTenants_should_resolveOnlyTheWorkflowTenantEndpoint() {
    // Arrange
    tenantTx.setScopeOnCurrentTransaction(TxCtx.forTenants(List.of(tenantA, tenantB)));

    // Act
    ScopeService.ManualTargets targets =
        scopeService.getValidManualTargetsFromScopeAndLocalState(workflowId, "no-step");

    // Assert
    assertThat(targets.endpoints()).extracting(Asset::getId).containsExactly(endpointInA);
    assertThat(targets.values()).containsExactly(DOMAIN);
  }

  @Test
  @DisplayName(
      "given an IPv6 stored in upper case when a value names it in lower case then the value"
          + " stands for the endpoint")
  void given_ipv6InAnotherCase_should_resolveTheEndpoint() {
    // Arrange
    tenantTx.setScopeOnCurrentTransaction(TxCtx.forTenant(tenantA));

    // Act
    ScopeService.ManualTargets targets =
        scopeService.getValidManualTargetsFromScopeAndLocalState(workflowId, "no-step");

    // Assert
    assertThat(targets.values()).doesNotContain(IPV6_DISCOVERED);
    assertThat(targets.valuesByEndpointId().get(endpointInA))
        .containsExactlyInAnyOrder(IP, IPV6_DISCOVERED);
  }

  private String saveEndpoint(String tenantId, String name) {
    Endpoint endpoint =
        EndpointFixture.createEndpoint(
            name,
            Endpoint.PLATFORM_TYPE.Linux,
            Endpoint.PLATFORM_ARCH.x86_64,
            HOSTNAME,
            new String[] {IP, IPV6_STORED});
    endpoint.setTenant(new Tenant(tenantId));
    endpointComposer.forEndpoint(endpoint).persist();
    return endpoint.getId();
  }

  private static WorkflowScopeRule allowRule(
      Workflow workflow, ScopeRuleValueType valueType, String value) {
    return WorkflowScopeRule.builder()
        .selectedMode(ScopeRuleSelectedMode.ALLOWLIST)
        .ruleSource(ScopeRuleSource.MANUAL)
        .valueType(valueType)
        .ruleValue(value)
        .workflow(workflow)
        .build();
  }
}
