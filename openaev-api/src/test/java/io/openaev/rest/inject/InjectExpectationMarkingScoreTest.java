package io.openaev.rest.inject;

import static io.openaev.rest.atomic_testing.AtomicTestingApi.ATOMIC_TESTING_URI;
import static io.openaev.rest.exercise.ExerciseApi.EXERCISE_URI;
import static io.openaev.rest.inject.InjectApi.INJECT_URI;
import static io.openaev.utils.fixtures.MarkingDefinitionFixture.createMarkingDefinition;
import static io.openaev.utils.fixtures.MarkingDefinitionFixture.uniqueDefinition;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.config.cache.MarkingClearanceCacheManager;
import io.openaev.database.model.*;
import io.openaev.database.repository.GroupRepository;
import io.openaev.utils.TargetType;
import io.openaev.utils.fixtures.*;
import io.openaev.utils.fixtures.composers.*;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utils.pagination.SearchPaginationInput;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** A viewer sees an asset group score computed from the assets their markings let them see. */
@Transactional
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestPropertySource(properties = "openaev.marking.active-tables=assets")
@WithMockUser(isAdmin = true)
@DisplayName("inject expectation group score marking isolation through real endpoints")
class InjectExpectationMarkingScoreTest extends IntegrationTest {

  private static final String SEARCH_TERM = "marking-score-group";

  @Autowired private MockMvc mvc;
  @Autowired private ObjectMapper mapper;
  @Autowired private DataSource dataSource;
  @Autowired private GroupRepository groupRepository;
  @Autowired private TenantGroupComposer tenantGroupComposer;
  @Autowired private MarkingDefinitionComposer markingDefinitionComposer;
  @Autowired private MarkingClearanceCacheManager clearanceCache;
  @Autowired private InjectComposer injectComposer;
  @Autowired private InjectorContractComposer injectContractComposer;
  @Autowired private PayloadComposer payloadComposer;
  @Autowired private DomainComposer domainComposer;
  @Autowired private AssetGroupComposer assetGroupComposer;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private InjectExpectationComposer injectExpectationComposer;
  @Autowired private ExerciseComposer exerciseComposer;
  @PersistenceContext private EntityManager entityManager;

  private JdbcTemplate jdbc;
  private String tenantId;
  private String userId;
  private Group group;

  private MarkingDefinition tlpGreen;
  private MarkingDefinition tlpRed;

  private String injectId;
  private String assetGroupId;
  private String greenEndpointId;
  private String exerciseId;

  @BeforeEach
  void seed() {
    jdbc = new JdbcTemplate(dataSource);
    tenantGroupComposer.reset();
    markingDefinitionComposer.reset();
    injectComposer.reset();
    injectContractComposer.reset();
    payloadComposer.reset();
    assetGroupComposer.reset();
    endpointComposer.reset();
    injectExpectationComposer.reset();
    exerciseComposer.reset();

    tenantId = Tenant.DEFAULT_TENANT_UUID;
    User user = testUserHolder.get();
    userId = user.getId();
    tenantRepository.addUserToTenant(userId, tenantId);
    tenantMembershipCacheManager.evict(userId, tenantId);

    // Orders above the seeded 10..50 band so a fixture never ties with a default.
    tlpGreen = marking(MarkingDefinition.TYPE_TLP, 60);
    tlpRed = marking(MarkingDefinition.TYPE_TLP, 70);

    group =
        tenantGroupComposer
            .forGroup(TenantGroupFixture.getGroup("marking-score-" + uniqueDefinition()))
            .persist()
            .get();
    group.setUsers(new ArrayList<>(List.of(user)));
    groupRepository.save(group);

    EndpointComposer.Composer greenEndpointWrapper = endpoint("green").persist();
    EndpointComposer.Composer redEndpointWrapper = endpoint("red").persist();
    // Flush before the raw-JDBC marking below: the rows must exist in the database, not just in
    // the persistence context, for an UPDATE to find them.
    entityManager.flush();
    mark(greenEndpointWrapper.get(), tlpGreen);
    mark(redEndpointWrapper.get(), tlpRed);

    AssetGroupComposer.Composer assetGroupWrapper =
        assetGroupComposer.forAssetGroup(AssetGroupFixture.createDefaultAssetGroup(SEARCH_TERM));

    List<InjectExpectationComposer.Composer> expectations = new ArrayList<>();
    expectations.addAll(
        detectionAllAssetsExpectations(
            assetGroupWrapper, greenEndpointWrapper, redEndpointWrapper));
    expectations.addAll(
        preventionAtLeastOneExpectations(
            assetGroupWrapper, greenEndpointWrapper, redEndpointWrapper));

    InjectComposer.Composer injectWrapper =
        injectComposer
            .forInject(InjectFixture.getInjectWithoutContract())
            .withInjectorContract(
                injectContractComposer
                    .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
                    .withDomain(domainComposer.forDomain(DomainFixture.getRandomDomain()))
                    .withPayload(payloadComposer.forPayload(PayloadFixture.createDefaultCommand())))
            .withExercise(exerciseComposer.forExercise(ExerciseFixture.createDefaultExercise()))
            .withAssetGroup(assetGroupWrapper);
    expectations.forEach(injectWrapper::withExpectation);
    Inject inject = injectWrapper.persist().get();
    injectId = inject.getId();
    assetGroupId = assetGroupWrapper.get().getId();
    greenEndpointId = greenEndpointWrapper.get().getId();
    exerciseId = inject.getExercise().getId();

    entityManager.flush();
    entityManager.clear();
  }

  /**
   * DETECTION in "all assets" mode (expectationGroup = false): GREEN succeeds, RED fails. A
   * cleared-to-GREEN-only viewer, seeing only the success, must read SUCCESS; a viewer who also
   * holds RED, seeing the failure too, must read FAILED (not all assets succeeded).
   */
  private List<InjectExpectationComposer.Composer> detectionAllAssetsExpectations(
      AssetGroupComposer.Composer assetGroupWrapper,
      EndpointComposer.Composer greenEndpointWrapper,
      EndpointComposer.Composer redEndpointWrapper) {
    BaseInjectExpectation group =
        InjectExpectationFixture.createExpectationWithTypeAndStatus(
            BaseInjectExpectation.EXPECTATION_TYPE.DETECTION,
            BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS);
    group.setExpectationGroup(false);
    return List.of(
        injectExpectationComposer.forExpectation(group).withAssetGroup(assetGroupWrapper),
        injectExpectationComposer
            .forExpectation(
                InjectExpectationFixture.createExpectationWithTypeAndStatus(
                    BaseInjectExpectation.EXPECTATION_TYPE.DETECTION,
                    BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS))
            .withAssetGroup(assetGroupWrapper)
            .withEndpoint(greenEndpointWrapper),
        injectExpectationComposer
            .forExpectation(
                InjectExpectationFixture.createExpectationWithTypeAndStatus(
                    BaseInjectExpectation.EXPECTATION_TYPE.DETECTION,
                    BaseInjectExpectation.EXPECTATION_STATUS.FAILED))
            .withAssetGroup(assetGroupWrapper)
            .withEndpoint(redEndpointWrapper));
  }

  /**
   * PREVENTION in "at least one asset" mode (expectationGroup = true): GREEN fails, RED succeeds. A
   * cleared-to-GREEN-only viewer, seeing only the failure, must read FAILED; a viewer who also
   * holds RED, seeing the success too, must read SUCCESS (at least one asset succeeded).
   */
  private List<InjectExpectationComposer.Composer> preventionAtLeastOneExpectations(
      AssetGroupComposer.Composer assetGroupWrapper,
      EndpointComposer.Composer greenEndpointWrapper,
      EndpointComposer.Composer redEndpointWrapper) {
    BaseInjectExpectation group =
        InjectExpectationFixture.createExpectationWithTypeAndStatus(
            BaseInjectExpectation.EXPECTATION_TYPE.PREVENTION,
            BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS);
    group.setExpectationGroup(true);
    return List.of(
        injectExpectationComposer.forExpectation(group).withAssetGroup(assetGroupWrapper),
        injectExpectationComposer
            .forExpectation(
                InjectExpectationFixture.createExpectationWithTypeAndStatus(
                    BaseInjectExpectation.EXPECTATION_TYPE.PREVENTION,
                    BaseInjectExpectation.EXPECTATION_STATUS.FAILED))
            .withAssetGroup(assetGroupWrapper)
            .withEndpoint(greenEndpointWrapper),
        injectExpectationComposer
            .forExpectation(
                InjectExpectationFixture.createExpectationWithTypeAndStatus(
                    BaseInjectExpectation.EXPECTATION_TYPE.PREVENTION,
                    BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS))
            .withAssetGroup(assetGroupWrapper)
            .withEndpoint(redEndpointWrapper));
  }

  @Nested
  @DisplayName("with a TLP:GREEN clearance (lower-clearance viewer)")
  class GreenCleared {

    @BeforeEach
    void grantGreen() {
      grant(tlpGreen);
    }

    @Test
    @DisplayName("detail path: sees the GREEN member only - DETECTION succeeds, PREVENTION fails")
    void given_detailPath_should_scoreFromVisibleChildOnly() throws Exception {
      // -- ACT --
      String response = searchAssetGroupTargets();

      // -- ASSERT --
      assertThat(detailStatus(response, "target_detection_status")).isEqualTo("SUCCESS");
      assertThat(detailStatus(response, "target_prevention_status")).isEqualTo("FAILED");
    }

    @Test
    @DisplayName("raw/list path: sees the GREEN member only - DETECTION succeeds, PREVENTION fails")
    void given_rawListPath_should_scoreFromVisibleChildOnly() throws Exception {
      // -- ACT --
      String response = exerciseInjectsResults();

      // -- ASSERT --
      assertThat(avgResultForType(response, "DETECTION")).isEqualTo("SUCCESS");
      assertThat(avgResultForType(response, "PREVENTION")).isEqualTo("FAILED");
    }

    @Test
    @DisplayName("target results: the group row shows the visible score only")
    void given_targetResults_should_showVisibleStatusOnly() throws Exception {
      // -- ACT --
      String response = targetResults("");

      // -- ASSERT --
      assertThat(targetStatus(response, "DETECTION")).isEqualTo("SUCCESS");
      assertThat(targetStatus(response, "PREVENTION")).isEqualTo("FAILED");
    }

    @Test
    @DisplayName("merged target results: the group row shows the visible score only")
    void given_mergedTargetResults_should_showVisibleStatusOnly() throws Exception {
      // -- ACT --
      String response = targetResults("/merged");

      // -- ASSERT --
      assertThat(targetStatus(response, "DETECTION")).isEqualTo("SUCCESS");
      assertThat(targetStatus(response, "PREVENTION")).isEqualTo("FAILED");
    }
  }

  @Nested
  @DisplayName("with a full TLP:GREEN + TLP:RED clearance (sees every member)")
  class FullyCleared {

    @BeforeEach
    void grantEverything() {
      grant(tlpGreen, tlpRed);
    }

    @Test
    @DisplayName("detail path: sees both members - DETECTION fails, PREVENTION succeeds")
    void given_detailPath_should_scoreFromEveryChild() throws Exception {
      // -- ACT --
      String response = searchAssetGroupTargets();

      // -- ASSERT --
      assertThat(detailStatus(response, "target_detection_status")).isEqualTo("FAILED");
      assertThat(detailStatus(response, "target_prevention_status")).isEqualTo("SUCCESS");
    }

    @Test
    @DisplayName("raw/list path: sees both members - DETECTION fails, PREVENTION succeeds")
    void given_rawListPath_should_scoreFromEveryChild() throws Exception {
      // -- ACT --
      String response = exerciseInjectsResults();

      // -- ASSERT --
      assertThat(avgResultForType(response, "DETECTION")).isEqualTo("FAILED");
      assertThat(avgResultForType(response, "PREVENTION")).isEqualTo("SUCCESS");
    }

    @Test
    @DisplayName("target results: the group row shows the score of every member")
    void given_targetResults_should_showEveryMemberStatus() throws Exception {
      // -- ACT --
      String response = targetResults("");

      // -- ASSERT --
      assertThat(targetStatus(response, "DETECTION")).isEqualTo("FAILED");
      assertThat(targetStatus(response, "PREVENTION")).isEqualTo("SUCCESS");
    }

    @Test
    @DisplayName("merged target results: the group row shows the score of every member")
    void given_mergedTargetResults_should_showEveryMemberStatus() throws Exception {
      // -- ACT --
      String response = targetResults("/merged");

      // -- ASSERT --
      assertThat(targetStatus(response, "DETECTION")).isEqualTo("FAILED");
      assertThat(targetStatus(response, "PREVENTION")).isEqualTo("SUCCESS");
    }
  }

  @Nested
  @DisplayName("with a TLP:GREEN clearance when only the hidden member has expectations")
  class GreenClearedHiddenMemberOnly {

    @BeforeEach
    void grantGreenAndDropVisibleMemberRows() {
      grant(tlpGreen);
      jdbc.update(
          "DELETE FROM injects_expectations WHERE inject_id = ? AND asset_id = ?",
          injectId,
          greenEndpointId);
      entityManager.clear();
    }

    @Test
    @DisplayName("inject overview: stays pending, the hidden member's verdict is not leaked")
    void given_injectOverview_should_stayPending() throws Exception {
      // -- ACT --
      String response = injectOverview();

      // -- ASSERT --
      assertThat(overviewStatus(response, "DETECTION")).isEqualTo("PENDING");
      assertThat(overviewStatus(response, "PREVENTION")).isEqualTo("PENDING");
    }

    @Test
    @DisplayName("target results: stay pending, the hidden member's verdict is not leaked")
    void given_targetResults_should_stayPending() throws Exception {
      // -- ACT --
      String response = targetResults("");

      // -- ASSERT --
      assertThat(targetStatus(response, "DETECTION")).isEqualTo("PENDING");
      assertThat(targetStatus(response, "PREVENTION")).isEqualTo("PENDING");
    }
  }

  // -- HELPERS --

  private String searchAssetGroupTargets() throws Exception {
    SearchPaginationInput search =
        PaginationFixture.simpleSearchWithAndOperator(
            "target_name", SEARCH_TERM, Filters.FilterOperator.contains);
    return mvc.perform(
            post(INJECT_URI
                    + "/"
                    + injectId
                    + "/targets/"
                    + TargetType.ASSETS_GROUPS.name()
                    + "/search")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(search))
                .with(csrf()))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  private String exerciseInjectsResults() throws Exception {
    return mvc.perform(get(EXERCISE_URI + "/" + exerciseId + "/injects/results"))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  private String injectOverview() throws Exception {
    return mvc.perform(get(ATOMIC_TESTING_URI + "/" + injectId))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  private String overviewStatus(String response, String type) {
    List<String> results =
        JsonPath.read(
            response, "$.inject_expectation_results[?(@.type=='" + type + "')].avgResult");
    return results.get(0);
  }

  private String targetResults(String suffix) throws Exception {
    return mvc.perform(
            get(
                ATOMIC_TESTING_URI
                    + "/"
                    + injectId
                    + "/target_results/"
                    + assetGroupId
                    + "/types/"
                    + TargetType.ASSETS_GROUPS.name()
                    + suffix))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  private String targetStatus(String response, String type) {
    List<String> statuses =
        JsonPath.read(
            response, "$[?(@.inject_expectation_type=='" + type + "')].inject_expectation_status");
    return statuses.get(0);
  }

  private String detailStatus(String response, String node) {
    return JsonPath.read(response, "$.content[0]." + node);
  }

  private String avgResultForType(String response, String type) {
    List<String> results =
        JsonPath.read(
            response, "$[0].inject_expectation_results[?(@.type=='" + type + "')].avgResult");
    return results.isEmpty() ? null : results.get(0);
  }

  /** Grants markings to the group the user belongs to, and drops the cached clearance. */
  private void grant(MarkingDefinition... markings) {
    for (MarkingDefinition marking : markings) {
      jdbc.update(
          "INSERT INTO groups_markings (group_id, marking_id) VALUES (?, ?)"
              + " ON CONFLICT DO NOTHING",
          group.getId(),
          marking.getId());
    }
    clearanceCache.evictForUser(userId);
  }

  /** Out-of-band write: an ORM update would itself be blocked for a caller without this marking. */
  private void mark(Endpoint endpoint, MarkingDefinition... markings) {
    jdbc.update(
        "UPDATE assets SET marking_ids = ? WHERE asset_id = ?",
        (Object)
            java.util.Arrays.stream(markings).map(MarkingDefinition::getId).toArray(String[]::new),
        endpoint.getId());
  }

  private MarkingDefinition marking(String type, int order) {
    return markingDefinitionComposer
        .forMarkingDefinition(createMarkingDefinition(type, uniqueDefinition(), order, "#c62828"))
        .withTenantId(tenantId)
        .persist()
        .get();
  }

  private EndpointComposer.Composer endpoint(String name) {
    return endpointComposer.forEndpoint(
        EndpointFixture.createEndpoint("marking-score-" + name + "-" + uniqueDefinition()));
  }
}
