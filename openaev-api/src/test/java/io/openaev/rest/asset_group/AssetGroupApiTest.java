package io.openaev.rest.asset_group;

import static io.openaev.rest.asset_group.AssetGroupApi.ASSET_GROUP_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static io.openaev.utils.fixtures.AssetGroupFixture.*;
import static io.openaev.utils.fixtures.InjectFixture.getDefaultInject;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.database.model.*;
import io.openaev.database.model.Tag;
import io.openaev.database.repository.AssetGroupRepository;
import io.openaev.database.repository.EndpointRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.TagRepository;
import io.openaev.rest.asset_group.form.AssetGroupBulkProcessingInput;
import io.openaev.rest.asset_group.form.AssetGroupInput;
import io.openaev.rest.exercise.service.ExerciseService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.PaginationFixture;
import io.openaev.utils.fixtures.TagFixture;
import io.openaev.utils.fixtures.composers.AssetGroupComposer;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.json.JSONArray;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@Transactional
class AssetGroupApiTest extends IntegrationTest {

  // asset_groups is v2-active (#6435): a create needs a single-tenant scope, so these functional
  // tests go through the tenant route like a real client does. Posting to the plain URI now
  // returns 400 by design (TenantWriteScopeResolver refuses to attribute an ambiguous write), a
  // behaviour the pilot pins in ImportMapperHttpIsolationTest#createWithoutSelectorIsRejected.
  private static final String TENANT_ASSET_GROUP_URI = "/api/tenants/{tenantId}/asset_groups";

  @BeforeEach
  void createTenantTheMockUserBelongsTo() throws Exception {
    // Per method, never cached: the class is @TestInstance(PER_CLASS) but WithMockUser recreates
    // the user before EVERY test method, so a tenant linked to one method's user is not linked to
    // the next one's, and the write would come back 403.
    writeTenantId =
        tenantIsolationHelper
            .createTenantWithCurrentUser("ag-api-" + java.util.UUID.randomUUID())
            .getId();
  }

  private static final String ASSET_GROUP_NAME = "assetGroup Test";

  @Autowired private MockMvc mvc;
  @Autowired private AssetGroupRepository assetGroupRepository;
  @Autowired private EndpointRepository endpointRepository;
  @Autowired private TagRepository tagRepository;
  @Autowired private InjectRepository injectRepository;
  @Autowired private ExerciseService exerciseService;
  @Autowired private EntityManager entityManager;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private AssetGroupComposer assetGroupComposer;
  @Autowired private TenantIsolationTestHelper tenantIsolationHelper;

  /**
   * A tenant the mock user is really a member of. Since asset_groups went v2-active a create needs
   * a single-tenant scope, and the scope comes from the caller's membership: posting to the plain
   * URI is a 400 (ambiguous) and posting to a tenant the caller does not belong to is a 403. The
   * helper wires the membership the same way the isolation tests do.
   */
  private String writeTenantId;

  /** An asset group of the tenant the test writes to. */
  private AssetGroup assetGroupOfWriteTenant(String name) {
    AssetGroup assetGroup = createDefaultAssetGroup(name);
    assetGroup.setTenant(new Tenant(writeTenantId));
    return assetGroup;
  }

  private AssetGroup dynamicAssetGroupOfWriteTenant(String name, Filters.FilterGroup filter) {
    AssetGroup assetGroup = createAssetGroupWithDynamicFilter(name, filter);
    assetGroup.setTenant(new Tenant(writeTenantId));
    return assetGroup;
  }

  /**
   * A create resolves the tags of its body in the tenant it writes to, so a tag named in the body
   * belongs to that tenant; the fixture would otherwise seed it in the default one.
   */
  private Tag saveTagOfWriteTenant() {
    Tag tag = TagFixture.getTagNoId();
    tag.setTenant(new Tenant(writeTenantId));
    return tagRepository.save(tag);
  }

  @DisplayName(
      "Given valid AssetGroupInput, should create and get assetGroup without dynamic filter successfully")
  @Test
  @WithMockUser(isAdmin = true)
  void given_validAssetGroupInput_should_createAndGetAssetGroupWithoutDynamicFilterSuccessfully()
      throws Exception {
    // -- PREPARE --
    Tag tag = saveTagOfWriteTenant();
    AssetGroupInput assetGroupInput = createAssetGroupWithTags("Asset group", List.of(tag.getId()));
    Filters.FilterGroup filterGroupExpected = Filters.FilterGroup.defaultFilterGroup();

    // --EXECUTE--
    String response =
        mvc.perform(
                post(TENANT_ASSET_GROUP_URI, writeTenantId)
                    .content(asJsonString(assetGroupInput))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // --ASSERT--
    assertThatJson(response).node("asset_group_name").isEqualTo(assetGroupInput.getName());
    assertThatJson(response)
        .node("asset_group_description")
        .isEqualTo(assetGroupInput.getDescription());
    // Check default because null in the input
    assertThatJson(response).node("asset_group_dynamic_filter").isEqualTo(filterGroupExpected);
    assertThatJson(response).node("asset_group_tags[0]").isEqualTo(tag.getId());

    // --EXECUTE--
    String response2 =
        mvc.perform(
                get(ASSET_GROUP_URI + "/" + JsonPath.read(response, "$.asset_group_id"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // --ASSERT--
    assertThatJson(response2).node("asset_group_name").isEqualTo(assetGroupInput.getName());
    assertThatJson(response2)
        .node("asset_group_description")
        .isEqualTo(assetGroupInput.getDescription());
    // Check default because null in the input
    assertThatJson(response2).node("asset_group_dynamic_filter").isEqualTo(filterGroupExpected);
    assertThatJson(response2).node("asset_group_tags[0]").isEqualTo(tag.getId());
  }

  @DisplayName(
      "Given valid AssetGroupInput, should create and get assetGroup with dynamic filter successfully")
  @Test
  @WithMockUser(isAdmin = true)
  void given_validAssetGroupInput_should_createAndGetAssetGroupWithDynamicFilterSuccessfully()
      throws Exception {
    // -- PREPARE --
    Filters.FilterGroup dynamicFilter =
        Filters.FilterGroup.builder()
            .mode(Filters.FilterMode.or)
            .filters(
                List.of(
                    Filters.Filter.builder()
                        .key("endpoint_platform")
                        .mode(Filters.FilterMode.or)
                        .operator(Filters.FilterOperator.eq)
                        .values(List.of("Windows"))
                        .build()))
            .build();
    AssetGroupInput assetGroupInput =
        createAssetGroupWithDynamicFilters("Asset group", dynamicFilter);

    // --EXECUTE--
    String response =
        mvc.perform(
                post(TENANT_ASSET_GROUP_URI, writeTenantId)
                    .content(asJsonString(assetGroupInput))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // --ASSERT--
    assertThatJson(response).node("asset_group_name").isEqualTo(assetGroupInput.getName());
    assertThatJson(response)
        .node("asset_group_description")
        .isEqualTo(assetGroupInput.getDescription());
    // Check default because null in the input
    assertThatJson(response).node("asset_group_dynamic_filter").isEqualTo(dynamicFilter);

    // --EXECUTE--
    String response2 =
        mvc.perform(
                get(ASSET_GROUP_URI + "/" + JsonPath.read(response, "$.asset_group_id"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // --ASSERT--
    assertThatJson(response2).node("asset_group_name").isEqualTo(assetGroupInput.getName());
    assertThatJson(response2)
        .node("asset_group_description")
        .isEqualTo(assetGroupInput.getDescription());
    // Check default because null in the input
    assertThatJson(response2).node("asset_group_dynamic_filter").isEqualTo(dynamicFilter);
  }

  @DisplayName(
      "Create one asset group with Java and one with SQL, compare them to check the both asset_group_dynamic_filter are the same")
  @Test
  @WithMockUser(isAdmin = true)
  void should_createOneAssetGroupWithJavaAndOneWithSQLAndCompareThem() throws Exception {
    // -- PREPARE --
    Tag tag = saveTagOfWriteTenant();
    AssetGroupInput assetGroupInput = createAssetGroupWithTags("Asset group", List.of(tag.getId()));

    // --EXECUTE--
    String response =
        mvc.perform(
                post(TENANT_ASSET_GROUP_URI, writeTenantId)
                    .content(asJsonString(assetGroupInput))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    entityManager
        .createNativeQuery(
            "INSERT INTO asset_groups (asset_group_id, asset_group_name, tenant_id) VALUES ('test_id', 'test_name', '"
                + writeTenantId
                + "')")
        .executeUpdate();
    Object resultSql =
        entityManager
            .createNativeQuery(
                "SELECT asset_group_dynamic_filter FROM asset_groups WHERE asset_group_id = 'test_id'")
            .getSingleResult();
    entityManager.flush();
    entityManager.clear();

    // --ASSERT--
    // Check default because null in the input
    assertThatJson(response).node("asset_group_dynamic_filter").isEqualTo(resultSql);
  }

  @DisplayName("Given valid AssetGroupInput, should update assetGroup successfully")
  @Test
  @WithMockUser(isAdmin = true)
  void given_validAssetGroupInput_should_updateAssetGroupSuccessfully() throws Exception {
    // --PREPARE--
    AssetGroup input = assetGroupOfWriteTenant("Asset group");
    AssetGroup assetGroup = assetGroupRepository.save(input);
    String newName = "Asset group updated";
    input.setName(newName);

    // --EXECUTE--
    String response =
        mvc.perform(
                put(ASSET_GROUP_URI + "/" + assetGroup.getId())
                    .content(asJsonString(input))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // --ASSERT--
    assertEquals(newName, JsonPath.read(response, "$.asset_group_name"));
    assertEquals(input.getDescription(), JsonPath.read(response, "$.asset_group_description"));
  }

  @DisplayName(
      "Given valid AssetGroupInput for a nonexistent assetGroup, should return 404 Not Found")
  @Test
  @WithMockUser(isAdmin = true)
  void given_validAssetGroupInputForNonexistentAssetGroup_should_returnNotFound() throws Exception {
    // --PREPARE--
    AssetGroupInput input = createDefaultAssetGroupInput("Asset group updated");
    String nonexistentAssetGroupId = "nonexistent-id";

    // --EXECUTE & ASSERT--
    mvc.perform(
            put(ASSET_GROUP_URI + "/" + nonexistentAssetGroupId)
                .content(asJsonString(input))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andExpect(status().isNotFound());
  }

  @DisplayName("Given existing assetGroup, should delete assetGroup successfully")
  @Test
  @WithMockUser(isAdmin = true)
  void given_existingAssetGroup_should_deleteAssetGroupSuccessfully() throws Exception {
    // --PREPARE--
    AssetGroup assetGroup = assetGroupRepository.save(assetGroupOfWriteTenant("Asset group"));

    // --EXECUTE--
    mvc.perform(
            delete(ASSET_GROUP_URI + "/" + assetGroup.getId())
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andExpect(status().is2xxSuccessful());

    // --ASSERT--
    assertTrue(assetGroupRepository.findById(assetGroup.getId()).isEmpty());
  }

  @Nested
  @DisplayName("DELETE /api/asset_groups - bulk delete")
  class BulkDeleteAssetGroups {

    @Test
    @DisplayName("Given explicit asset group ids, should delete only those asset groups")
    @WithMockUser(isAdmin = true)
    void given_explicitAssetGroupIds_should_deleteOnlyThoseAssetGroups() throws Exception {
      // -- PREPARE --
      AssetGroup toDelete1 = assetGroupRepository.save(assetGroupOfWriteTenant("Bulk delete 1"));
      AssetGroup toDelete2 = assetGroupRepository.save(assetGroupOfWriteTenant("Bulk delete 2"));
      AssetGroup toKeep = assetGroupRepository.save(assetGroupOfWriteTenant("Bulk keep"));

      AssetGroupBulkProcessingInput input = new AssetGroupBulkProcessingInput();
      input.setAssetGroupIdsToProcess(List.of(toDelete1.getId(), toDelete2.getId()));

      // -- EXECUTE --
      String response =
          mvc.perform(
                  delete(ASSET_GROUP_URI)
                      .content(asJsonString(input))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      entityManager.flush();
      entityManager.clear();

      // -- ASSERT --
      assertEquals(2, new JSONArray(response).length());
      assertTrue(assetGroupRepository.findById(toDelete1.getId()).isEmpty());
      assertTrue(assetGroupRepository.findById(toDelete2.getId()).isEmpty());
      assertTrue(assetGroupRepository.findById(toKeep.getId()).isPresent());
    }

    @Test
    @DisplayName(
        "Given a search input with ignored ids, should delete matching asset groups except the ignored ones")
    @WithMockUser(isAdmin = true)
    void given_searchInputWithIgnoredIds_should_deleteMatchingAssetGroupsExceptIgnored()
        throws Exception {
      // -- PREPARE --
      AssetGroup toDelete = assetGroupRepository.save(assetGroupOfWriteTenant("Bulkwipe one"));
      AssetGroup toIgnore = assetGroupRepository.save(assetGroupOfWriteTenant("Bulkwipe two"));
      AssetGroup unrelated = assetGroupRepository.save(assetGroupOfWriteTenant("Unrelated"));

      AssetGroupBulkProcessingInput input = new AssetGroupBulkProcessingInput();
      input.setSearchPaginationInput(PaginationFixture.simpleTextSearch("Bulkwipe"));
      input.setAssetGroupIdsToIgnore(List.of(toIgnore.getId()));

      // -- EXECUTE --
      mvc.perform(
              delete(ASSET_GROUP_URI)
                  .content(asJsonString(input))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful());

      entityManager.flush();
      entityManager.clear();

      // -- ASSERT --
      assertTrue(assetGroupRepository.findById(toDelete.getId()).isEmpty());
      assertTrue(assetGroupRepository.findById(toIgnore.getId()).isPresent());
      assertTrue(assetGroupRepository.findById(unrelated.getId()).isPresent());
    }

    @Test
    @DisplayName("Given both explicit ids and a search input, should return a bad request")
    @WithMockUser(isAdmin = true)
    void given_bothIdsAndSearchInput_should_returnBadRequest() throws Exception {
      // -- PREPARE --
      AssetGroupBulkProcessingInput input = new AssetGroupBulkProcessingInput();
      input.setAssetGroupIdsToProcess(List.of("some-id"));
      input.setSearchPaginationInput(PaginationFixture.simpleTextSearch("some text"));

      // -- EXECUTE & ASSERT --
      mvc.perform(
              delete(ASSET_GROUP_URI)
                  .content(asJsonString(input))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().is4xxClientError());
    }
  }

  @DisplayName("Given no existing assetGroup, should throw an exception")
  @Test
  @WithMockUser(isAdmin = true)
  void given_notExistingAssetGroup_should_throwAnException() throws Exception {
    // -- PREPARE --
    String nonexistentAssetGroupId = "nonexistent-id";

    // --EXECUTE--
    mvc.perform(
            delete(ASSET_GROUP_URI + "/" + nonexistentAssetGroupId)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andExpect(status().is4xxClientError());
  }

  // Options endpoint tests

  private Inject prepareOptionsEndpointTestData() {
    // Teams
    AssetGroup ag1input = assetGroupOfWriteTenant(ASSET_GROUP_NAME + "1");
    AssetGroup ag1 = this.assetGroupRepository.save(ag1input);
    AssetGroup ag2input = assetGroupOfWriteTenant(ASSET_GROUP_NAME + "2");
    AssetGroup ag2 = this.assetGroupRepository.save(ag2input);
    AssetGroup ag3input = assetGroupOfWriteTenant(ASSET_GROUP_NAME + "3");
    AssetGroup ag3 = this.assetGroupRepository.save(ag3input);
    AssetGroup ag4input = assetGroupOfWriteTenant(ASSET_GROUP_NAME + "4");
    AssetGroup ag4 = this.assetGroupRepository.save(ag4input);
    Exercise exInput = ExerciseFixture.getExercise();
    exInput.setTenant(new Tenant(writeTenantId));
    Exercise exercise = this.exerciseService.createExercise(exInput);
    // Inject
    Inject inject = getDefaultInject();
    inject.setTenant(new Tenant(writeTenantId));
    inject.setExercise(exercise);
    inject.setAssetGroups(
        new ArrayList<>() {
          {
            add(ag1);
            add(ag2);
            add(ag3);
            add(ag4);
          }
        });
    return this.injectRepository.save(inject);
  }

  Stream<Arguments> optionsByNameTestParameters() {
    return Stream.of(
        Arguments.of(
            null, false, 0), // Case 1: searchText is null and simulationOrScenarioId is null
        Arguments.of(
            ASSET_GROUP_NAME,
            false,
            0), // Case 2: searchText is valid and simulationOrScenarioId is null
        Arguments.of(
            ASSET_GROUP_NAME + "2",
            false,
            0), // Case 2: searchText is valid and simulationOrScenarioId is null
        Arguments.of(
            null, true, 4), // Case 3: searchText is null and simulationOrScenarioId is valid
        Arguments.of(
            ASSET_GROUP_NAME,
            true,
            4), // Case 4: searchText is valid and simulationOrScenarioId is valid
        Arguments.of(
            ASSET_GROUP_NAME + "2",
            true,
            1) // Case 5: searchText is valid and simulationOrScenarioId is valid
        );
  }

  @DisplayName("Test optionsByName")
  @ParameterizedTest
  @MethodSource("optionsByNameTestParameters")
  @WithMockUser(isAdmin = true)
  void optionsByNameTest(
      String searchText, Boolean simulationOrScenarioId, Integer expectedNumberOfResults)
      throws Exception {
    // --PREPARE--
    Inject i = prepareOptionsEndpointTestData();
    Exercise exercise = i.getExercise();

    // --EXECUTE--;
    String response =
        mvc.perform(
                get(ASSET_GROUP_URI + "/options")
                    .queryParam("searchText", searchText)
                    .queryParam("sourceId", simulationOrScenarioId ? exercise.getId() : null)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andReturn()
            .getResponse()
            .getContentAsString();

    JSONArray jsonArray = new JSONArray(response);

    // --ASSERT--
    assertEquals(expectedNumberOfResults, jsonArray.length());
  }

  Stream<Arguments> optionsByIdTestParameters() {
    return Stream.of(
        Arguments.of(0, 0), // Case 1: 0 ID given
        Arguments.of(1, 1), // Case 1: 1 ID given
        Arguments.of(2, 2) // Case 2: 2 IDs given
        );
  }

  @DisplayName("Test optionsById")
  @ParameterizedTest
  @MethodSource("optionsByIdTestParameters")
  @WithMockUser(isAdmin = true)
  void optionsByIdTest(Integer numberOfAssetGroupsToProvide, Integer expectedNumberOfResults)
      throws Exception {
    // --PREPARE--
    Inject inject = prepareOptionsEndpointTestData();
    List<AssetGroup> assetGroups = inject.getAssetGroups();

    List<String> idsToSearch = new ArrayList<>();
    for (int i = 0; i < numberOfAssetGroupsToProvide; i++) {
      idsToSearch.add(assetGroups.get(i).getId());
    }

    // --EXECUTE--;
    String response =
        mvc.perform(
                post(ASSET_GROUP_URI + "/options")
                    .content(asJsonString(idsToSearch))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andReturn()
            .getResponse()
            .getContentAsString();

    JSONArray jsonArray = new JSONArray(response);

    // --ASSERT--
    assertEquals(expectedNumberOfResults, jsonArray.length());
  }

  @Nested
  @DisplayName("GET /findings/options")
  class FindingOptions {

    @Test
    @DisplayName("Proposes every group of the tenant, a dynamic one without finding included")
    @WithMockUser(isAdmin = true)
    void given_staticAndDynamicGroups_should_proposeBoth() throws Exception {
      // Arrange
      String name = "Finding options " + java.util.UUID.randomUUID();
      AssetGroup staticGroup = assetGroupRepository.save(assetGroupOfWriteTenant(name + " static"));
      AssetGroup dynamicGroup = createAssetGroupOnHostname(name + " dynamic", "no-such-host");
      dynamicGroup.setTenant(new Tenant(writeTenantId));
      assetGroupRepository.save(dynamicGroup);

      // Act
      String response =
          mvc.perform(
                  get(TENANT_ASSET_GROUP_URI + "/findings/options", writeTenantId)
                      .queryParam("searchText", name)
                      .accept(MediaType.APPLICATION_JSON))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      assertThatJson(response)
          .inPath("$[*].id")
          .isArray()
          .containsExactlyInAnyOrder(staticGroup.getId(), dynamicGroup.getId());
    }

    @Test
    @DisplayName("In a simulation, proposes only the groups its injects target")
    @WithMockUser(isAdmin = true)
    void given_simulationContext_should_proposeOnlyTargetedGroups() throws Exception {
      // Arrange
      String name = "Finding options " + java.util.UUID.randomUUID();
      AssetGroup targeted = assetGroupRepository.save(assetGroupOfWriteTenant(name + " targeted"));
      assetGroupRepository.save(assetGroupOfWriteTenant(name + " other"));
      Exercise exerciseInput = ExerciseFixture.getExercise();
      exerciseInput.setTenant(new Tenant(writeTenantId));
      Exercise exercise = exerciseService.createExercise(exerciseInput);
      Inject inject = getDefaultInject();
      inject.setTenant(new Tenant(writeTenantId));
      inject.setExercise(exercise);
      inject.setAssetGroups(new ArrayList<>(List.of(targeted)));
      injectRepository.save(inject);

      // Act
      String response = findingOptions(name, exercise.getId());

      // Assert
      assertThatJson(response).inPath("$[*].id").isArray().containsExactly(targeted.getId());
    }

    @Test
    @DisplayName(
        "With a context that is not an inject, a simulation or a scenario, proposes every group")
    @WithMockUser(isAdmin = true)
    void given_otherContext_should_proposeEveryGroup() throws Exception {
      // Arrange
      String name = "Finding options " + java.util.UUID.randomUUID();
      AssetGroup first = assetGroupRepository.save(assetGroupOfWriteTenant(name + " 1"));
      AssetGroup second = assetGroupRepository.save(assetGroupOfWriteTenant(name + " 2"));

      // Act
      String response = findingOptions(name, java.util.UUID.randomUUID().toString());

      // Assert
      assertThatJson(response)
          .inPath("$[*].id")
          .isArray()
          .containsExactlyInAnyOrder(first.getId(), second.getId());
    }

    private String findingOptions(String searchText, String sourceId) throws Exception {
      return mvc.perform(
              get(TENANT_ASSET_GROUP_URI + "/findings/options", writeTenantId)
                  .queryParam("searchText", searchText)
                  .queryParam("sourceId", sourceId)
                  .accept(MediaType.APPLICATION_JSON))
          .andExpect(status().isOk())
          .andReturn()
          .getResponse()
          .getContentAsString();
    }
  }

  @Nested
  @DisplayName("GET /api/asset-groups - assets resolution")
  class GetAssetGroupsAssets {

    private Endpoint windowsX86;
    private Endpoint windowsArm;
    private Endpoint linuxX86;

    @BeforeEach
    void setUp() {
      windowsX86 =
          endpointComposer
              .forEndpoint(
                  EndpointFixture.createEndpoint(
                      "win-x86",
                      Endpoint.PLATFORM_TYPE.Windows,
                      Endpoint.PLATFORM_ARCH.x86_64,
                      "win-host-01",
                      new String[] {"10.0.0.1"}))
              .withTenant(new Tenant(writeTenantId))
              .persist()
              .get();
      windowsArm =
          endpointComposer
              .forEndpoint(
                  EndpointFixture.createEndpoint(
                      "win-arm",
                      Endpoint.PLATFORM_TYPE.Windows,
                      Endpoint.PLATFORM_ARCH.arm64,
                      "win-host-02",
                      new String[] {"10.0.0.2"}))
              .withTenant(new Tenant(writeTenantId))
              .persist()
              .get();
      linuxX86 =
          endpointComposer
              .forEndpoint(
                  EndpointFixture.createEndpoint(
                      "linux-x86",
                      Endpoint.PLATFORM_TYPE.Linux,
                      Endpoint.PLATFORM_ARCH.x86_64,
                      "linux-host-01",
                      new String[] {"10.0.1.1"}))
              .withTenant(new Tenant(writeTenantId))
              .persist()
              .get();
    }

    private List<String> getDynamicAssetIds(String response, String groupName) {
      List<Map<String, Object>> groups =
          JsonPath.read(response, "$[?(@.asset_group_name == '" + groupName + "')]");
      assertEquals(1, groups.size());
      return (List<String>) groups.getFirst().get("asset_group_dynamic_assets");
    }

    @DisplayName(
        "Given a static asset group with endpoints, should return asset_group_assets with correct IDs")
    @Test
    @WithMockUser(isAdmin = true)
    void given_staticAssetGroupWithEndpoints_should_returnCorrectAssetIds() throws Exception {
      // Arrange
      EndpointComposer.Composer winComposer = endpointComposer.forEndpoint(windowsX86);
      EndpointComposer.Composer linuxComposer = endpointComposer.forEndpoint(linuxX86);
      assetGroupComposer
          .forAssetGroup(assetGroupOfWriteTenant("Static group"))
          .withAsset(winComposer)
          .withAsset(linuxComposer)
          .persist();

      // Act
      String response =
          mvc.perform(get(ASSET_GROUP_URI).accept(MediaType.APPLICATION_JSON))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      List<Map<String, Object>> matchingGroups =
          JsonPath.read(response, "$[?(@.asset_group_name == 'Static group')]");
      assertEquals(1, matchingGroups.size());

      List<String> assetIds = (List<String>) matchingGroups.getFirst().get("asset_group_assets");
      assertEquals(2, assetIds.size());
      assertTrue(assetIds.contains(windowsX86.getId()));
      assertTrue(assetIds.contains(linuxX86.getId()));

      List<String> dynamicAssets =
          (List<String>) matchingGroups.getFirst().get("asset_group_dynamic_assets");
      assertTrue(dynamicAssets.isEmpty());
    }

    @DisplayName(
        "Given an empty static asset group, should return empty asset_group_assets and empty dynamic_assets")
    @Test
    @WithMockUser(isAdmin = true)
    void given_emptyStaticAssetGroup_should_returnEmptyAssets() throws Exception {
      // Arrange
      assetGroupComposer.forAssetGroup(assetGroupOfWriteTenant("Empty group")).persist();

      // Act
      String response =
          mvc.perform(get(ASSET_GROUP_URI).accept(MediaType.APPLICATION_JSON))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      List<Map<String, Object>> matchingGroups =
          JsonPath.read(response, "$[?(@.asset_group_name == 'Empty group')]");
      assertEquals(1, matchingGroups.size());

      List<String> staticAssets =
          (List<String>) matchingGroups.getFirst().get("asset_group_assets");
      assertTrue(staticAssets.isEmpty());

      List<String> dynamicAssets =
          (List<String>) matchingGroups.getFirst().get("asset_group_dynamic_assets");
      assertTrue(dynamicAssets.isEmpty());
    }

    @DisplayName("Dynamic filter should return only matching endpoints")
    @ParameterizedTest(name = "Filter on {0} ({1}) with value {2}")
    @MethodSource("dynamicFilterParameters")
    @WithMockUser(isAdmin = true)
    void given_dynamicFilter_should_returnOnlyMatchingEndpoints(
        String filterKey, String operator, List<String> values, List<String> expectedEndpointNames)
        throws Exception {
      // Arrange
      Filters.FilterGroup dynamicFilter =
          Filters.FilterGroup.builder()
              .filters(
                  List.of(
                      Filters.Filter.builder()
                          .key(filterKey)
                          .operator(Filters.FilterOperator.valueOf(operator))
                          .values(values)
                          .build()))
              .build();

      AssetGroup group = dynamicAssetGroupOfWriteTenant("Dynamic filter group", dynamicFilter);
      assetGroupComposer.forAssetGroup(group).persist();

      // Act
      String response =
          mvc.perform(get(ASSET_GROUP_URI).accept(MediaType.APPLICATION_JSON))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      List<String> dynamicAssetIds = getDynamicAssetIds(response, "Dynamic filter group");
      Map<String, Endpoint> endpointsByName =
          Map.of("windowsX86", windowsX86, "windowsArm", windowsArm, "linuxX86", linuxX86);
      List<String> expectedIds =
          expectedEndpointNames.stream().map(name -> endpointsByName.get(name).getId()).toList();
      assertEquals(expectedIds.size(), dynamicAssetIds.size());
      assertTrue(dynamicAssetIds.containsAll(expectedIds));
    }

    static Stream<Arguments> dynamicFilterParameters() {
      return Stream.of(
          Arguments.of(
              "endpoint_platform",
              "eq",
              List.of(Endpoint.PLATFORM_TYPE.Windows.name()),
              List.of("windowsX86", "windowsArm")),
          Arguments.of(
              "endpoint_arch",
              "eq",
              List.of(Endpoint.PLATFORM_ARCH.arm64.name()),
              List.of("windowsArm")),
          Arguments.of(
              "asset_hostname",
              "contains",
              List.of("win-host"),
              List.of("windowsX86", "windowsArm")),
          Arguments.of("asset_ips", "contains", List.of("10.0.1"), List.of("linuxX86")));
    }

    private Tag saveTag(String name) {
      Tag tag = TagFixture.getTagWithText(name);
      tag.setTenant(new Tenant(writeTenantId));
      return tagRepository.save(tag);
    }

    private Filters.Filter ruleOf(String key, Filters.FilterOperator operator, String value) {
      return Filters.Filter.builder()
          .key(key)
          .mode(Filters.FilterMode.or)
          .operator(operator)
          .values(List.of(value))
          .build();
    }

    private List<String> resolveDynamicAssetIds(
        String groupName, Filters.FilterMode mode, List<Filters.Filter> rules) throws Exception {
      Filters.FilterGroup dynamicFilter =
          Filters.FilterGroup.builder().mode(mode).filters(rules).build();
      assetGroupComposer
          .forAssetGroup(dynamicAssetGroupOfWriteTenant(groupName, dynamicFilter))
          .persist();
      String response =
          mvc.perform(get(ASSET_GROUP_URI).accept(MediaType.APPLICATION_JSON))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();
      return getDynamicAssetIds(response, groupName);
    }

    private void assertSameIds(List<String> actual, Endpoint... expected) {
      List<String> expectedIds = Stream.of(expected).map(Endpoint::getId).toList();
      assertEquals(expectedIds.size(), actual.size(), "members: " + actual);
      assertTrue(actual.containsAll(expectedIds), "members: " + actual);
    }

    @Nested
    @DisplayName("Dynamic rule on tags and the other asset attributes")
    class DynamicRuleOnTags {

      private Tag workplace;
      private Tag server;

      @BeforeEach
      void tagEndpoints() {
        workplace = saveTag("workplace");
        server = saveTag("server");
        windowsX86.getTags().add(workplace);
        linuxX86.getTags().add(workplace);
        windowsArm.getTags().add(server);
        windowsArm.setDescription("Kiosk in the lobby");
        linuxX86.setMacAddresses(new String[] {"aa:bb:cc:dd:ee:ff"});
        endpointRepository.saveAll(List.of(windowsX86, windowsArm, linuxX86));
        entityManager.flush();
      }

      @Test
      @WithMockUser(isAdmin = true)
      @DisplayName("asset_tags = X resolves exactly the endpoints carrying tag X")
      void given_tagRule_should_resolveOnlyTaggedEndpoints() throws Exception {
        List<String> members =
            resolveDynamicAssetIds(
                "Workplace",
                Filters.FilterMode.and,
                List.of(ruleOf("asset_tags", Filters.FilterOperator.eq, workplace.getId())));
        assertSameIds(members, windowsX86, linuxX86);
      }

      @Test
      @WithMockUser(isAdmin = true)
      @DisplayName("asset_tags != X resolves the endpoints without tag X")
      void given_negativeTagRule_should_resolveUntaggedEndpoints() throws Exception {
        List<String> members =
            resolveDynamicAssetIds(
                "Not workplace",
                Filters.FilterMode.and,
                List.of(ruleOf("asset_tags", Filters.FilterOperator.not_eq, workplace.getId())));
        assertSameIds(members, windowsArm);
      }

      @Test
      @WithMockUser(isAdmin = true)
      @DisplayName("asset_tags = X AND platform = Windows resolves the intersection")
      void given_tagRuleAndPlatformRule_should_resolveIntersection() throws Exception {
        List<String> members =
            resolveDynamicAssetIds(
                "Windows workplace",
                Filters.FilterMode.and,
                List.of(
                    ruleOf("asset_tags", Filters.FilterOperator.eq, workplace.getId()),
                    ruleOf(
                        "endpoint_platform",
                        Filters.FilterOperator.eq,
                        Endpoint.PLATFORM_TYPE.Windows.name())));
        assertSameIds(members, windowsX86);
      }

      @Test
      @WithMockUser(isAdmin = true)
      @DisplayName("asset_tags = X OR platform = Linux resolves the union")
      void given_tagRuleOrPlatformRule_should_resolveUnion() throws Exception {
        List<String> members =
            resolveDynamicAssetIds(
                "Servers or Linux",
                Filters.FilterMode.or,
                List.of(
                    ruleOf("asset_tags", Filters.FilterOperator.eq, server.getId()),
                    ruleOf(
                        "endpoint_platform",
                        Filters.FilterOperator.eq,
                        Endpoint.PLATFORM_TYPE.Linux.name())));
        assertSameIds(members, windowsArm, linuxX86);
      }

      @Test
      @WithMockUser(isAdmin = true)
      @DisplayName("asset_description contains resolves on the description")
      void given_descriptionRule_should_resolveMatchingEndpoints() throws Exception {
        List<String> members =
            resolveDynamicAssetIds(
                "Lobby",
                Filters.FilterMode.and,
                List.of(ruleOf("asset_description", Filters.FilterOperator.contains, "lobby")));
        assertSameIds(members, windowsArm);
      }

      @Test
      @WithMockUser(isAdmin = true)
      @DisplayName("asset_mac_addresses contains resolves on the MAC addresses")
      void given_macAddressRule_should_resolveMatchingEndpoints() throws Exception {
        List<String> members =
            resolveDynamicAssetIds(
                "MAC",
                Filters.FilterMode.and,
                List.of(
                    ruleOf("asset_mac_addresses", Filters.FilterOperator.contains, "aa:bb:cc")));
        assertSameIds(members, linuxX86);
      }
    }
  }
}
