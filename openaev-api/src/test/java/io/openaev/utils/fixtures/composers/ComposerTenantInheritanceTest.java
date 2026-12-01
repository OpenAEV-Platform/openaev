package io.openaev.utils.fixtures.composers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Tenant;
import io.openaev.utils.fixtures.AgentFixture;
import io.openaev.utils.fixtures.ArticleFixture;
import io.openaev.utils.fixtures.ChannelFixture;
import io.openaev.utils.fixtures.DocumentFixture;
import io.openaev.utils.fixtures.DomainFixture;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.ExecutorFixture;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.OrganizationFixture;
import io.openaev.utils.fixtures.PayloadFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.TagFixture;
import io.openaev.utils.fixtures.TeamFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.TenantRoleFixture;
import io.openaev.utils.fixtures.VulnerabilityFixture;
import io.openaev.utils.fixtures.files.AttackPatternFixture;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.RowTenantScope;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * A child composer takes the tenant of the parent composer that persists it, unless the test chose
 * another tenant for the child. The fixtures stamp the default tenant, so a child nobody attributed
 * carries the default one: it is the case the parent overrides.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("A child composer takes the tenant of its parent")
class ComposerTenantInheritanceTest extends IntegrationTest {

  private static final Tenant DEFAULT_TENANT = new Tenant(Tenant.DEFAULT_TENANT_UUID);

  @Autowired private DataSource dataSource;
  @Autowired private RowTenantScope rowTenantScope;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private TeamComposer teamComposer;
  @Autowired private ArticleComposer articleComposer;
  @Autowired private ChannelComposer channelComposer;
  @Autowired private DocumentComposer documentComposer;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private PayloadComposer payloadComposer;
  @Autowired private AttackPatternComposer attackPatternComposer;
  @Autowired private VulnerabilityComposer vulnerabilityComposer;
  @Autowired private DomainComposer domainComposer;
  @Autowired private TagComposer tagComposer;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private AgentComposer agentComposer;
  @Autowired private ExecutorComposer executorComposer;
  @Autowired private ExecutorFixture executorFixture;
  @Autowired private OrganizationComposer organizationComposer;
  @Autowired private TenantGroupComposer tenantGroupComposer;
  @Autowired private TenantRoleComposer tenantRoleComposer;

  private JdbcTemplate jdbc;
  private Tenant tenantA;
  private Tenant tenantB;

  @BeforeEach
  void setUp() {
    jdbc = new JdbcTemplate(dataSource);
    tenantA = createTenant("composer-a");
    tenantB = createTenant("composer-b");
  }

  /** A parent and one of its children, composed in a tenant chosen by the test. */
  private record Composed(Runnable persistParent, StoredRow child) {}

  /** A row of the child, found by its id once the parent is persisted. */
  private record StoredRow(String table, String idColumn, Supplier<String> id) {}

  private static StoredRow row(String table, String idColumn, Supplier<String> id) {
    return new StoredRow(table, idColumn, id);
  }

  /**
   * Composes the parent in {@code parentTenant}. The child is left unattributed when {@code
   * childTenant} is null, and attributed with {@code withTenant} otherwise.
   */
  @FunctionalInterface
  private interface Pair {
    Composed compose(ComposerTenantInheritanceTest test, Tenant parentTenant, Tenant childTenant);
  }

  private static final String INJECT_CONTRACT_REFUSAL = "injector_contract_fk";
  private static final String AGENT_EXECUTOR_REFUSAL = "agent_executor_id_fk";
  private static final String GROUP_ROLE_REFUSAL =
      "the role and the group are not of the same tenant";

  /**
   * A pair the database ties to one tenant on both sides: the inject names its contract with {@code
   * (contract id, tenant id)}, so the pair persists only when both share a tenant.
   */
  private static final Pair INJECT_AND_CONTRACT =
      (t, parent, own) -> {
        InjectorContractComposer.Composer contract =
            t.injectorContractComposer.forInjectorContract(
                InjectorContractFixture.createDefaultInjectorContract());
        if (own != null) contract.withTenant(own);
        InjectComposer.Composer parentC =
            t.injectComposer
                .forInject(InjectFixture.getDefaultInject())
                .withTenant(parent)
                .withInjectorContract(contract);
        return new Composed(
            parentC::persist,
            row("injectors_contracts", "injector_contract_id", () -> contract.get().getId()));
      };

  /**
   * A pair the database ties to one tenant on both sides: the agent names its executor with {@code
   * (executor id, tenant id)}, so the pair persists only when both share a tenant.
   */
  private static final Pair ENDPOINT_AND_EXECUTOR_OF_ITS_AGENT =
      (t, parent, own) -> {
        ExecutorComposer.Composer executor =
            t.executorComposer.forExecutor(t.executorFixture.createDefaultExecutor("executor"));
        if (own != null) executor.withTenant(own);
        AgentComposer.Composer agent =
            t.agentComposer
                .forAgent(AgentFixture.createDefaultAgentService())
                .withExecutor(executor);
        EndpointComposer.Composer parentC =
            t.endpointComposer
                .forEndpoint(EndpointFixture.createEndpoint())
                .withTenant(parent)
                .withAgent(agent);
        return new Composed(
            parentC::persist, row("executors", "executor_id", () -> executor.get().getId()));
      };

  /** A pair the database ties to one tenant: a group and a role must share their tenant. */
  private static final Pair GROUP_AND_ROLE =
      (t, parent, own) -> {
        TenantRoleComposer.Composer role =
            t.tenantRoleComposer.forRole(TenantRoleFixture.getRole());
        if (own != null) role.withTenant(own);
        TenantGroupComposer.Composer parentC =
            t.tenantGroupComposer
                .forGroup(TenantGroupFixture.getGroup())
                .withTenant(parent)
                .withRole(role);
        return new Composed(parentC::persist, row("roles", "role_id", () -> role.get().getId()));
      };

  static Stream<Arguments> pairs() {
    return Stream.of(
        Arguments.of(
            "simulation and team",
            (Pair)
                (t, parent, own) -> {
                  TeamComposer.Composer team =
                      t.teamComposer.forTeam(TeamFixture.createTeamWithName(null));
                  if (own != null) team.withTenant(own);
                  ExerciseComposer.Composer parentC =
                      t.exerciseComposer
                          .forExercise(ExerciseFixture.createDefaultExercise())
                          .withTenant(parent)
                          .withTeam(team);
                  return new Composed(
                      parentC::persist, row("teams", "team_id", () -> team.get().getId()));
                }),
        Arguments.of(
            "simulation and inject",
            (Pair)
                (t, parent, own) -> {
                  InjectComposer.Composer inject =
                      t.injectComposer.forInject(InjectFixture.getDefaultInject());
                  if (own != null) inject.withTenant(own);
                  ExerciseComposer.Composer parentC =
                      t.exerciseComposer
                          .forExercise(ExerciseFixture.createDefaultExercise())
                          .withTenant(parent)
                          .withInject(inject);
                  return new Composed(
                      parentC::persist, row("injects", "inject_id", () -> inject.get().getId()));
                }),
        Arguments.of(
            "simulation and the channel of its article",
            (Pair)
                (t, parent, own) -> {
                  ChannelComposer.Composer channel =
                      t.channelComposer.forChannel(ChannelFixture.getDefaultChannel());
                  if (own != null) channel.withTenant(own);
                  ArticleComposer.Composer article =
                      t.articleComposer
                          .forArticle(ArticleFixture.getArticle(channel.get()))
                          .withChannel(channel);
                  ExerciseComposer.Composer parentC =
                      t.exerciseComposer
                          .forExercise(ExerciseFixture.createDefaultExercise())
                          .withTenant(parent)
                          .withArticle(article);
                  return new Composed(
                      parentC::persist, row("channels", "channel_id", () -> channel.get().getId()));
                }),
        Arguments.of(
            "simulation and document",
            (Pair)
                (t, parent, own) -> {
                  DocumentComposer.Composer document =
                      t.documentComposer.forDocument(DocumentFixture.getDocumentJpeg());
                  if (own != null) document.withTenant(own);
                  ExerciseComposer.Composer parentC =
                      t.exerciseComposer
                          .forExercise(ExerciseFixture.createDefaultExercise())
                          .withTenant(parent)
                          .withDocument(document);
                  return new Composed(
                      parentC::persist,
                      row("documents", "document_id", () -> document.get().getId()));
                }),
        Arguments.of(
            "scenario and inject",
            (Pair)
                (t, parent, own) -> {
                  InjectComposer.Composer inject =
                      t.injectComposer.forInject(InjectFixture.getDefaultInject());
                  if (own != null) inject.withTenant(own);
                  ScenarioComposer.Composer parentC =
                      t.scenarioComposer
                          .forScenario(ScenarioFixture.getScenario())
                          .withTenant(parent)
                          .withInject(inject);
                  return new Composed(
                      parentC::persist, row("injects", "inject_id", () -> inject.get().getId()));
                }),
        Arguments.of(
            "scenario and simulation",
            (Pair)
                (t, parent, own) -> {
                  ExerciseComposer.Composer simulation =
                      t.exerciseComposer.forExercise(ExerciseFixture.createDefaultExercise());
                  if (own != null) simulation.withTenant(own);
                  ScenarioComposer.Composer parentC =
                      t.scenarioComposer
                          .forScenario(ScenarioFixture.getScenario())
                          .withTenant(parent)
                          .withSimulation(simulation);
                  return new Composed(
                      parentC::persist,
                      row("exercises", "exercise_id", () -> simulation.get().getId()));
                }),
        Arguments.of(
            "contract and payload",
            (Pair)
                (t, parent, own) -> {
                  PayloadComposer.Composer payload =
                      t.payloadComposer.forPayload(PayloadFixture.createDefaultCommand());
                  if (own != null) payload.withTenant(own);
                  InjectorContractComposer.Composer parentC =
                      t.injectorContractComposer
                          .forInjectorContract(
                              InjectorContractFixture.createDefaultInjectorContract())
                          .withTenant(parent)
                          .withPayload(payload);
                  return new Composed(
                      parentC::persist, row("payloads", "payload_id", () -> payload.get().getId()));
                }),
        Arguments.of(
            "contract and attack pattern",
            (Pair)
                (t, parent, own) -> {
                  AttackPatternComposer.Composer attackPattern =
                      t.attackPatternComposer.forAttackPattern(
                          AttackPatternFixture.createAttackPatternsWithExternalId("T9201.001"));
                  if (own != null) attackPattern.withTenant(own);
                  InjectorContractComposer.Composer parentC =
                      t.injectorContractComposer
                          .forInjectorContract(
                              InjectorContractFixture.createDefaultInjectorContract())
                          .withTenant(parent)
                          .withAttackPattern(attackPattern);
                  return new Composed(
                      parentC::persist,
                      row(
                          "attack_patterns",
                          "attack_pattern_id",
                          () -> attackPattern.get().getId()));
                }),
        Arguments.of(
            "contract and vulnerability",
            (Pair)
                (t, parent, own) -> {
                  VulnerabilityComposer.Composer vulnerability =
                      t.vulnerabilityComposer.forVulnerability(
                          VulnerabilityFixture.createVulnerabilityInput(
                              VulnerabilityFixture.getRandomExternalVulnerabilityId()));
                  if (own != null) vulnerability.withTenant(own);
                  InjectorContractComposer.Composer parentC =
                      t.injectorContractComposer
                          .forInjectorContract(
                              InjectorContractFixture.createDefaultInjectorContract())
                          .withTenant(parent)
                          .withVulnerability(vulnerability);
                  return new Composed(
                      parentC::persist,
                      row(
                          "vulnerabilities",
                          "vulnerability_id",
                          () -> vulnerability.get().getId()));
                }),
        Arguments.of(
            "contract and domain",
            (Pair)
                (t, parent, own) -> {
                  DomainComposer.Composer domain =
                      t.domainComposer.forDomain(DomainFixture.getRandomDomain());
                  if (own != null) domain.withTenant(own);
                  InjectorContractComposer.Composer parentC =
                      t.injectorContractComposer
                          .forInjectorContract(
                              InjectorContractFixture.createDefaultInjectorContract())
                          .withTenant(parent)
                          .withDomain(domain);
                  return new Composed(
                      parentC::persist, row("domains", "domain_id", () -> domain.get().getId()));
                }),
        Arguments.of(
            "contract and tag",
            (Pair)
                (t, parent, own) -> {
                  TagComposer.Composer tag = t.tagComposer.forTag(TagFixture.getTagNoId());
                  if (own != null) tag.withTenant(own);
                  InjectorContractComposer.Composer parentC =
                      t.injectorContractComposer
                          .forInjectorContract(
                              InjectorContractFixture.createDefaultInjectorContract())
                          .withTenant(parent)
                          .withTag(tag);
                  return new Composed(
                      parentC::persist, row("tags", "tag_id", () -> tag.get().getId()));
                }),
        Arguments.of(
            "inject and endpoint",
            (Pair)
                (t, parent, own) -> {
                  EndpointComposer.Composer endpoint =
                      t.endpointComposer.forEndpoint(EndpointFixture.createEndpoint());
                  if (own != null) endpoint.withTenant(own);
                  InjectComposer.Composer parentC =
                      t.injectComposer
                          .forInject(InjectFixture.getDefaultInject())
                          .withTenant(parent)
                          .withEndpoint(endpoint);
                  return new Composed(
                      parentC::persist, row("assets", "asset_id", () -> endpoint.get().getId()));
                }),
        Arguments.of("inject and contract", INJECT_AND_CONTRACT),
        Arguments.of(
            "inject and team",
            (Pair)
                (t, parent, own) -> {
                  TeamComposer.Composer team =
                      t.teamComposer.forTeam(TeamFixture.createTeamWithName(null));
                  if (own != null) team.withTenant(own);
                  InjectComposer.Composer parentC =
                      t.injectComposer
                          .forInject(InjectFixture.getDefaultInject())
                          .withTenant(parent)
                          .withTeam(team);
                  return new Composed(
                      parentC::persist, row("teams", "team_id", () -> team.get().getId()));
                }),
        Arguments.of(
            "endpoint and agent",
            (Pair)
                (t, parent, own) -> {
                  AgentComposer.Composer agent =
                      t.agentComposer.forAgent(AgentFixture.createDefaultAgentService());
                  if (own != null) agent.withTenant(own);
                  EndpointComposer.Composer parentC =
                      t.endpointComposer
                          .forEndpoint(EndpointFixture.createEndpoint())
                          .withTenant(parent)
                          .withAgent(agent);
                  return new Composed(
                      parentC::persist, row("agents", "agent_id", () -> agent.get().getId()));
                }),
        Arguments.of(
            "team and organization",
            (Pair)
                (t, parent, own) -> {
                  OrganizationComposer.Composer organization =
                      t.organizationComposer.forOrganization(
                          OrganizationFixture.createDefaultOrganisation());
                  if (own != null) organization.withTenant(own);
                  TeamComposer.Composer parentC =
                      t.teamComposer
                          .forTeam(TeamFixture.createTeamWithName(null))
                          .withTenant(parent)
                          .withOrganisation(organization);
                  return new Composed(
                      parentC::persist,
                      row("organizations", "organization_id", () -> organization.get().getId()));
                }),
        Arguments.of("endpoint and the executor of its agent", ENDPOINT_AND_EXECUTOR_OF_ITS_AGENT),
        Arguments.of("group and role", GROUP_AND_ROLE));
  }

  /** The pairs the database ties to one tenant, with the refusal it raises across two tenants. */
  static Stream<Arguments> pairsTiedToOneTenant() {
    return Stream.of(
        Arguments.of("inject and contract", INJECT_AND_CONTRACT, INJECT_CONTRACT_REFUSAL),
        Arguments.of(
            "endpoint and the executor of its agent",
            ENDPOINT_AND_EXECUTOR_OF_ITS_AGENT,
            AGENT_EXECUTOR_REFUSAL),
        Arguments.of("group and role", GROUP_AND_ROLE, GROUP_ROLE_REFUSAL));
  }

  /** The pairs whose child can sit in another tenant than its parent once persisted. */
  static Stream<Arguments> pairsOfAnyTenant() {
    return pairs()
        .filter(
            arguments ->
                pairsTiedToOneTenant().noneMatch(tied -> tied.get()[0].equals(arguments.get()[0])));
  }

  @Nested
  @DisplayName("Parent of another tenant")
  class ParentOfAnotherTenant {

    @ParameterizedTest(name = "{0}")
    @MethodSource("io.openaev.utils.fixtures.composers.ComposerTenantInheritanceTest#pairs")
    @DisplayName("given_childWithoutTenantOfItsOwn_should_takeTheTenantOfTheParent")
    void given_childWithoutTenantOfItsOwn_should_takeTheTenantOfTheParent(
        String ignoredName, Pair pair) {
      // Arrange
      Composed composed = pair.compose(ComposerTenantInheritanceTest.this, tenantB, null);

      // Act
      persistInScopeOf(composed, tenantB);

      // Assert
      assertThat(storedTenant(composed.child())).isEqualTo(tenantB.getId());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource(
        "io.openaev.utils.fixtures.composers.ComposerTenantInheritanceTest#pairsOfAnyTenant")
    @DisplayName("given_childOfAnotherTenant_should_stayInItsOwnTenant")
    void given_childOfAnotherTenant_should_stayInItsOwnTenant(String ignoredName, Pair pair) {
      // Arrange
      Composed composed = pair.compose(ComposerTenantInheritanceTest.this, tenantB, tenantA);

      // Act
      persistInScopeOf(composed, tenantA, tenantB);

      // Assert
      assertThat(storedTenant(composed.child())).isEqualTo(tenantA.getId());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource(
        "io.openaev.utils.fixtures.composers.ComposerTenantInheritanceTest#pairsOfAnyTenant")
    @DisplayName("given_childChosenInTheDefaultTenant_should_stayInTheDefaultTenant")
    void given_childChosenInTheDefaultTenant_should_stayInTheDefaultTenant(
        String ignoredName, Pair pair) {
      // Arrange
      Composed composed = pair.compose(ComposerTenantInheritanceTest.this, tenantB, DEFAULT_TENANT);

      // Act
      persistInScopeOf(composed, DEFAULT_TENANT, tenantB);

      // Assert
      assertThat(storedTenant(composed.child())).isEqualTo(Tenant.DEFAULT_TENANT_UUID);
    }
  }

  @Nested
  @DisplayName("Parent of the default tenant")
  class ParentOfTheDefaultTenant {

    @ParameterizedTest(name = "{0}")
    @MethodSource("io.openaev.utils.fixtures.composers.ComposerTenantInheritanceTest#pairs")
    @DisplayName("given_childWithoutTenantOfItsOwn_should_stayInTheDefaultTenant")
    void given_childWithoutTenantOfItsOwn_should_stayInTheDefaultTenant(
        String ignoredName, Pair pair) {
      // Arrange
      Composed composed = pair.compose(ComposerTenantInheritanceTest.this, DEFAULT_TENANT, null);

      // Act
      persistInScopeOf(composed, DEFAULT_TENANT);

      // Assert
      assertThat(storedTenant(composed.child())).isEqualTo(Tenant.DEFAULT_TENANT_UUID);
    }
  }

  @Nested
  @DisplayName("Pair tied to one tenant by the database")
  class PairTiedToOneTenant {

    @ParameterizedTest(name = "{0}")
    @MethodSource(
        "io.openaev.utils.fixtures.composers.ComposerTenantInheritanceTest#pairsTiedToOneTenant")
    @DisplayName("given_childOfAnotherTenant_should_beRefusedByTheDatabase")
    void given_childOfAnotherTenant_should_beRefusedByTheDatabase(
        String ignoredName, Pair pair, String refusal) {
      // Arrange
      Composed composed = pair.compose(ComposerTenantInheritanceTest.this, tenantB, tenantA);

      // Act
      ThrowingCallable persist = () -> persistInScopeOf(composed, tenantA, tenantB);

      // Assert
      assertThatThrownBy(persist).hasStackTraceContaining(refusal);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource(
        "io.openaev.utils.fixtures.composers.ComposerTenantInheritanceTest#pairsTiedToOneTenant")
    @DisplayName("given_childChosenInTheDefaultTenant_should_beRefusedByTheDatabase")
    void given_childChosenInTheDefaultTenant_should_beRefusedByTheDatabase(
        String ignoredName, Pair pair, String refusal) {
      // Arrange
      Composed composed = pair.compose(ComposerTenantInheritanceTest.this, tenantB, DEFAULT_TENANT);

      // Act
      ThrowingCallable persist = () -> persistInScopeOf(composed, DEFAULT_TENANT, tenantB);

      // Assert
      assertThatThrownBy(persist).hasStackTraceContaining(refusal);
    }
  }

  @Nested
  @DisplayName("Contract of another tenant")
  class ContractOfAnotherTenant {

    @Test
    @DisplayName("given_contractOfAnotherTenant_should_linkItsInjectorInThatTenant")
    void given_contractOfAnotherTenant_should_linkItsInjectorInThatTenant() {
      // Arrange
      InjectorContractComposer.Composer contract =
          injectorContractComposer
              .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
              .withTenant(tenantB);

      // Act
      rowTenantScope.write(tenantB.getId(), contract::persist);
      RowTenantScope.flushPendingWrites(entityManager);

      // Assert
      assertThat(
              jdbc.queryForList(
                  "SELECT tenant_id FROM injectors_injector_contracts"
                      + " WHERE injector_contract_id = ?",
                  String.class,
                  contract.get().getId()))
          .containsExactly(tenantB.getId());
    }

    @Test
    @DisplayName("given_contractInheritingTheTenantOfItsInject_should_linkItsInjectorInThatTenant")
    void given_contractInheritingTheTenantOfItsInject_should_linkItsInjectorInThatTenant() {
      // Arrange
      Composed composed =
          INJECT_AND_CONTRACT.compose(ComposerTenantInheritanceTest.this, tenantB, null);

      // Act
      persistInScopeOf(composed, tenantB);

      // Assert
      assertThat(
              jdbc.queryForList(
                  "SELECT tenant_id FROM injectors_injector_contracts"
                      + " WHERE injector_contract_id = ?",
                  String.class,
                  composed.child().id().get()))
          .containsExactly(tenantB.getId());
    }
  }

  @Nested
  @DisplayName("Inject attached to a simulation on the entity")
  class InjectAttachedOnTheEntity {

    @Test
    @DisplayName("given_injectWithItsSimulationSetOnTheEntity_should_takeTheTenantOfTheSimulation")
    void given_injectWithItsSimulationSetOnTheEntity_should_takeTheTenantOfTheSimulation() {
      // Arrange
      ExerciseComposer.Composer simulation =
          exerciseComposer.forExercise(ExerciseFixture.createDefaultExercise()).withTenant(tenantB);
      rowTenantScope.write(tenantB.getId(), simulation::persist);
      Inject inject = InjectFixture.getDefaultInject();
      inject.setExercise(simulation.get());
      InjectComposer.Composer injectC = injectComposer.forInject(inject);

      // Act
      rowTenantScope.write(tenantB.getId(), injectC::persist);
      RowTenantScope.flushPendingWrites(entityManager);

      // Assert
      assertThat(storedTenant(row("injects", "inject_id", () -> inject.getId())))
          .isEqualTo(tenantB.getId());
    }

    @Test
    @DisplayName("given_injectChosenInTheDefaultTenant_should_stayInTheDefaultTenant")
    void given_injectChosenInTheDefaultTenant_should_stayInTheDefaultTenant() {
      // Arrange
      ExerciseComposer.Composer simulation =
          exerciseComposer.forExercise(ExerciseFixture.createDefaultExercise()).withTenant(tenantB);
      rowTenantScope.write(tenantB.getId(), simulation::persist);
      Inject inject = InjectFixture.getDefaultInject();
      inject.setExercise(simulation.get());
      InjectComposer.Composer injectC = injectComposer.forInject(inject).withTenant(DEFAULT_TENANT);

      // Act
      rowTenantScope.write(
          DEFAULT_TENANT.getId(), () -> rowTenantScope.write(tenantB.getId(), injectC::persist));
      RowTenantScope.flushPendingWrites(entityManager);

      // Assert
      assertThat(storedTenant(row("injects", "inject_id", () -> inject.getId())))
          .isEqualTo(Tenant.DEFAULT_TENANT_UUID);
    }
  }

  @Nested
  @DisplayName("Grandchild")
  class Grandchild {

    @Test
    @DisplayName("given_scenarioOfAnotherTenant_should_giveItsTenantToTheTeamOfItsSimulation")
    void given_scenarioOfAnotherTenant_should_giveItsTenantToTheTeamOfItsSimulation() {
      // Arrange
      TeamComposer.Composer team = teamComposer.forTeam(TeamFixture.createTeamWithName(null));
      ExerciseComposer.Composer simulation =
          exerciseComposer.forExercise(ExerciseFixture.createDefaultExercise()).withTeam(team);
      ScenarioComposer.Composer scenario =
          scenarioComposer
              .forScenario(ScenarioFixture.getScenario())
              .withTenant(tenantB)
              .withSimulation(simulation);

      // Act
      rowTenantScope.write(tenantB.getId(), scenario::persist);
      RowTenantScope.flushPendingWrites(entityManager);

      // Assert
      assertThat(storedTenant(row("exercises", "exercise_id", () -> simulation.get().getId())))
          .isEqualTo(tenantB.getId());
      assertThat(storedTenant(row("teams", "team_id", () -> team.get().getId())))
          .isEqualTo(tenantB.getId());
    }
  }

  private void persistInScopeOf(Composed composed, Tenant... tenants) {
    Runnable work = composed.persistParent();
    for (Tenant tenant : tenants) {
      Runnable inner = work;
      work = () -> rowTenantScope.write(tenant.getId(), inner);
    }
    work.run();
    RowTenantScope.flushPendingWrites(entityManager);
  }

  /** The tenant of the row as stored, so a tenant set after the insert shows. */
  private String storedTenant(StoredRow row) {
    return jdbc.queryForObject(
        "SELECT tenant_id FROM " + row.table() + " WHERE " + row.idColumn() + " = ?",
        String.class,
        row.id().get());
  }

  private Tenant createTenant(String label) {
    String tenantId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO tenants (tenant_id, tenant_name, tenant_created_at, tenant_updated_at)"
            + " VALUES (?, ?, now(), now())",
        tenantId,
        label + "-" + tenantId);
    return new Tenant(tenantId);
  }
}
