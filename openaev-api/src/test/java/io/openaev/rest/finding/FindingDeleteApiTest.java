package io.openaev.rest.finding;

import static io.openaev.utils.JsonTestUtils.asJsonString;
import static io.openaev.utils.fixtures.FindingFixture.createDefaultTextFindingWithRandomValue;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.database.model.*;
import io.openaev.multitenancy.DependenciesManagerException;
import io.openaev.rest.finding.form.FindingDeleteInput;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.*;
import io.openaev.utils.fixtures.composers.*;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.DefaultTenantScopeTestListener;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@Transactional
@WithMockUser
@DisplayName("Findings delete tests")
class FindingDeleteApiTest extends IntegrationTest {

  @Autowired private MockMvc mvc;
  @Autowired private EntityManager entityManager;
  @Autowired private TenantIsolationTestHelper tenantIsolationHelper;
  @Autowired private FindingComposer findingComposer;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private ExerciseComposer simulationComposer;

  @BeforeEach
  void setUp() {
    scenarioComposer.reset();
    simulationComposer.reset();
    injectComposer.reset();
    findingComposer.reset();
    endpointComposer.reset();
  }

  private record Containers(
      String findingId,
      String otherFindingId,
      String scenarioId,
      String simulationId,
      String injectId,
      String endpointId) {}

  /** Two findings on one endpoint, both detected by one inject of a simulation of a scenario. */
  private Containers createFindingsInTenant(Tenant tenant) {
    EndpointComposer.Composer endpointWrapper =
        endpointComposer.forEndpoint(EndpointFixture.createEndpoint()).withTenant(tenant);
    FindingComposer.Composer findingWrapper =
        findingComposer
            .forFinding(createDefaultTextFindingWithRandomValue())
            .withEndpoint(endpointWrapper);
    FindingComposer.Composer otherFindingWrapper =
        findingComposer
            .forFinding(createDefaultTextFindingWithRandomValue())
            .withEndpoint(endpointWrapper);
    InjectComposer.Composer injectWrapper =
        injectComposer
            .forInject(InjectFixture.getDefaultInject())
            .withTenant(tenant)
            .withEndpoint(endpointWrapper)
            .withFinding(findingWrapper)
            .withFinding(otherFindingWrapper);
    Scenario scenario =
        scenarioComposer
            .forScenario(ScenarioFixture.getScenario())
            .withTenant(tenant)
            .withSimulation(
                simulationComposer
                    .forExercise(ExerciseFixture.createFinishedAttackExercise())
                    .withTenant(tenant)
                    .withInject(injectWrapper))
            .persist()
            .get();
    Exercise simulation = scenario.getExercises().iterator().next();
    Inject inject = simulation.getInjects().getFirst();
    Containers containers =
        new Containers(
            findingWrapper.get().getId(),
            otherFindingWrapper.get().getId(),
            scenario.getId(),
            simulation.getId(),
            inject.getId(),
            inject.getAssets().getFirst().getId());
    entityManager.flush();
    entityManager.clear();
    return containers;
  }

  private Tenant tenantWith(Capability... capabilities) throws DependenciesManagerException {
    return tenantIsolationHelper.createTenantWithCapabilities(
        "Tenant " + java.util.UUID.randomUUID(), Set.of(capabilities));
  }

  private String searchUri(Tenant tenant, String container, Containers ids) {
    String base = "/api/tenants/" + tenant.getId() + "/findings";
    return switch (container) {
      case "global" -> base + "/search";
      case "injects" -> base + "/injects/" + ids.injectId() + "/search";
      case "exercises" -> base + "/exercises/" + ids.simulationId() + "/search";
      case "scenarios" -> base + "/scenarios/" + ids.scenarioId() + "/search";
      default -> base + "/endpoints/" + ids.endpointId() + "/search";
    };
  }

  private Tenant fullTenant() throws DependenciesManagerException {
    return tenantWith(
        Capability.ACCESS_FINDINGS,
        Capability.MANAGE_FINDINGS,
        Capability.DELETE_FINDINGS,
        Capability.ACCESS_ASSESSMENT,
        Capability.ACCESS_ASSETS);
  }

  @Nested
  @DisplayName("Delete one finding")
  class DeleteOne {

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"global", "injects", "exercises", "scenarios", "endpoints"})
    @DisplayName("A deleted finding no longer appears in any findings search")
    void given_deletedFinding_should_notAppearInSearch(String container) throws Exception {
      // Arrange
      Tenant tenant = fullTenant();
      Containers ids = createFindingsInTenant(tenant);

      // Act
      mvc.perform(
              delete("/api/tenants/" + tenant.getId() + "/findings/" + ids.findingId())
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful());
      entityManager.flush();
      entityManager.clear();

      // Assert
      mvc.perform(
              post(searchUri(tenant, container, ids))
                  .content(asJsonString(PaginationFixture.getDefault().size(100).build()))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful())
          .andExpect(jsonPath("$.totalElements").value(1))
          .andExpect(jsonPath("$.content[0].finding_id").value(ids.otherFindingId()));
    }

    @Test
    @DisplayName("Deleting a finding deletes its occurrences and keeps its containers")
    void given_deletedFinding_should_removeOccurrencesAndKeepContainers() throws Exception {
      // Arrange
      Tenant tenant = fullTenant();
      Containers ids = createFindingsInTenant(tenant);

      // Act
      mvc.perform(
              delete("/api/tenants/" + tenant.getId() + "/findings/" + ids.findingId())
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful());
      entityManager.flush();
      entityManager.clear();

      // Assert
      assertThat(entityManager.find(Finding.class, ids.findingId())).isNull();
      assertThat(
              entityManager
                  .createQuery(
                      "SELECT COUNT(o) FROM FindingOccurrence o WHERE o.finding.id = :id",
                      Long.class)
                  .setParameter("id", ids.findingId())
                  .getSingleResult())
          .isZero();
      assertThat(entityManager.find(Finding.class, ids.otherFindingId())).isNotNull();
      assertThat(entityManager.find(Inject.class, ids.injectId())).isNotNull();
      assertThat(entityManager.find(Exercise.class, ids.simulationId())).isNotNull();
      assertThat(entityManager.find(Scenario.class, ids.scenarioId())).isNotNull();
      assertThat(entityManager.find(Asset.class, ids.endpointId())).isNotNull();
    }

    @Test
    @DisplayName("A user without the delete right on findings gets 403")
    void given_noDeleteRight_should_beForbidden() throws Exception {
      // Arrange
      Tenant tenant = tenantWith(Capability.ACCESS_FINDINGS);
      Containers ids = createFindingsInTenant(tenant);

      // Act & Assert
      mvc.perform(
              delete("/api/tenants/" + tenant.getId() + "/findings/" + ids.findingId())
                  .with(csrf()))
          .andExpect(status().isForbidden());
      entityManager.flush();
      entityManager.clear();
      assertThat(entityManager.find(Finding.class, ids.findingId())).isNotNull();
    }

    @Test
    @DisplayName("A finding of another tenant is not deleted")
    void given_findingOfOtherTenant_should_notBeDeleted() throws Exception {
      // Arrange
      Tenant tenantX = fullTenant();
      Tenant tenantY = fullTenant();
      Containers ids = createFindingsInTenant(tenantX);

      // Act & Assert
      mvc.perform(
              delete("/api/tenants/" + tenantY.getId() + "/findings/" + ids.findingId())
                  .with(csrf()))
          .andExpect(status().is4xxClientError());
      // The request left the test transaction scoped to tenant Y: read the row back in tenant X.
      entityManager.flush();
      entityManager.clear();
      DefaultTenantScopeTestListener.setAmbientScope(entityManager, tenantX.getId());
      assertThat(entityManager.find(Finding.class, ids.findingId())).isNotNull();
    }
  }

  @Nested
  @DisplayName("Delete several findings")
  class DeleteMany {

    @Test
    @DisplayName("A bulk delete removes the listed findings and returns their ids")
    void given_listOfIds_should_deleteThemAndReturnThem() throws Exception {
      // Arrange
      Tenant tenant = fullTenant();
      Containers ids = createFindingsInTenant(tenant);
      FindingDeleteInput input = new FindingDeleteInput();
      input.setFindingIds(List.of(ids.findingId(), ids.otherFindingId(), "unknown-finding-id"));

      // Act
      mvc.perform(
              post("/api/tenants/" + tenant.getId() + "/findings/delete")
                  .content(asJsonString(input))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful())
          .andExpect(jsonPath("$.length()").value(2));
      entityManager.flush();
      entityManager.clear();

      // Assert
      assertThat(entityManager.find(Finding.class, ids.findingId())).isNull();
      assertThat(entityManager.find(Finding.class, ids.otherFindingId())).isNull();
      assertThat(entityManager.find(Inject.class, ids.injectId())).isNotNull();
      assertThat(entityManager.find(Asset.class, ids.endpointId())).isNotNull();
    }

    @Test
    @DisplayName("A bulk delete without the delete right on findings gets 403")
    void given_noDeleteRight_should_beForbidden() throws Exception {
      // Arrange
      Tenant tenant = tenantWith(Capability.ACCESS_FINDINGS);
      Containers ids = createFindingsInTenant(tenant);
      FindingDeleteInput input = new FindingDeleteInput();
      input.setFindingIds(List.of(ids.findingId()));

      // Act & Assert
      mvc.perform(
              post("/api/tenants/" + tenant.getId() + "/findings/delete")
                  .content(asJsonString(input))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isForbidden());
      entityManager.flush();
      entityManager.clear();
      assertThat(entityManager.find(Finding.class, ids.findingId())).isNotNull();
    }
  }
}
