package io.openaev.rest.team;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;
import static io.openaev.rest.team.TeamApi.TEAM_URI;
import static io.openaev.utils.TagLinkJdbc.column;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Organization;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Team;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.OrganizationRepository;
import io.openaev.database.repository.TeamRepository;
import io.openaev.rest.exercise.service.ExerciseService;
import io.openaev.service.scenario.ScenarioService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.OrganizationFixture;
import io.openaev.utils.fixtures.TeamFixture;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

/**
 * A team create, upsert or update resolves its organization, simulations and scenarios in the
 * tenant of the team written.
 *
 * <p>The caller belongs to the default tenant and to a second tenant B. On the non-prefixed route
 * {@code X-Tenant-Ids} can name both, and the update carries no tenant selector, so its request
 * scope holds both tenants. An id of B named in the body of a team of the default tenant is then
 * treated like an unknown id: the team is linked to nothing. The create and the upsert refuse a
 * scope of two tenants before resolving anything. The links are read through JDBC on the test
 * connection, which the statement inspector does not rewrite.
 */
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("A team write links only the relations of its own tenant")
class TeamRelationsWriteTenantTest extends IntegrationTest {

  private static final String TENANT_HEADER = "X-Tenant-Ids";
  private static final String TEAM_ORGANIZATION =
      "SELECT team_organization FROM teams WHERE team_id = ?";
  private static final String TEAM_EXERCISES =
      "SELECT exercise_id FROM exercises_teams WHERE team_id = ?";
  private static final String TEAM_SCENARIOS =
      "SELECT scenario_id FROM scenarios_teams WHERE team_id = ?";

  @Autowired private MockMvc mvc;
  @Autowired private ObjectMapper objectMapper;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private OrganizationRepository organizationRepository;
  @Autowired private TeamRepository teamRepository;
  @Autowired private ExerciseService exerciseService;
  @Autowired private ScenarioService scenarioService;
  @Autowired private TenantScopedTransaction tenantTx;

  private String tenantB;
  private String organizationInB;
  private String organizationInDefault;
  private String exerciseInB;
  private String scenarioInB;

  @BeforeEach
  void seedBothTenants() throws Exception {
    // The caller belongs to both tenants, so the header can name both of them.
    tenantHelper.attachCurrentUserToTenant(Tenant.DEFAULT_TENANT_UUID);
    tenantB = tenantHelper.createTenantWithCurrentUser("team-relations-b").getId();

    organizationInB = saveOrganization(tenantB);
    organizationInDefault = saveOrganization(Tenant.DEFAULT_TENANT_UUID);

    // The simulation and the scenario are written in the scope of B, the tenant they belong to.
    exerciseInB =
        tenantTx.executeOnCurrentTransaction(
            TxCtx.forTenant(tenantB),
            () -> {
              Exercise exercise = new Exercise();
              exercise.setName("team-relations-exercise");
              exercise.setTenant(new Tenant(tenantB));
              return exerciseService.createExercise(exercise).getId();
            });
    scenarioInB =
        tenantTx.executeOnCurrentTransaction(
            TxCtx.forTenant(tenantB),
            () -> {
              Scenario scenario = new Scenario();
              scenario.setName("team-relations-scenario");
              scenario.setTenant(new Tenant(tenantB));
              return scenarioService.createScenario(scenario).getId();
            });
  }

  @Nested
  @DisplayName("Update on the header route naming two tenants")
  class UpdateOnTheHeaderRoute {

    @Test
    @DisplayName(
        "given a team of the default tenant when the body names an organization of B then the"
            + " team is linked to no organization")
    void given_organizationOfB_should_linkNoOrganization() throws Exception {
      // -- Arrange --
      String team = saveTeam(Tenant.DEFAULT_TENANT_UUID);
      armRequest(team, Tenant.DEFAULT_TENANT_UUID);

      // -- Act --
      mvc.perform(
              put(TEAM_URI + "/" + team)
                  .header(TENANT_HEADER, Tenant.DEFAULT_TENANT_UUID + "," + tenantB)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(body(organizationInB))
                  .with(csrf()))
          .andExpect(status().isOk());

      // -- Assert --
      assertThat(column(entityManager, TEAM_ORGANIZATION, team)).containsExactly((String) null);
    }

    @Test
    @DisplayName(
        "given a team of B when the body names an organization of the default tenant then the"
            + " team is linked to no organization")
    void given_organizationOfDefault_onTeamOfB_should_linkNoOrganization() throws Exception {
      // -- Arrange --
      String team = saveTeam(tenantB);
      armRequest(team, tenantB);

      // -- Act --
      mvc.perform(
              put(TEAM_URI + "/" + team)
                  .header(TENANT_HEADER, Tenant.DEFAULT_TENANT_UUID + "," + tenantB)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(body(organizationInDefault))
                  .with(csrf()))
          .andExpect(status().isOk());

      // -- Assert --
      assertThat(column(entityManager, TEAM_ORGANIZATION, team)).containsExactly((String) null);
    }

    @Test
    @DisplayName(
        "given a team of B when the body names an organization of B then the organization is"
            + " linked")
    void given_organizationOfB_onTeamOfB_should_linkIt() throws Exception {
      // -- Arrange --
      String team = saveTeam(tenantB);
      armRequest(team, tenantB);

      // -- Act --
      mvc.perform(
              put(TEAM_URI + "/" + team)
                  .header(TENANT_HEADER, Tenant.DEFAULT_TENANT_UUID + "," + tenantB)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(body(organizationInB))
                  .with(csrf()))
          .andExpect(status().isOk());

      // -- Assert --
      assertThat(column(entityManager, TEAM_ORGANIZATION, team)).containsExactly(organizationInB);
    }
  }

  @Nested
  @DisplayName("Create and upsert on the header route naming two tenants")
  class CreateAndUpsertOnTheHeaderRoute {

    @Test
    @DisplayName(
        "given a header naming both tenants when a team is created then the create is refused"
            + " before any relation is resolved")
    void given_headerNamingBothTenants_should_refuseTheCreate() throws Exception {
      // -- Act & Assert --
      mvc.perform(
              post(TEAM_URI)
                  .header(TENANT_HEADER, Tenant.DEFAULT_TENANT_UUID + "," + tenantB)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(body(organizationInB))
                  .with(csrf()))
          .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName(
        "given a header naming both tenants when a team is upserted then the upsert is refused"
            + " before any relation is resolved")
    void given_headerNamingBothTenants_should_refuseTheUpsert() throws Exception {
      // -- Act & Assert --
      mvc.perform(
              post(TEAM_URI + "/upsert")
                  .header(TENANT_HEADER, Tenant.DEFAULT_TENANT_UUID + "," + tenantB)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(body(organizationInB))
                  .with(csrf()))
          .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName(
        "given a caller of two tenants and no header when a team is created naming an organization"
            + " of B then the create is refused and no team is written")
    void given_noHeader_should_refuseTheCreateAndWriteNothing() throws Exception {
      // -- Arrange --
      Map<String, Object> input = bodyMap(organizationInB);

      // -- Act --
      mvc.perform(
              post(TEAM_URI)
                  .contentType(json())
                  .content(objectMapper.writeValueAsString(input))
                  .with(csrf()))
          .andExpect(status().isBadRequest());

      // -- Assert --
      assertThat(
              column(
                  entityManager,
                  "SELECT team_id FROM teams WHERE team_name = ?",
                  (String) input.get("team_name")))
          .isEmpty();
    }
  }

  @Nested
  @DisplayName("Prefixed route")
  class PrefixedRoute {

    @Test
    @DisplayName(
        "given a create under the path of the default tenant when the body names an organization,"
            + " a simulation and a scenario of B then the team links none of them")
    void given_relationsOfB_should_linkNoneOnCreate() throws Exception {
      // -- Act --
      String team =
          createdTeamId(
              mvc.perform(
                  post(TENANT_PREFIX + "/teams", Tenant.DEFAULT_TENANT_UUID)
                      .contentType(json())
                      .content(body(organizationInB, List.of(exerciseInB), List.of(scenarioInB)))
                      .with(csrf())));

      // -- Assert --
      assertThat(column(entityManager, TEAM_ORGANIZATION, team)).containsExactly((String) null);
      assertThat(column(entityManager, TEAM_EXERCISES, team)).isEmpty();
      assertThat(column(entityManager, TEAM_SCENARIOS, team)).isEmpty();
    }

    @Test
    @DisplayName(
        "given a create under the path of B when the body names an organization of B then it is"
            + " linked")
    void given_organizationOfB_should_linkItOnCreate() throws Exception {
      // -- Act --
      String team =
          createdTeamId(
              mvc.perform(
                  post(TENANT_PREFIX + "/teams", tenantB)
                      .contentType(json())
                      .content(body(organizationInB))
                      .with(csrf())));

      // -- Assert --
      assertThat(column(entityManager, TEAM_ORGANIZATION, team)).containsExactly(organizationInB);
    }

    @Test
    @DisplayName(
        "given an upsert under the path of the default tenant when the body names an organization"
            + " of B then a new team links no organization")
    void given_organizationOfB_should_linkNoOrganizationOnUpsertCreate() throws Exception {
      // -- Act --
      String team =
          createdTeamId(
              mvc.perform(
                  post(TENANT_PREFIX + "/teams/upsert", Tenant.DEFAULT_TENANT_UUID)
                      .contentType(json())
                      .content(body(organizationInB))
                      .with(csrf())));

      // -- Assert --
      assertThat(column(entityManager, TEAM_ORGANIZATION, team)).containsExactly((String) null);
    }

    @Test
    @DisplayName(
        "given an upsert of an existing team of the default tenant when the body names an"
            + " organization of B then the team links no organization")
    void given_organizationOfB_should_linkNoOrganizationOnUpsertUpdate() throws Exception {
      // -- Arrange --
      String team = saveTeam(Tenant.DEFAULT_TENANT_UUID);
      String name = teamRepository.findById(team).orElseThrow().getName();
      Map<String, Object> input = bodyMap(organizationInB);
      input.put("team_name", name);

      // -- Act --
      mvc.perform(
              post(TENANT_PREFIX + "/teams/upsert", Tenant.DEFAULT_TENANT_UUID)
                  .contentType(json())
                  .content(objectMapper.writeValueAsString(input))
                  .with(csrf()))
          .andExpect(status().isOk());

      // -- Assert --
      assertThat(column(entityManager, TEAM_ORGANIZATION, team)).containsExactly((String) null);
    }

    @Test
    @DisplayName(
        "given an update under the path of the default tenant when the body names an organization"
            + " of B then the team links no organization")
    void given_organizationOfB_should_linkNoOrganizationOnUpdate() throws Exception {
      // -- Arrange --
      String team = saveTeam(Tenant.DEFAULT_TENANT_UUID);

      // -- Act --
      mvc.perform(
              put(TENANT_PREFIX + "/teams/{id}", Tenant.DEFAULT_TENANT_UUID, team)
                  .contentType(json())
                  .content(body(organizationInB))
                  .with(csrf()))
          .andExpect(status().isOk());

      // -- Assert --
      assertThat(column(entityManager, TEAM_ORGANIZATION, team)).containsExactly((String) null);
    }
  }

  // -- Helpers --

  private static MediaType json() {
    return MediaType.APPLICATION_JSON;
  }

  private String createdTeamId(ResultActions result) throws Exception {
    String response =
        result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    entityManager.flush();
    return JsonPath.read(response, "$.team_id");
  }

  private String body(String organizationId) throws Exception {
    return objectMapper.writeValueAsString(bodyMap(organizationId));
  }

  private String body(String organizationId, List<String> exercises, List<String> scenarios)
      throws Exception {
    Map<String, Object> input = bodyMap(organizationId);
    input.put("team_exercises", exercises);
    input.put("team_scenarios", scenarios);
    return objectMapper.writeValueAsString(input);
  }

  private Map<String, Object> bodyMap(String organizationId) {
    Map<String, Object> input = new HashMap<>();
    input.put("team_name", "team-relations-" + UUID.randomUUID());
    input.put("team_organization", organizationId);
    input.put("team_tags", List.of());
    return input;
  }

  private String saveOrganization(String tenantId) {
    Organization organization = OrganizationFixture.createDefaultOrganisation();
    organization.setTenant(new Tenant(tenantId));
    return organizationRepository.save(organization).getId();
  }

  private String saveTeam(String tenantId) {
    Team team = TeamFixture.createTeamWithName("team-relations-" + UUID.randomUUID());
    team.setTenant(new Tenant(tenantId));
    String id = teamRepository.save(team).getId();
    entityManager.flush();
    entityManager.clear();
    return id;
  }

  /** Each organization and the team carry the tenant the scenario relies on. */
  private void armRequest(String team, String teamTenant) {
    assertThat(
            column(
                entityManager,
                "SELECT tenant_id FROM organizations WHERE organization_id = ?",
                organizationInB))
        .containsExactly(tenantB);
    assertThat(
            column(
                entityManager,
                "SELECT tenant_id FROM organizations WHERE organization_id = ?",
                organizationInDefault))
        .containsExactly(Tenant.DEFAULT_TENANT_UUID);
    assertThat(column(entityManager, "SELECT tenant_id FROM teams WHERE team_id = ?", team))
        .containsExactly(teamTenant);
  }
}
