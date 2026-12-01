package io.openaev.utils.fixtures.composers;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Organization;
import io.openaev.database.model.Tenant;
import io.openaev.utils.fixtures.AgentFixture;
import io.openaev.utils.fixtures.ArticleFixture;
import io.openaev.utils.fixtures.ChannelFixture;
import io.openaev.utils.fixtures.DocumentFixture;
import io.openaev.utils.fixtures.DomainFixture;
import io.openaev.utils.fixtures.EndpointFixture;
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
  private record Composed(Runnable persistParent, Supplier<String> childTenantId) {}

  /**
   * Composes the parent in {@code parentTenant}. The child is left unattributed when {@code
   * childTenant} is null, and attributed with {@code withTenant} otherwise.
   */
  @FunctionalInterface
  private interface Pair {
    Composed compose(ComposerTenantInheritanceTest test, Tenant parentTenant, Tenant childTenant);
  }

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
                  return new Composed(parentC::persist, () -> team.get().getTenant().getId());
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
                  return new Composed(parentC::persist, () -> inject.get().getTenant().getId());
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
                  return new Composed(parentC::persist, () -> channel.get().getTenant().getId());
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
                  return new Composed(parentC::persist, () -> document.get().getTenant().getId());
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
                  return new Composed(parentC::persist, () -> inject.get().getTenant().getId());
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
                  return new Composed(parentC::persist, () -> simulation.get().getTenant().getId());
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
                  return new Composed(parentC::persist, () -> payload.get().getTenant().getId());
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
                      parentC::persist, () -> attackPattern.get().getTenant().getId());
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
                      parentC::persist, () -> vulnerability.get().getTenant().getId());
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
                  return new Composed(parentC::persist, () -> domain.get().getTenant().getId());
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
                  return new Composed(parentC::persist, () -> tag.get().getTenant().getId());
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
                  return new Composed(parentC::persist, () -> endpoint.get().getTenant().getId());
                }),
        Arguments.of(
            "inject and contract",
            (Pair)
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
                  return new Composed(parentC::persist, () -> contract.get().getTenant().getId());
                }),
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
                  return new Composed(parentC::persist, () -> team.get().getTenant().getId());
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
                  return new Composed(parentC::persist, () -> agent.get().getTenant().getId());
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
                      parentC::persist, () -> t.storedOrganizationTenant(organization.get()));
                }),
        Arguments.of(
            "group and role",
            (Pair)
                (t, parent, own) -> {
                  TenantRoleComposer.Composer role =
                      t.tenantRoleComposer.forRole(TenantRoleFixture.getRole());
                  if (own != null) role.withTenant(own);
                  TenantGroupComposer.Composer parentC =
                      t.tenantGroupComposer
                          .forGroup(TenantGroupFixture.getGroup())
                          .withTenant(parent)
                          .withRole(role);
                  return new Composed(parentC::persist, () -> role.get().getTenant().getId());
                }));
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
      assertThat(composed.childTenantId().get()).isEqualTo(tenantB.getId());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("io.openaev.utils.fixtures.composers.ComposerTenantInheritanceTest#pairs")
    @DisplayName("given_childOfAnotherTenant_should_stayInItsOwnTenant")
    void given_childOfAnotherTenant_should_stayInItsOwnTenant(String ignoredName, Pair pair) {
      // Arrange
      Composed composed = pair.compose(ComposerTenantInheritanceTest.this, tenantB, tenantA);

      // Act
      persistInScopeOf(composed, tenantA, tenantB);

      // Assert
      assertThat(composed.childTenantId().get()).isEqualTo(tenantA.getId());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("io.openaev.utils.fixtures.composers.ComposerTenantInheritanceTest#pairs")
    @DisplayName("given_childChosenInTheDefaultTenant_should_stayInTheDefaultTenant")
    void given_childChosenInTheDefaultTenant_should_stayInTheDefaultTenant(
        String ignoredName, Pair pair) {
      // Arrange
      Composed composed = pair.compose(ComposerTenantInheritanceTest.this, tenantB, DEFAULT_TENANT);

      // Act
      persistInScopeOf(composed, DEFAULT_TENANT, tenantB);

      // Assert
      assertThat(composed.childTenantId().get()).isEqualTo(Tenant.DEFAULT_TENANT_UUID);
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
      assertThat(composed.childTenantId().get()).isEqualTo(Tenant.DEFAULT_TENANT_UUID);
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

      // Assert
      assertThat(simulation.get().getTenant().getId()).isEqualTo(tenantB.getId());
      assertThat(team.get().getTenant().getId()).isEqualTo(tenantB.getId());
    }
  }

  private void persistInScopeOf(Composed composed, Tenant... tenants) {
    Runnable work = composed.persistParent();
    for (Tenant tenant : tenants) {
      Runnable inner = work;
      work = () -> rowTenantScope.write(tenant.getId(), inner);
    }
    work.run();
  }

  /** The tenant of the organization row as stored, so a tenant set after the insert shows. */
  private String storedOrganizationTenant(Organization organization) {
    entityManager.flush();
    return jdbc.queryForObject(
        "SELECT tenant_id FROM organizations WHERE organization_id = ?",
        String.class,
        organization.getId());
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
