package io.openaev.engine;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.config.ExpectsEmptyScopeReads;
import io.openaev.database.model.Agent;
import io.openaev.database.model.BaseInjectExpectation;
import io.openaev.database.model.Collector;
import io.openaev.database.model.DetectionInjectExpectation;
import io.openaev.database.model.InjectExpectationResult;
import io.openaev.database.model.Tenant;
import io.openaev.engine.model.injectexpectation.EsInjectExpectation;
import io.openaev.engine.model.injectexpectation.InjectExpectationHandler;
import io.openaev.utils.fixtures.AgentFixture;
import io.openaev.utils.fixtures.AssetGroupFixture;
import io.openaev.utils.fixtures.CollectorFixture;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.InjectExpectationFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.SecurityPlatformFixture;
import io.openaev.utils.fixtures.composers.AssetGroupComposer;
import io.openaev.utils.fixtures.composers.CollectorComposer;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.InjectExpectationComposer;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.fixtures.composers.SecurityPlatformComposer;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.RabbitMQTestListener;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.transaction.annotation.Transactional;

/**
 * Regression tests for the expectation indexing query under multi-tenancy v2 filtering, with the
 * {@code collectors} table activated as in production.
 *
 * <p>The default test profile activates no table, so the whole indexing pipeline runs with the
 * tenant statement inspector inert — which is exactly how the production regression slipped
 * through: with {@code collectors} active, {@code findForIndexing}'s collector joins are wrapped in
 * {@code can_access_tenant}, and the (then scope-less) engine sync sweep silently indexed every
 * collector-sourced security platform attribution as empty. Asset-sourced attributions (e.g. a
 * scanner registered as a security platform asset) kept working, which is why only collector-backed
 * platforms (EDRs such as Microsoft Defender) went dark.
 *
 * <p>These tests pin the two halves of the fix: the sweep must run under an explicit tenant scope
 * (the fail-closed test), and the collector joins must be tenant-correlated because built-in
 * collectors share the same {@code collector_id} across tenants (the cross-tenant test).
 */
@Transactional
@WithMockUser
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestExecutionListeners(
    value = {RabbitMQTestListener.class},
    mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
@DisplayName("findForIndexing under tenant filtering (collectors active)")
class IndexingTenantScopeRegressionTest extends IntegrationTest {

  @Autowired private InjectExpectationHandler injectExpectationHandler;

  @Autowired private AssetGroupComposer assetGroupComposer;
  @Autowired private CollectorComposer collectorComposer;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private InjectExpectationComposer injectExpectationComposer;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private SecurityPlatformComposer securityPlatformComposer;

  /** A point in time used as the {@code :from} parameter — 1 hour ago. */
  private static final Instant FROM = Instant.now().minus(1, ChronoUnit.HOURS);

  @BeforeEach
  void setUp() {
    assetGroupComposer.reset();
    collectorComposer.reset();
    endpointComposer.reset();
    injectComposer.reset();
    injectExpectationComposer.reset();
    scenarioComposer.reset();
    securityPlatformComposer.reset();
  }

  /**
   * Sets the transaction-local tenant scope, simulating what the tenant-scoped transaction
   * primitive does when the engine sync job opens its {@code allTenants()} sweep (the intention is
   * resolved into an explicit tenant list).
   */
  private void setScope(String scope) {
    entityManager
        .createNativeQuery("SELECT set_config('app.current_tenants', :scope, true)")
        .setParameter("scope", scope)
        .getSingleResult();
  }

  /**
   * Persists an agentless detection expectation (under scenario/inject/endpoint) carrying a
   * collector-sourced result, and returns its id. The collector itself is created by the caller.
   */
  private String persistExpectationFilledByCollector(Collector collector) {
    return persistExpectationWithResults(
        List.of(
            InjectExpectationResult.builder()
                .sourceId(collector.getId())
                .sourceType("collector")
                .sourceName(collector.getName())
                .result("detected")
                .score(100.0)
                .date(Instant.now())
                .build()));
  }

  /**
   * Persists an agentless detection expectation (under scenario/inject/endpoint) carrying the given
   * results, and returns its id.
   */
  private String persistExpectationWithResults(List<InjectExpectationResult> results) {
    EndpointComposer.Composer endpointWrapper =
        endpointComposer.forEndpoint(EndpointFixture.createEndpoint());
    endpointWrapper.persist();

    BaseInjectExpectation expectation =
        InjectExpectationFixture.createDefaultDetectionInjectExpectation();
    expectation.setResults(results);
    InjectExpectationComposer.Composer expectationWrapper =
        injectExpectationComposer.forExpectation(expectation).withEndpoint(endpointWrapper);

    InjectComposer.Composer injectWrapper =
        injectComposer
            .forInject(InjectFixture.getDefaultInject())
            .withExpectation(expectationWrapper);
    scenarioComposer
        .forScenario(ScenarioFixture.createDefaultIncidentResponseScenario())
        .withInject(injectWrapper)
        .persist();
    entityManager.flush();
    entityManager.clear();
    return expectation.getId();
  }

  private EsInjectExpectation fetchDoc(String expectationId) {
    return injectExpectationHandler.fetch(FROM, 5000).stream()
        .filter(es -> es.getBase_id().equals(expectationId))
        .findFirst()
        .orElseThrow();
  }

  @Test
  @DisplayName("a scoped sweep attributes the collector's security platform")
  void given_collectorFilledExpectation_when_sweepIsScoped_should_attributeSecurityPlatform() {
    setScope(Tenant.DEFAULT_TENANT_UUID);

    SecurityPlatformComposer.Composer securityPlatform =
        securityPlatformComposer
            .forSecurityPlatform(SecurityPlatformFixture.createDefault("EDR scoped", "EDR"))
            .persist();
    Collector collector =
        collectorComposer
            .forCollector(CollectorFixture.createDefaultCollector("collector-edr-scoped"))
            .withSecurityPlatform(securityPlatform)
            .persist()
            .get();

    String expectationId = persistExpectationFilledByCollector(collector);

    assertThat(fetchDoc(expectationId).getBase_security_platforms_side())
        .contains(securityPlatform.get().getId());
  }

  @Test
  @ExpectsEmptyScopeReads("the sweep with no scope is the subject: it reads nothing")
  @DisplayName("a scope-less sweep indexes nothing, not even the expectation (the incident shape)")
  void given_collectorFilledExpectation_when_sweepIsNotScoped_should_indexNothing() {
    // Arrange with a scope so the composers can write the collector row...
    setScope(Tenant.DEFAULT_TENANT_UUID);
    SecurityPlatformComposer.Composer securityPlatform =
        securityPlatformComposer
            .forSecurityPlatform(SecurityPlatformFixture.createDefault("EDR unscoped", "EDR"))
            .persist();
    Collector collector =
        collectorComposer
            .forCollector(CollectorFixture.createDefaultCollector("collector-edr-unscoped"))
            .withSecurityPlatform(securityPlatform)
            .persist()
            .get();
    String expectationId = persistExpectationFilledByCollector(collector);

    // ...then drop the scope, as the engine sync sweep did before it carried allTenants():
    // can_access_tenant is fail-closed on every table the document is built from, so the sweep
    // reads no row at all and the expectation is not indexed.
    setScope("");

    assertThat(injectExpectationHandler.fetch(FROM, 5000))
        .extracting(EsInjectExpectation::getBase_id)
        .doesNotContain(expectationId);
  }

  @Test
  @DisplayName("a sweep scoped to one tenant does not attribute another tenant's platform asset")
  void given_platformAssetOfAnotherTenant_when_sweepIsScoped_should_notAttributeIt() {
    // Arrange: an expectation of the default tenant answered by a collector of its own tenant and
    // by a security platform asset of another tenant. The collectors join is tenant-correlated, so
    // it cannot show the predicate; the assets join matches on the asset id alone, so only the
    // tenant predicate the inspector adds to it removes the other tenant's asset.
    setScope(Tenant.DEFAULT_TENANT_UUID);
    SecurityPlatformComposer.Composer ownPlatform =
        securityPlatformComposer
            .forSecurityPlatform(SecurityPlatformFixture.createDefault("EDR own tenant", "EDR"))
            .persist();
    Collector collector =
        collectorComposer
            .forCollector(CollectorFixture.createDefaultCollector("collector-edr-own-tenant"))
            .withSecurityPlatform(ownPlatform)
            .persist()
            .get();
    String tenantB = UUID.randomUUID().toString();
    entityManager
        .createNativeQuery("INSERT INTO tenants (tenant_id, tenant_name) VALUES (:id, :name)")
        .setParameter("id", tenantB)
        .setParameter("name", "tenant-b-" + tenantB)
        .executeUpdate();
    String foreignPlatformId = UUID.randomUUID().toString();
    entityManager
        .createNativeQuery(
            "INSERT INTO assets (asset_id, asset_name, asset_type, tenant_id)"
                + " VALUES (:id, :name, 'SecurityPlatform', :tenant)")
        .setParameter("id", foreignPlatformId)
        .setParameter("name", "EDR tenant B " + foreignPlatformId)
        .setParameter("tenant", tenantB)
        .executeUpdate();
    String expectationId =
        persistExpectationWithResults(
            List.of(
                InjectExpectationResult.builder()
                    .sourceId(collector.getId())
                    .sourceType("collector")
                    .sourceName(collector.getName())
                    .result("detected")
                    .score(100.0)
                    .date(Instant.now())
                    .build(),
                InjectExpectationResult.builder()
                    .sourceId(foreignPlatformId)
                    .sourceType("security-platform")
                    .sourceName("EDR tenant B")
                    .result("detected")
                    .score(100.0)
                    .date(Instant.now())
                    .build()));

    // Act
    Set<String> platforms = fetchDoc(expectationId).getBase_security_platforms_side();

    // Assert: positive first, so an empty array cannot satisfy the negative on its own.
    assertThat(platforms)
        .contains(ownPlatform.get().getId())
        .as("a platform asset of a tenant outside the scope must not be attributed")
        .doesNotContain(foreignPlatformId);
  }

  @Test
  @DisplayName("an all-tenant sweep does not attribute another tenant's security platform")
  void given_sameCollectorIdInAnotherTenant_should_notAttributeForeignSecurityPlatform() {
    String tenantB = UUID.randomUUID().toString();
    // The sweep sees every tenant at once (resolved allTenants() scope).
    setScope(Tenant.DEFAULT_TENANT_UUID + "," + tenantB);

    SecurityPlatformComposer.Composer platformA =
        securityPlatformComposer
            .forSecurityPlatform(SecurityPlatformFixture.createDefault("EDR tenant A", "EDR"))
            .persist();
    SecurityPlatformComposer.Composer platformB =
        securityPlatformComposer
            .forSecurityPlatform(SecurityPlatformFixture.createDefault("EDR tenant B", "EDR"))
            .persist();
    Collector collector =
        collectorComposer
            .forCollector(CollectorFixture.createDefaultCollector("collector-edr-shared"))
            .withSecurityPlatform(platformA)
            .persist()
            .get();
    // Built-in collectors share the same collector_id across tenants (composite PK
    // (collector_id, tenant_id)): create the same collector id under another tenant, pointing at
    // that tenant's own security platform.
    entityManager
        .createNativeQuery("INSERT INTO tenants (tenant_id, tenant_name) VALUES (:id, :name)")
        .setParameter("id", tenantB)
        .setParameter("name", "tenant-b-" + tenantB)
        .executeUpdate();
    entityManager
        .createNativeQuery(
            "INSERT INTO collectors (collector_id, tenant_id, collector_name, collector_type,"
                + " collector_period, collector_external, collector_security_platform)"
                + " VALUES (:id, :tenant, :name, :type, 60, true, :platform)")
        .setParameter("id", collector.getId())
        .setParameter("tenant", tenantB)
        .setParameter("name", collector.getName())
        .setParameter("type", "collector-edr-shared-tenant-b")
        .setParameter("platform", platformB.get().getId())
        .executeUpdate();

    String expectationId = persistExpectationFilledByCollector(collector);

    // The expectation belongs to the default tenant: only that tenant's collector row may
    // attribute its platform, even though the other tenant's row shares the collector id and is
    // visible to the all-tenant sweep.
    assertThat(fetchDoc(expectationId).getBase_security_platforms_side())
        .contains(platformA.get().getId())
        .doesNotContain(platformB.get().getId());
  }

  /**
   * Agent-level children contribute their collector-sourced results to the parent (agentless)
   * document through the {@code agent_security_platforms} CTE, whose collectors join must be
   * tenant-correlated exactly like the {@code sp_self} one.
   */
  @Test
  @DisplayName("agent-level child results are attributed through the same tenant-correlated join")
  void given_agentChildFilledByCollector_when_sweepIsScoped_should_attributeSecurityPlatform() {
    setScope(Tenant.DEFAULT_TENANT_UUID);

    SecurityPlatformComposer.Composer securityPlatform =
        securityPlatformComposer
            .forSecurityPlatform(SecurityPlatformFixture.createDefault("EDR child", "EDR"))
            .persist();
    Collector collector =
        collectorComposer
            .forCollector(CollectorFixture.createDefaultCollector("collector-edr-child"))
            .withSecurityPlatform(securityPlatform)
            .persist()
            .get();

    EndpointComposer.Composer endpointWrapper =
        endpointComposer.forEndpoint(EndpointFixture.createEndpoint());
    endpointWrapper.persist();

    BaseInjectExpectation agentlessExpectation =
        InjectExpectationFixture.createDefaultDetectionInjectExpectation();
    InjectExpectationComposer.Composer agentlessExpectationWrapper =
        injectExpectationComposer
            .forExpectation(agentlessExpectation)
            .withEndpoint(endpointWrapper);

    Agent agent = AgentFixture.createDefaultAgentService();
    agent.setAsset(endpointWrapper.get());
    entityManager.persist(agent);
    entityManager.flush();
    Agent persistedAgent = entityManager.getReference(Agent.class, agent.getId());

    DetectionInjectExpectation agentExpectation =
        InjectExpectationFixture.createDefaultDetectionInjectExpectation();
    agentExpectation.setAgent(persistedAgent);
    agentExpectation.setResults(
        List.of(
            InjectExpectationResult.builder()
                .sourceId(collector.getId())
                .sourceType("collector")
                .sourceName(collector.getName())
                .result("detected")
                .score(100.0)
                .date(Instant.now())
                .build()));
    InjectExpectationComposer.Composer agentExpectationWrapper =
        injectExpectationComposer.forExpectation(agentExpectation).withEndpoint(endpointWrapper);

    InjectComposer.Composer injectWrapper =
        injectComposer
            .forInject(InjectFixture.getDefaultInject())
            .withExpectation(agentlessExpectationWrapper)
            .withExpectation(agentExpectationWrapper);
    scenarioComposer
        .forScenario(ScenarioFixture.createDefaultIncidentResponseScenario())
        .withInject(injectWrapper)
        .persist();
    entityManager.flush();
    entityManager.clear();

    assertThat(fetchDoc(agentlessExpectation.getId()).getBase_security_platforms_side())
        .contains(securityPlatform.get().getId());
  }

  /**
   * Asset-group parent documents roll their agent-level children's platforms up too, but only the
   * children of THEIR OWN group: an inject targeting two asset groups must not cross-attribute one
   * group's platforms onto the other group's synthesis document.
   */
  @Test
  @DisplayName("asset-group docs roll up their own group's children platforms only")
  void given_assetGroupExpectation_should_attributeOwnGroupChildrenPlatformsOnly() {
    setScope(Tenant.DEFAULT_TENANT_UUID);

    SecurityPlatformComposer.Composer platformOwnGroup =
        securityPlatformComposer
            .forSecurityPlatform(SecurityPlatformFixture.createDefault("EDR own group", "EDR"))
            .persist();
    SecurityPlatformComposer.Composer platformOtherGroup =
        securityPlatformComposer
            .forSecurityPlatform(SecurityPlatformFixture.createDefault("EDR other group", "EDR"))
            .persist();
    Collector ownCollector =
        collectorComposer
            .forCollector(CollectorFixture.createDefaultCollector("collector-edr-own-group"))
            .withSecurityPlatform(platformOwnGroup)
            .persist()
            .get();
    Collector otherCollector =
        collectorComposer
            .forCollector(CollectorFixture.createDefaultCollector("collector-edr-other-group"))
            .withSecurityPlatform(platformOtherGroup)
            .persist()
            .get();

    AssetGroupComposer.Composer ownGroup =
        assetGroupComposer.forAssetGroup(AssetGroupFixture.createDefaultAssetGroup("own-group"));
    AssetGroupComposer.Composer otherGroup =
        assetGroupComposer.forAssetGroup(AssetGroupFixture.createDefaultAssetGroup("other-group"));

    // The group-level synthesis expectation of the OWN group (no asset, no agent).
    BaseInjectExpectation groupExpectation =
        InjectExpectationFixture.createDefaultDetectionInjectExpectation();
    InjectExpectationComposer.Composer groupExpectationWrapper =
        injectExpectationComposer.forExpectation(groupExpectation).withAssetGroup(ownGroup);

    InjectComposer.Composer injectWrapper =
        injectComposer
            .forInject(InjectFixture.getDefaultInject())
            .withExpectation(groupExpectationWrapper)
            .withExpectation(agentChildExpectation(ownCollector, ownGroup, "endpoint-own-group"))
            .withExpectation(
                agentChildExpectation(otherCollector, otherGroup, "endpoint-other-group"));
    scenarioComposer
        .forScenario(ScenarioFixture.createDefaultIncidentResponseScenario())
        .withInject(injectWrapper)
        .persist();
    entityManager.flush();
    entityManager.clear();

    assertThat(fetchDoc(groupExpectation.getId()).getBase_security_platforms_side())
        .contains(platformOwnGroup.get().getId())
        .doesNotContain(platformOtherGroup.get().getId());
  }

  /**
   * An asset group whose members are agentless: the results sit on the asset-level rows (each asset
   * is its own leaf), the asset-group row carries none. The group document must still carry the
   * platforms of its leaves, as the inject screen does through getLeaves.
   */
  @Test
  @DisplayName("asset-group docs roll up the platforms of their agentless asset-level leaves")
  void given_agentlessAssetGroup_should_attributeAssetLevelLeavesPlatforms() {
    setScope(Tenant.DEFAULT_TENANT_UUID);

    SecurityPlatformComposer.Composer platform =
        securityPlatformComposer
            .forSecurityPlatform(SecurityPlatformFixture.createDefault("Scanner leaf", "EDR"))
            .persist();
    SecurityPlatformComposer.Composer platformOtherGroup =
        securityPlatformComposer
            .forSecurityPlatform(
                SecurityPlatformFixture.createDefault("Scanner other group", "EDR"))
            .persist();
    Collector collector = collectorFor("collector-agentless-leaf", platform);
    Collector otherCollector = collectorFor("collector-agentless-other", platformOtherGroup);

    AssetGroupComposer.Composer ownGroup =
        assetGroupComposer.forAssetGroup(AssetGroupFixture.createDefaultAssetGroup("agentless"));
    AssetGroupComposer.Composer otherGroup =
        assetGroupComposer.forAssetGroup(AssetGroupFixture.createDefaultAssetGroup("other"));
    BaseInjectExpectation groupExpectation =
        InjectExpectationFixture.createDefaultDetectionInjectExpectation();

    persistInject(
        injectComposer
            .forInject(InjectFixture.getDefaultInject())
            .withExpectation(
                injectExpectationComposer.forExpectation(groupExpectation).withAssetGroup(ownGroup))
            .withExpectation(agentlessAssetChildExpectation(collector, ownGroup))
            .withExpectation(agentlessAssetChildExpectation(collector, ownGroup))
            .withExpectation(agentlessAssetChildExpectation(otherCollector, otherGroup)));

    assertThat(fetchDoc(groupExpectation.getId()).getBase_security_platforms_side())
        .contains(platform.get().getId())
        .doesNotContain(platformOtherGroup.get().getId());
  }

  /**
   * A mixed group: one member carries an agent (its leaf is the agent row, its asset row only holds
   * the rolled-up score), the other is agentless (its asset row is the leaf). Both leaves
   * contribute; the asset row of the agent-bearing member is not a leaf, so a stray result on it
   * does not.
   */
  @Test
  @DisplayName("mixed asset-group docs roll up agent leaves and agentless asset leaves")
  void given_mixedAssetGroup_should_attributeBothKindsOfLeaves() {
    setScope(Tenant.DEFAULT_TENANT_UUID);

    SecurityPlatformComposer.Composer agentPlatform =
        securityPlatformComposer
            .forSecurityPlatform(SecurityPlatformFixture.createDefault("EDR mixed", "EDR"))
            .persist();
    SecurityPlatformComposer.Composer agentlessPlatform =
        securityPlatformComposer
            .forSecurityPlatform(SecurityPlatformFixture.createDefault("Scanner mixed", "EDR"))
            .persist();
    SecurityPlatformComposer.Composer notALeafPlatform =
        securityPlatformComposer
            .forSecurityPlatform(SecurityPlatformFixture.createDefault("Not a leaf", "EDR"))
            .persist();
    Collector agentCollector = collectorFor("collector-mixed-agent", agentPlatform);
    Collector agentlessCollector = collectorFor("collector-mixed-agentless", agentlessPlatform);
    Collector notALeafCollector = collectorFor("collector-mixed-not-leaf", notALeafPlatform);

    AssetGroupComposer.Composer group =
        assetGroupComposer.forAssetGroup(AssetGroupFixture.createDefaultAssetGroup("mixed"));
    BaseInjectExpectation groupExpectation =
        InjectExpectationFixture.createDefaultDetectionInjectExpectation();

    // The agent-bearing member: its agent row (the leaf) and its asset row (the score holder)
    EndpointComposer.Composer agentEndpoint =
        endpointComposer.forEndpoint(EndpointFixture.createEndpoint());
    agentEndpoint.persist();
    BaseInjectExpectation agentAssetRow =
        InjectExpectationFixture.createDefaultDetectionInjectExpectation();
    agentAssetRow.setResults(List.of(collectorResult(notALeafCollector)));

    persistInject(
        injectComposer
            .forInject(InjectFixture.getDefaultInject())
            .withExpectation(
                injectExpectationComposer.forExpectation(groupExpectation).withAssetGroup(group))
            .withExpectation(
                injectExpectationComposer
                    .forExpectation(agentAssetRow)
                    .withEndpoint(agentEndpoint)
                    .withAssetGroup(group))
            .withExpectation(agentChildExpectationOn(agentCollector, group, agentEndpoint))
            .withExpectation(agentlessAssetChildExpectation(agentlessCollector, group)));

    assertThat(fetchDoc(groupExpectation.getId()).getBase_security_platforms_side())
        .contains(agentPlatform.get().getId(), agentlessPlatform.get().getId())
        .doesNotContain(notALeafPlatform.get().getId());
  }

  /**
   * The agentless leaves go through the same tenant-correlated collectors join: an all-tenant sweep
   * must not attribute the platform of another tenant's collector that shares the collector id.
   */
  @Test
  @DisplayName("agentless asset-group leaves do not attribute another tenant's platform")
  void given_agentlessAssetGroupAndSharedCollectorId_should_notAttributeForeignPlatform() {
    String tenantB = UUID.randomUUID().toString();
    setScope(Tenant.DEFAULT_TENANT_UUID + "," + tenantB);

    SecurityPlatformComposer.Composer platformA =
        securityPlatformComposer
            .forSecurityPlatform(SecurityPlatformFixture.createDefault("Scanner tenant A", "EDR"))
            .persist();
    SecurityPlatformComposer.Composer platformB =
        securityPlatformComposer
            .forSecurityPlatform(SecurityPlatformFixture.createDefault("Scanner tenant B", "EDR"))
            .persist();
    Collector collector = collectorFor("collector-agentless-shared", platformA);
    entityManager
        .createNativeQuery("INSERT INTO tenants (tenant_id, tenant_name) VALUES (:id, :name)")
        .setParameter("id", tenantB)
        .setParameter("name", "tenant-b-" + tenantB)
        .executeUpdate();
    entityManager
        .createNativeQuery(
            "INSERT INTO collectors (collector_id, tenant_id, collector_name, collector_type,"
                + " collector_period, collector_external, collector_security_platform)"
                + " VALUES (:id, :tenant, :name, :type, 60, true, :platform)")
        .setParameter("id", collector.getId())
        .setParameter("tenant", tenantB)
        .setParameter("name", collector.getName())
        .setParameter("type", "collector-agentless-shared-tenant-b")
        .setParameter("platform", platformB.get().getId())
        .executeUpdate();

    AssetGroupComposer.Composer group =
        assetGroupComposer.forAssetGroup(AssetGroupFixture.createDefaultAssetGroup("shared"));
    BaseInjectExpectation groupExpectation =
        InjectExpectationFixture.createDefaultDetectionInjectExpectation();

    persistInject(
        injectComposer
            .forInject(InjectFixture.getDefaultInject())
            .withExpectation(
                injectExpectationComposer.forExpectation(groupExpectation).withAssetGroup(group))
            .withExpectation(agentlessAssetChildExpectation(collector, group)));

    assertThat(fetchDoc(groupExpectation.getId()).getBase_security_platforms_side())
        .contains(platformA.get().getId())
        .doesNotContain(platformB.get().getId());
  }

  private Collector collectorFor(String type, SecurityPlatformComposer.Composer platform) {
    return collectorComposer
        .forCollector(CollectorFixture.createDefaultCollector(type))
        .withSecurityPlatform(platform)
        .persist()
        .get();
  }

  private static InjectExpectationResult collectorResult(Collector collector) {
    return InjectExpectationResult.builder()
        .sourceId(collector.getId())
        .sourceType("collector")
        .sourceName(collector.getName())
        .result("detected")
        .score(100.0)
        .date(Instant.now())
        .build();
  }

  private void persistInject(InjectComposer.Composer injectWrapper) {
    scenarioComposer
        .forScenario(ScenarioFixture.createDefaultIncidentResponseScenario())
        .withInject(injectWrapper)
        .persist();
    entityManager.flush();
    entityManager.clear();
  }

  /**
   * Builds an asset-level detection expectation bound to the given asset group and filled by the
   * given collector, on a fresh endpoint with no agent: the asset row is its own leaf.
   */
  private InjectExpectationComposer.Composer agentlessAssetChildExpectation(
      Collector collector, AssetGroupComposer.Composer group) {
    EndpointComposer.Composer endpointWrapper =
        endpointComposer.forEndpoint(EndpointFixture.createEndpoint());
    endpointWrapper.persist();
    BaseInjectExpectation assetExpectation =
        InjectExpectationFixture.createDefaultDetectionInjectExpectation();
    assetExpectation.setResults(List.of(collectorResult(collector)));
    return injectExpectationComposer
        .forExpectation(assetExpectation)
        .withEndpoint(endpointWrapper)
        .withAssetGroup(group);
  }

  /**
   * Builds an agent-level detection expectation bound to the given asset group and filled by the
   * given collector, on the given endpoint carrying a fresh agent.
   */
  private InjectExpectationComposer.Composer agentChildExpectationOn(
      Collector collector, AssetGroupComposer.Composer group, EndpointComposer.Composer endpoint) {
    Agent agent = AgentFixture.createDefaultAgentService();
    agent.setAsset(endpoint.get());
    entityManager.persist(agent);
    entityManager.flush();
    Agent persistedAgent = entityManager.getReference(Agent.class, agent.getId());

    DetectionInjectExpectation agentExpectation =
        InjectExpectationFixture.createDefaultDetectionInjectExpectation();
    agentExpectation.setAgent(persistedAgent);
    agentExpectation.setResults(List.of(collectorResult(collector)));
    return injectExpectationComposer
        .forExpectation(agentExpectation)
        .withEndpoint(endpoint)
        .withAssetGroup(group);
  }

  /**
   * Builds an agent-level detection expectation bound to the given asset group and filled by the
   * given collector, on a fresh endpoint carrying a fresh agent.
   */
  private InjectExpectationComposer.Composer agentChildExpectation(
      Collector collector, AssetGroupComposer.Composer group, String endpointKey) {
    EndpointComposer.Composer endpointWrapper =
        endpointComposer.forEndpoint(EndpointFixture.createEndpoint());
    endpointWrapper.persist();

    Agent agent = AgentFixture.createDefaultAgentService();
    agent.setAsset(endpointWrapper.get());
    entityManager.persist(agent);
    entityManager.flush();
    Agent persistedAgent = entityManager.getReference(Agent.class, agent.getId());

    DetectionInjectExpectation agentExpectation =
        InjectExpectationFixture.createDefaultDetectionInjectExpectation();
    agentExpectation.setAgent(persistedAgent);
    agentExpectation.setResults(
        List.of(
            InjectExpectationResult.builder()
                .sourceId(collector.getId())
                .sourceType("collector")
                .sourceName(collector.getName())
                .result("detected")
                .score(100.0)
                .date(Instant.now())
                .build()));
    return injectExpectationComposer
        .forExpectation(agentExpectation)
        .withEndpoint(endpointWrapper)
        .withAssetGroup(group);
  }
}
