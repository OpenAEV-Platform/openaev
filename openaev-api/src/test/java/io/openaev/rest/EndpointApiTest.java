package io.openaev.rest;

import static io.openaev.rest.asset.endpoint.EndpointApi.ASSET_URI;
import static io.openaev.rest.asset.endpoint.EndpointApi.ENDPOINT_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static io.openaev.utils.fixtures.AgentFixture.createAgent;
import static io.openaev.utils.fixtures.AgentFixture.createDefaultAgentService;
import static io.openaev.utils.fixtures.EndpointFixture.*;
import static io.openaev.utils.fixtures.InjectFixture.getDefaultInject;
import static io.openaev.utils.fixtures.TagFixture.getTagNoId;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.architecture.CoversTenantIsolation;
import io.openaev.config.cache.MarkingClearanceCacheManager;
import io.openaev.database.model.*;
import io.openaev.database.model.Tag;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.AssetAgentJobRepository;
import io.openaev.database.repository.AssetGroupRepository;
import io.openaev.database.repository.EndpointRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.SecurityPlatformRepository;
import io.openaev.database.repository.TagRepository;
import io.openaev.database.repository.TenantRepository;
import io.openaev.rest.asset.endpoint.form.EndpointInput;
import io.openaev.rest.asset.endpoint.form.EndpointRegisterInput;
import io.openaev.rest.asset.form.AssetBulkProcessingInput;
import io.openaev.rest.exercise.service.ExerciseService;
import io.openaev.rest.inject.service.InjectStatusService;
import io.openaev.service.EndpointService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.ExecutorFixture;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.MarkingDefinitionFixture;
import io.openaev.utils.fixtures.PaginationFixture;
import io.openaev.utils.fixtures.SecurityPlatformFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.composers.AgentComposer;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.ExecutorComposer;
import io.openaev.utils.fixtures.composers.MarkingDefinitionComposer;
import io.openaev.utils.fixtures.composers.TenantGroupComposer;
import io.openaev.utils.mapper.EndpointMapper;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utils.pagination.SearchPaginationInput;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.json.JSONArray;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@Transactional
// The statement inspector gates the executors table, so the AgentExecutorJoin nested test
// exercises the eager agent-to-executor join with the rewrite production applies.
@CoversTenantIsolation("asset_agent_jobs")
class EndpointApiTest extends IntegrationTest {

  @Autowired private MockMvc mvc;
  @Autowired private TagRepository tagRepository;
  @Autowired private EndpointRepository endpointRepository;
  @Autowired private SecurityPlatformRepository securityPlatformRepository;
  @Autowired private InjectRepository injectRepository;
  @Autowired private ExerciseService exerciseService;
  @Autowired private ExecutorComposer executorComposer;
  @Autowired private ExecutorFixture executorFixture;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private AgentComposer agentComposer;
  @Autowired private MarkingDefinitionComposer markingDefinitionComposer;
  @Autowired private TenantGroupComposer tenantGroupComposer;
  @Autowired private MarkingClearanceCacheManager markingClearanceCacheManager;

  @MockitoSpyBean private EndpointService endpointService;
  @MockitoSpyBean private AssetAgentJobRepository assetAgentJobRepository;
  @MockitoSpyBean private InjectStatusService injectStatusService;
  @Autowired private AssetGroupRepository assetGroupRepository;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private DataSource dataSource;
  @Autowired private io.openaev.utils.mockUser.TestUserHolder testUserHolder;

  @BeforeEach
  public void setup() {
    executorComposer.forExecutor(executorFixture.getDefaultExecutor()).persist();
    // Link mock user to the default tenant so TxCtx resolves a valid write scope
    if (testUserHolder.get() != null) {
      tenantRepository.addUserToTenant(testUserHolder.get().getId(), Tenant.DEFAULT_TENANT_UUID);
    }
  }

  @DisplayName("Given valid input, should create an endpoint agentless successfully")
  @Test
  @WithMockUser(isAdmin = true)
  void given_validInput_should_createEndpointAgentlessSuccessfully() throws Exception {
    // --PREPARE--
    Endpoint endpointInput = createEndpoint();

    // --EXECUTE--
    String response =
        mvc.perform(
                post(ENDPOINT_URI + "/agentless")
                    .content(asJsonString(endpointInput))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // --ASSERT
    assertThatJson(response).node("asset_name").isEqualTo(endpointInput.getName());
    assertThatJson(response).node("asset_description").isEqualTo(endpointInput.getDescription());
    assertThatJson(response).node("asset_hostname").isEqualTo(endpointInput.getHostname());
    assertThatJson(response).node("endpoint_platform").isEqualTo(endpointInput.getPlatform());
    assertThatJson(response).node("endpoint_arch").isEqualTo(endpointInput.getArch());
    assertThatJson(response).node("asset_ips").isEqualTo(endpointInput.getIps());
    assertThatJson(response).node("asset_tags").isEqualTo(endpointInput.getTags());
    assertThatJson(response).node("asset_agents").isEqualTo(endpointInput.getAgents());
  }

  @DisplayName(
      "Given a web application input without platform/arch, should create it as WEB_APPLICATION")
  @Test
  @WithMockUser(isAdmin = true)
  void given_webApplicationInput_should_createWithCategory() throws Exception {
    // --PREPARE--
    EndpointInput input = new EndpointInput();
    input.setName("Filigran website");
    input.setCategory(AssetCategory.WEB_APPLICATION);
    input.setSubcategory(AssetSubCategory.WEBSITE);
    input.setUrl("https://filigran.io");
    input.setInternetFacing(true);

    // --EXECUTE--
    String response =
        mvc.perform(
                post(ENDPOINT_URI + "/agentless")
                    .content(asJsonString(input))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // --ASSERT--
    assertThatJson(response).node("asset_category").isEqualTo("WEB_APPLICATION");
    assertThatJson(response).node("asset_subcategory").isEqualTo("WEBSITE");
    assertThatJson(response).node("asset_url").isEqualTo("https://filigran.io");
    assertThatJson(response).node("asset_internet_facing").isEqualTo(true);
    // platform / arch default to Unknown server-side when omitted
    assertThatJson(response).node("endpoint_platform").isEqualTo("Unknown");
    assertThatJson(response).node("endpoint_arch").isEqualTo("Unknown");
  }

  @DisplayName("Given a cloud resource input, should persist provider and native type")
  @Test
  @WithMockUser(isAdmin = true)
  void given_cloudResourceInput_should_persistCloudFields() throws Exception {
    // --PREPARE--
    EndpointInput input = new EndpointInput();
    input.setName("prod-data-bucket");
    input.setCategory(AssetCategory.CLOUD_RESOURCE);
    input.setSubcategory(AssetSubCategory.STORAGE);
    input.setCloudProvider(CloudProvider.AWS);
    input.setCloudNativeType("s3_bucket");
    input.setCloudRegion("eu-west-1");

    // --EXECUTE--
    String response =
        mvc.perform(
                post(ENDPOINT_URI + "/agentless")
                    .content(asJsonString(input))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // --ASSERT--
    assertThatJson(response).node("asset_category").isEqualTo("CLOUD_RESOURCE");
    assertThatJson(response).node("asset_subcategory").isEqualTo("STORAGE");
    assertThatJson(response).node("asset_cloud_provider").isEqualTo("AWS");
    assertThatJson(response).node("asset_cloud_native_type").isEqualTo("s3_bucket");
    assertThatJson(response).node("asset_cloud_region").isEqualTo("eu-west-1");
  }

  @DisplayName(
      "Given an identity input with a blank linked person, should not violate the person FK")
  @Test
  @WithMockUser(isAdmin = true)
  void given_identityInputWithBlankLinkedPerson_should_createWithoutFkViolation() throws Exception {
    // --PREPARE--
    // A cleared person picker submits an empty string; it must be normalized to null so the
    // asset_linked_person -> users(user_id) foreign key is never violated.
    EndpointInput input = new EndpointInput();
    input.setName("svc-account");
    input.setCategory(AssetCategory.IDENTITY);
    input.setSubcategory(AssetSubCategory.SERVICE_ACCOUNT);
    input.setLinkedPerson("");

    // --EXECUTE--
    String response =
        mvc.perform(
                post(ENDPOINT_URI + "/agentless")
                    .content(asJsonString(input))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // --ASSERT--
    assertThatJson(response).node("asset_category").isEqualTo("IDENTITY");
    assertThatJson(response).node("asset_subcategory").isEqualTo("SERVICE_ACCOUNT");
  }

  @DisplayName("Given wrong input, can't create an endpoint agentless successfully")
  @Test
  @WithMockUser(isAdmin = true)
  void given_wrongInput_cant_createEndpointAgentlessSuccessfully() throws Exception {
    // --PREPARE--
    Endpoint endpointInput = new Endpoint();
    endpointInput.setHostname("Missing attributes for this endpoint");

    // --EXECUTE--
    mvc.perform(
            post(ENDPOINT_URI + "/agentless")
                .content(asJsonString(endpointInput))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andExpect(status().is4xxClientError());
  }

  @DisplayName("Given valid endpoint input, should upsert an endpoint successfully")
  @Test
  @WithMockUser(isAdmin = true)
  void given_validEndpointInput_should_upsertEndpointSuccessfully() throws Exception {
    // --PREPARE--
    Tag tag = tagRepository.save(getTagNoId());
    String externalReference = "external01";
    EndpointRegisterInput registerInput =
        createWindowsEndpointRegisterInput(List.of(tag.getId()), externalReference);
    Endpoint endpoint = new Endpoint();
    endpoint.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    endpoint.setUpdateAttributes(registerInput);
    endpoint.setIps(EndpointMapper.setIps(registerInput.getIps()));
    endpoint.setMacAddresses(EndpointMapper.setMacAddresses(registerInput.getMacAddresses()));
    Agent agent = createAgent(endpoint, externalReference);
    endpoint.setAgents(
        new ArrayList<>() {
          {
            add(agent);
          }
        });
    endpointRepository.save(endpoint);

    String newName = "New-hostname";
    registerInput.setHostname(newName);

    Mockito.doReturn("command")
        .when(endpointService)
        .generateUpgradeCommand(
            String.valueOf(Endpoint.PLATFORM_TYPE.Windows),
            null,
            null,
            null,
            Tenant.DEFAULT_TENANT_UUID);

    // --EXECUTE--
    String response =
        mvc.perform(
                post(ENDPOINT_URI + "/register")
                    .content(asJsonString(registerInput))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // --ASSERT--
    assertEquals(newName.toLowerCase(), JsonPath.read(response, "$.asset_hostname"));
  }

  @DisplayName(
      "Given valid input for a non-existing endpoint, should create and upsert successfully")
  @Test
  @WithMockUser(isAdmin = true)
  void given_validInputForNonExistingEndpoint_should_createAndUpsertSuccessfully()
      throws Exception {
    // --PREPARE--
    Tag tag = tagRepository.save(getTagNoId());
    String externalReference = "external01";
    EndpointRegisterInput registerInput =
        createWindowsEndpointRegisterInput(List.of(tag.getId()), externalReference);
    Endpoint endpoint = new Endpoint();
    endpoint.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    endpoint.setUpdateAttributes(registerInput);
    endpoint.setIps(EndpointMapper.setIps(registerInput.getIps()));
    endpoint.setMacAddresses(EndpointMapper.setMacAddresses(registerInput.getMacAddresses()));
    Agent agent = createAgent(endpoint, externalReference);
    endpoint.setAgents(List.of(agent));

    Mockito.doReturn("command")
        .when(endpointService)
        .generateUpgradeCommand(
            String.valueOf(Endpoint.PLATFORM_TYPE.Windows),
            null,
            null,
            null,
            Tenant.DEFAULT_TENANT_UUID);

    // --EXECUTE--
    String response =
        mvc.perform(
                post(ENDPOINT_URI + "/register")
                    .content(asJsonString(registerInput))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // --ASSERT--
    assertEquals(WINDOWS_ASSET_NAME_INPUT, JsonPath.read(response, "$.asset_name"));
  }

  @DisplayName("Given valid input, should update an endpoint successfully")
  @Test
  @WithMockUser(isAdmin = true)
  void given_validInput_should_updateEndpointSuccessfully() throws Exception {
    // --PREPARE--
    Tag tag = tagRepository.save(getTagNoId());
    String externalReference = "external01";
    EndpointInput endpointInput = createWindowsEndpointInput(List.of(tag.getId()));
    Endpoint endpoint = new Endpoint();
    endpoint.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    endpoint.setUpdateAttributes(endpointInput);
    endpoint.setIps(EndpointMapper.setIps(endpointInput.getIps()));
    endpoint.setMacAddresses(EndpointMapper.setMacAddresses(endpointInput.getMacAddresses()));
    Agent agent = createAgent(endpoint, externalReference);
    endpoint.setAgents(
        new ArrayList<>() {
          {
            add(agent);
          }
        });
    Endpoint endpointCreated = endpointRepository.save(endpoint);

    EndpointInput updateInput = new EndpointInput();
    String newName = "New-hostname";
    updateInput.setName(newName);
    updateInput.setHostname(newName);
    updateInput.setIps(endpointInput.getIps());
    updateInput.setPlatform(endpointInput.getPlatform());
    updateInput.setArch(endpointInput.getArch());

    // --EXECUTE--
    String response =
        mvc.perform(
                put(ENDPOINT_URI + "/" + endpointCreated.getId())
                    .content(asJsonString(updateInput))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // --ASSERT
    assertThatJson(response).node("asset_name").isEqualTo(newName);
    assertThatJson(response).node("asset_hostname").isEqualTo(newName.toLowerCase());
    assertThatJson(response).node("endpoint_platform").isEqualTo(endpointCreated.getPlatform());
    assertThatJson(response).node("asset_ips").isEqualTo(endpointCreated.getIps());
  }

  private Endpoint saveInventoryEndpoint(String externalReference) {
    Endpoint endpoint = new Endpoint();
    endpoint.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    endpoint.setName("ww-onedev-control-001");
    endpoint.setHostname("control-001.onedev.ww.example.org");
    endpoint.setIps(new String[] {"198.51.100.7"});
    endpoint.setPlatform(Endpoint.PLATFORM_TYPE.Linux);
    endpoint.setArch(Endpoint.PLATFORM_ARCH.x86_64);
    endpoint.setCategory(AssetCategory.HOST);
    endpoint.setDescription("Created by the inventory collector");
    endpoint.setExternalReference(externalReference);
    return endpointRepository.save(endpoint);
  }

  private EndpointInput discoveredWebApplicationInput(String externalReference) {
    EndpointInput input = new EndpointInput();
    input.setName("control-001.onedev.ww.example.org");
    input.setHostname("control-001.onedev.ww.example.org");
    input.setIps(new String[] {"198.51.100.7", "198.51.100.8"});
    input.setCategory(AssetCategory.WEB_APPLICATION);
    input.setSubcategory(AssetSubCategory.WEBSITE);
    input.setExternalReference(externalReference);
    return input;
  }

  @DisplayName(
      "Given an upsert matched by hostname and IP on another source's endpoint, should keep its"
          + " name, category and external reference and only merge addresses")
  @Test
  @WithMockUser(isAdmin = true)
  void given_upsertMatchingForeignEndpointByHostnameAndIp_should_keepItsIdentity()
      throws Exception {
    // --PREPARE--
    Endpoint foreign = saveInventoryEndpoint("inventory-collector:vps-001");

    // --EXECUTE--
    String response =
        mvc.perform(
                post(ENDPOINT_URI + "/agentless/upsert")
                    .content(
                        asJsonString(
                            discoveredWebApplicationInput(
                                "dns-enum:control-001.onedev.ww.example.org")))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // --ASSERT--
    assertThatJson(response).node("asset_id").isEqualTo(foreign.getId());
    assertThatJson(response).node("asset_name").isEqualTo("ww-onedev-control-001");
    assertThatJson(response).node("asset_category").isEqualTo("HOST");
    assertThatJson(response)
        .node("asset_description")
        .isEqualTo("Created by the inventory collector");
    assertThatJson(response)
        .node("asset_external_reference")
        .isEqualTo("inventory-collector:vps-001");
    assertThatJson(response).node("endpoint_platform").isEqualTo("Linux");
    assertThatJson(response)
        .node("asset_ips")
        .isArray()
        .containsExactlyInAnyOrder("198.51.100.7", "198.51.100.8");
    Endpoint stored =
        endpointRepository
            .findByIdAndTenantId(foreign.getId(), Tenant.DEFAULT_TENANT_UUID)
            .orElseThrow();
    assertThat(stored.getSubcategory()).isNull();
    assertThat(stored.getHostname()).isEqualTo("control-001.onedev.ww.example.org");
  }

  @DisplayName(
      "Given an upsert matched by the caller's own external reference, should update name and"
          + " category")
  @Test
  @WithMockUser(isAdmin = true)
  void given_upsertMatchingOwnExternalReference_should_updateIdentity() throws Exception {
    // --PREPARE--
    String externalReference = "dns-enum:control-001.onedev.ww.example.org";
    Endpoint own = saveInventoryEndpoint(externalReference);

    // --EXECUTE--
    String response =
        mvc.perform(
                post(ENDPOINT_URI + "/agentless/upsert")
                    .content(asJsonString(discoveredWebApplicationInput(externalReference)))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // --ASSERT--
    assertThatJson(response).node("asset_id").isEqualTo(own.getId());
    assertThatJson(response).node("asset_name").isEqualTo("control-001.onedev.ww.example.org");
    assertThatJson(response).node("asset_category").isEqualTo("WEB_APPLICATION");
    assertThatJson(response).node("asset_subcategory").isEqualTo("WEBSITE");
  }

  @DisplayName("Given valid input, should delete an endpoint successfully")
  @Test
  @WithMockUser(isAdmin = true)
  void given_validInput_should_deleteEndpointSuccessfully() throws Exception {
    // --PREPARE--
    Tag tag = tagRepository.save(getTagNoId());
    String externalReference = "external01";
    EndpointInput endpointInput = createWindowsEndpointInput(List.of(tag.getId()));
    Endpoint endpoint = new Endpoint();
    endpoint.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    endpoint.setUpdateAttributes(endpointInput);
    endpoint.setIps(EndpointMapper.setIps(endpointInput.getIps()));
    endpoint.setMacAddresses(EndpointMapper.setMacAddresses(endpointInput.getMacAddresses()));
    Agent agent = createAgent(endpoint, externalReference);
    endpoint.setAgents(
        new ArrayList<>() {
          {
            add(agent);
          }
        });
    Endpoint endpointCreated = endpointRepository.save(endpoint);

    // -- EXECUTE --
    mvc.perform(
            delete(ENDPOINT_URI + "/" + endpointCreated.getId())
                .accept(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andExpect(status().is2xxSuccessful());

    // The 2 calls (delete then get) should not be in the same transaction
    // so we use this workaround to make it work
    entityManager.flush();
    entityManager.clear();

    // -- ASSERT --
    mvc.perform(
            get(ENDPOINT_URI + "/" + endpointCreated.getId())
                .accept(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andExpect(status().is4xxClientError());
  }

  private Inject prepareOptionsEndpointTestData() {
    // Teams
    Endpoint e1input = createEndpoint();
    e1input.setName(WINDOWS_ASSET_NAME_INPUT + "1");
    Endpoint endpoint1 = this.endpointRepository.save(e1input);
    Endpoint e2input = createEndpoint();
    e2input.setName(WINDOWS_ASSET_NAME_INPUT + "2");
    Endpoint endpoint2 = this.endpointRepository.save(e2input);
    Endpoint e3input = createEndpoint();
    e3input.setName(WINDOWS_ASSET_NAME_INPUT + "3");
    Endpoint endpoint3 = this.endpointRepository.save(e3input);
    Endpoint e4input = createEndpoint();
    e4input.setName(WINDOWS_ASSET_NAME_INPUT + "4");
    Endpoint endpoint4 = this.endpointRepository.save(e4input);
    Exercise exInput = ExerciseFixture.getExercise();
    Exercise exercise = this.exerciseService.createExercise(exInput);
    // Inject
    Inject inject = getDefaultInject();
    inject.setExercise(exercise);
    inject.setAssets(
        new ArrayList<>() {
          {
            add(endpoint1);
            add(endpoint2);
            add(endpoint3);
            add(endpoint4);
          }
        });
    return this.injectRepository.save(inject);
  }

  Stream<Arguments> optionsByNameTestParameters() {
    return Stream.of(
        Arguments.of(
            null, false, 0), // Case 1: searchText is null and simulationOrScenarioId is null
        Arguments.of(
            WINDOWS_ASSET_NAME_INPUT,
            false,
            0), // Case 2: searchText is valid and simulationOrScenarioId is null
        Arguments.of(
            WINDOWS_ASSET_NAME_INPUT + "2",
            false,
            0), // Case 2: searchText is valid and simulationOrScenarioId is null
        Arguments.of(
            null, true, 4), // Case 3: searchText is null and simulationOrScenarioId is valid
        Arguments.of(
            WINDOWS_ASSET_NAME_INPUT,
            true,
            4), // Case 4: searchText is valid and simulationOrScenarioId is valid
        Arguments.of(
            WINDOWS_ASSET_NAME_INPUT + "2",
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
                get(ENDPOINT_URI + "/options")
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
  void optionsByIdTest(Integer numberOfAssetToProvide, Integer expectedNumberOfResults)
      throws Exception {
    // --PREPARE--
    Inject inject = prepareOptionsEndpointTestData();
    List<Asset> assets = inject.getAssets();

    List<String> idsToSearch = new ArrayList<>();
    for (int i = 0; i < numberOfAssetToProvide; i++) {
      idsToSearch.add(assets.get(i).getId());
    }

    // --EXECUTE--;
    String response =
        mvc.perform(
                post(ENDPOINT_URI + "/options")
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

  private Filters.Filter buildFilter(String key, Filters.FilterMode mode, List<String> values) {
    Filters.Filter filter = new Filters.Filter();
    filter.setKey(key);
    filter.setMode(mode);
    filter.setOperator(Filters.FilterOperator.eq);
    filter.setValues(values);
    return filter;
  }

  /**
   * These assert v2 isolation: {@code assets} is gated like every tenant table, so each
   * cross-tenant read and write goes through the statement inspector.
   */
  @Nested
  @DisplayName("Tenant Isolation")
  @WithMockUser(isAdmin = true)
  class TenantIsolation {

    @Nested
    @DisplayName("Scenario-style endpoint isolation")
    @WithMockUser
    class EndpointCrudIsolation {

      private final List<String> committedTenantIds = new ArrayList<>();

      @AfterEach
      void cleanupCommittedTenants() {
        if (!committedTenantIds.isEmpty()) {
          tenantHelper.deleteCommittedTenants(committedTenantIds.toArray(new String[0]));
          committedTenantIds.clear();
        }
      }

      /**
       * Commits everything created so far (tenants + the seeded endpoint, both still living inside
       * the test's single physical transaction) and opens a fresh one for the cross-tenant Act
       * call. Two different tenant scopes cannot coexist in one physical transaction -
       * TenantScopeTransactionAspect's nesting guard refuses to redefine an already-set scope, and
       * the arrange step (seeding via the tenant-X path) already sets one. Rows committed here are
       * cleaned up by cleanupCommittedTenants() via cascading tenant delete.
       */
      private void commitArrangeAndStartFreshTransaction() {
        entityManager.flush();
        entityManager.clear();
        TestTransaction.flagForCommit();
        TestTransaction.end();
        TestTransaction.start();
      }

      private Endpoint createTenantEndpoint(String tenantId, String name) throws Exception {
        Endpoint endpointInput = createEndpoint();
        endpointInput.setName(name);
        endpointInput.setHostname(name.replaceAll("[^A-Za-z0-9\\-.]", ""));

        String createResponse =
            mvc.perform(
                    post("/api/tenants/" + tenantId + "/endpoints/agentless")
                        .content(asJsonString(endpointInput))
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .with(csrf()))
                .andExpect(status().is2xxSuccessful())
                .andReturn()
                .getResponse()
                .getContentAsString();

        String endpointId = JsonPath.read(createResponse, "$.asset_id");
        return endpointRepository.findByIdAndTenantId(endpointId, tenantId).orElseThrow();
      }

      @Test
      @DisplayName("Endpoint created in tenant X should NOT be readable from tenant Y")
      void given_endpointInTenantX_should_notBeReadableFromTenantY() throws Exception {
        // -------- Arrange --------
        Tenant tenantX =
            tenantHelper.createTenantWithCapabilities(
                "Tenant X", Set.of(Capability.MANAGE_ASSETS, Capability.ACCESS_ASSETS));
        Tenant tenantY =
            tenantHelper.createTenantWithCapabilities("Tenant Y", Set.of(Capability.ACCESS_ASSETS));

        Endpoint endpointX = createTenantEndpoint(tenantX.getId(), "Isolation Read Endpoint");
        committedTenantIds.add(tenantX.getId());
        committedTenantIds.add(tenantY.getId());
        commitArrangeAndStartFreshTransaction();

        // -------- Act --------
        int responseStatus =
            mvc.perform(
                    get("/api/tenants/" + tenantY.getId() + "/endpoints/" + endpointX.getId())
                        .accept(MediaType.APPLICATION_JSON)
                        .with(csrf()))
                .andReturn()
                .getResponse()
                .getStatus();

        // -------- Assert --------
        assertThat(responseStatus).isEqualTo(HttpStatus.NOT_FOUND.value());
      }

      @Test
      @DisplayName("Endpoint created in tenant X should be readable from tenant X")
      void given_endpointInTenantX_should_beReadableFromTenantX() throws Exception {
        // -------- Arrange --------
        Tenant tenantX =
            tenantHelper.createTenantWithCapabilities(
                "Tenant X", Set.of(Capability.MANAGE_ASSETS, Capability.ACCESS_ASSETS));
        Endpoint endpointX = createTenantEndpoint(tenantX.getId(), "Same Tenant Endpoint");

        // -------- Act --------
        String response =
            mvc.perform(
                    get("/api/tenants/" + tenantX.getId() + "/endpoints/" + endpointX.getId())
                        .accept(MediaType.APPLICATION_JSON)
                        .with(csrf()))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        // -------- Assert --------
        assertThatJson(response).node("asset_id").isEqualTo(endpointX.getId());
      }

      @Test
      @DisplayName("Endpoint search in tenant Y should NOT return endpoints from tenant X")
      void given_endpointInTenantX_should_notAppearInTenantYSearch() throws Exception {
        // -------- Arrange --------
        Tenant tenantX =
            tenantHelper.createTenantWithCapabilities(
                "Tenant X", Set.of(Capability.MANAGE_ASSETS, Capability.ACCESS_ASSETS));
        Tenant tenantY =
            tenantHelper.createTenantWithCapabilities("Tenant Y", Set.of(Capability.ACCESS_ASSETS));

        createTenantEndpoint(tenantX.getId(), "CrossTenantSearchEndpoint");
        committedTenantIds.add(tenantX.getId());
        committedTenantIds.add(tenantY.getId());
        commitArrangeAndStartFreshTransaction();

        SearchPaginationInput searchInput =
            PaginationFixture.simpleTextSearch("CrossTenantSearchEndpoint");

        // -------- Act --------
        String searchResponse =
            mvc.perform(
                    post("/api/tenants/" + tenantY.getId() + "/endpoints/search")
                        .content(asJsonString(searchInput))
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .with(csrf()))
                .andExpect(status().is2xxSuccessful())
                .andReturn()
                .getResponse()
                .getContentAsString();

        // -------- Assert --------
        assertEquals(Integer.valueOf(0), JsonPath.read(searchResponse, "$.totalElements"));
      }

      @Test
      @DisplayName("Endpoint created in tenant X should NOT be updatable from tenant Y")
      void given_endpointInTenantX_should_notBeUpdatableFromTenantY() throws Exception {
        // -------- Arrange --------
        Tenant tenantX =
            tenantHelper.createTenantWithCapabilities(
                "Tenant X", Set.of(Capability.MANAGE_ASSETS, Capability.ACCESS_ASSETS));
        Tenant tenantY =
            tenantHelper.createTenantWithCapabilities(
                "Tenant Y", Set.of(Capability.MANAGE_ASSETS, Capability.ACCESS_ASSETS));

        Endpoint endpointX = createTenantEndpoint(tenantX.getId(), "Update Isolation Endpoint");
        committedTenantIds.add(tenantX.getId());
        committedTenantIds.add(tenantY.getId());
        commitArrangeAndStartFreshTransaction();

        EndpointInput updateInput = createWindowsEndpointInput(List.of());
        updateInput.setName("Hijacked Endpoint");
        updateInput.setHostname("hijacked-endpoint");

        // -------- Act --------
        int responseStatus =
            mvc.perform(
                    put("/api/tenants/" + tenantY.getId() + "/endpoints/" + endpointX.getId())
                        .content(asJsonString(updateInput))
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .with(csrf()))
                .andReturn()
                .getResponse()
                .getStatus();

        // -------- Assert --------
        assertThat(responseStatus).isEqualTo(HttpStatus.NOT_FOUND.value());
      }
    }

    /**
     * asset_agent_jobs is v2-active: isolation for its DELETE endpoint now comes from {@code
     * TenantStatementInspector} (via the tenant selected by the request), not the removed v1
     * filter. Covers both routes per D29/I4 - the prefixed {@code /api/tenants/{id}/...} route and
     * the legacy {@code X-Tenant-Ids} header route - since {@code cleanupAssetAgentJob} carries a
     * bare {@code TxCtx}, resolved identically on either one.
     *
     * <p>The read tests cover the route contract end to end: a caller scoped to another tenant gets
     * nothing back from either read endpoint; their specifications also join {@code agents} and
     * {@code assets}, so they do not isolate a single table. The cross-tenant DELETE cases are the
     * refusal on {@code asset_agent_jobs} itself: the job is loaded by id with a left join on
     * {@code agents}, so the job row's own scope decides; the other tenant's job stays in place and
     * the own tenant's job is removed. {@code AssetAgentJobDeletionScopeTest} pins the same with
     * {@code asset_agent_jobs} as the only active table.
     */
    @Nested
    @DisplayName("Asset agent job isolation")
    @WithMockUser
    class AssetAgentJobIsolation {

      private final List<String> committedTenantIds = new ArrayList<>();
      private JdbcTemplate jdbc;

      @BeforeEach
      void setUpJdbc() {
        jdbc = new JdbcTemplate(dataSource);
      }

      @AfterEach
      void cleanupCommittedTenants() {
        if (!committedTenantIds.isEmpty()) {
          tenantHelper.deleteCommittedTenants(committedTenantIds.toArray(new String[0]));
          committedTenantIds.clear();
        }
      }

      /**
       * Persists an endpoint, an agent and one asset agent job under {@code tenantId}, committed.
       */
      private AssetAgentJob createTenantAssetAgentJob(String tenantId) {
        Endpoint endpoint = EndpointFixture.createEndpoint("Job Isolation Endpoint " + tenantId);
        endpoint.setTenant(new Tenant(tenantId));
        Agent agentX = createDefaultAgentService();
        agentX.setTenant(new Tenant(tenantId));
        AgentComposer.Composer agentComposerX = agentComposer.forAgent(agentX);
        endpointComposer.forEndpoint(endpoint).withAgent(agentComposerX).persist();

        AssetAgentJob job = new AssetAgentJob();
        job.setCommand("whoami");
        job.setAgent(agentComposerX.get());
        job.setTenant(new Tenant(tenantId));
        job.setCreatedAt(Instant.now());
        AssetAgentJob saved = assetAgentJobRepository.save(job);

        // Commits everything created so far and opens a fresh transaction for the cross-tenant
        // Act call (see EndpointCrudIsolation#commitArrangeAndStartFreshTransaction for why: two
        // different tenant scopes cannot coexist in one physical transaction).
        entityManager.flush();
        entityManager.clear();
        TestTransaction.flagForCommit();
        TestTransaction.end();
        TestTransaction.start();
        return saved;
      }

      /**
       * Ground truth via a raw {@link JdbcTemplate} on the {@link DataSource}, deliberately NOT
       * {@code entityManager.createNativeQuery}: with the table v2-active, a native query issued
       * through Hibernate's own session still goes through {@code TenantStatementInspector} (it
       * inspects every SQL statement Hibernate sends to the driver, regardless of JPQL, Criteria or
       * native origin), so it fails closed the same as any other unscoped access to the table in
       * the test's own transaction, which carries no {@code TxCtx} of its own - proving nothing
       * either way (see the {@code FindingApiTest} {@code [] == []} trap, and {@code
       * AssetGroupBackgroundIsolationTest}, whose seeding/ground-truth idiom this follows). A
       * connection obtained straight from the {@link DataSource} bypasses Hibernate's {@code
       * SessionFactory} entirely, so the inspector never sees it.
       */
      private boolean assetAgentJobRowStillExists(String assetAgentJobId) {
        Integer count =
            jdbc.queryForObject(
                "SELECT count(*) FROM asset_agent_jobs WHERE asset_agent_id = ?",
                Integer.class,
                assetAgentJobId);
        return count != null && count > 0;
      }

      @Test
      @DisplayName(
          "Asset agent job created in tenant X should NOT be deletable from tenant Y (prefixed"
              + " route)")
      void given_jobInTenantX_should_notBeDeletableFromTenantY_prefixedRoute() throws Exception {
        // -------- Arrange --------
        Tenant tenantX =
            tenantHelper.createTenantWithCapabilities(
                "Tenant X", Set.of(Capability.AGENT_RUNTIME_ACCESS));
        Tenant tenantY =
            tenantHelper.createTenantWithCapabilities(
                "Tenant Y", Set.of(Capability.AGENT_RUNTIME_ACCESS));
        committedTenantIds.add(tenantX.getId());
        committedTenantIds.add(tenantY.getId());
        AssetAgentJob jobX = createTenantAssetAgentJob(tenantX.getId());

        // -------- Act --------
        mvc.perform(
                delete("/api/tenants/" + tenantY.getId() + "/endpoints/jobs/" + jobX.getId())
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful());

        // -------- Assert --------
        assertThat(assetAgentJobRowStillExists(jobX.getId()))
            .as("a DELETE scoped to tenant Y must not remove tenant X's job")
            .isTrue();
      }

      @Test
      @DisplayName(
          "Asset agent job created in tenant X should be deletable from tenant X (prefixed route)")
      void given_jobInTenantX_should_beDeletableFromTenantX_prefixedRoute() throws Exception {
        // -------- Arrange --------
        Tenant tenantX =
            tenantHelper.createTenantWithCapabilities(
                "Tenant X", Set.of(Capability.AGENT_RUNTIME_ACCESS));
        committedTenantIds.add(tenantX.getId());
        AssetAgentJob jobX = createTenantAssetAgentJob(tenantX.getId());

        // -------- Act --------
        mvc.perform(
                delete("/api/tenants/" + tenantX.getId() + "/endpoints/jobs/" + jobX.getId())
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful());

        // -------- Assert --------
        assertThat(assetAgentJobRowStillExists(jobX.getId())).isFalse();
      }

      @Test
      @DisplayName(
          "Asset agent job created in tenant X should NOT be deletable from tenant Y (X-Tenant-Ids"
              + " header route)")
      void given_jobInTenantX_should_notBeDeletableFromTenantY_headerRoute() throws Exception {
        // -------- Arrange --------
        Tenant tenantX =
            tenantHelper.createTenantWithCapabilities(
                "Tenant X", Set.of(Capability.AGENT_RUNTIME_ACCESS));
        Tenant tenantY =
            tenantHelper.createTenantWithCapabilities(
                "Tenant Y", Set.of(Capability.AGENT_RUNTIME_ACCESS));
        committedTenantIds.add(tenantX.getId());
        committedTenantIds.add(tenantY.getId());
        AssetAgentJob jobX = createTenantAssetAgentJob(tenantX.getId());

        // -------- Act --------
        mvc.perform(
                delete(ENDPOINT_URI + "/jobs/" + jobX.getId())
                    .header("X-Tenant-Ids", tenantY.getId())
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful());

        // -------- Assert --------
        assertThat(assetAgentJobRowStillExists(jobX.getId()))
            .as("a DELETE scoped to tenant Y via X-Tenant-Ids must not remove tenant X's job")
            .isTrue();
      }

      /**
       * Seeds an endpoint, an agent carrying {@code externalReference} and one asset agent job
       * under {@code tenantId}, committed. Both read endpoints resolve jobs by joining the agent's
       * external reference, so the reference is what the request has to carry.
       */
      private void createTenantAssetAgentJob(String tenantId, String externalReference) {
        Endpoint endpoint = EndpointFixture.createEndpoint("Job Read Endpoint " + tenantId);
        endpoint.setTenant(new Tenant(tenantId));
        Agent agent = createDefaultAgentService();
        agent.setTenant(new Tenant(tenantId));
        agent.setExternalReference(externalReference);
        AgentComposer.Composer agentComposerX = agentComposer.forAgent(agent);
        endpointComposer.forEndpoint(endpoint).withAgent(agentComposerX).persist();

        AssetAgentJob job = new AssetAgentJob();
        job.setCommand("whoami");
        job.setAgent(agentComposerX.get());
        job.setTenant(new Tenant(tenantId));
        job.setCreatedAt(Instant.now());
        assetAgentJobRepository.save(job);

        entityManager.flush();
        entityManager.clear();
        TestTransaction.flagForCommit();
        TestTransaction.end();
        TestTransaction.start();
      }

      /**
       * Number of jobs the search endpoint returns. One call per test: the scope aspect refuses a
       * second, differently scoped request inside the same physical transaction.
       */
      private int jobsReturnedBySearch(String uri, String headerTenantId, String externalReference)
          throws Exception {
        EndpointRegisterInput input =
            createWindowsEndpointRegisterInput(List.of(), externalReference);
        MockHttpServletRequestBuilder request =
            post(uri)
                .content(asJsonString(input))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .with(csrf());
        if (headerTenantId != null) {
          request = request.header("X-Tenant-Ids", headerTenantId);
        }
        String response =
            mvc.perform(request)
                .andExpect(status().is2xxSuccessful())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return JsonPath.<Integer>read(response, "$.length()");
      }

      /**
       * Number of jobs the deprecated by-reference endpoint returns. One call per test, as above.
       */
      private int jobsReturnedByReference(String uri, String headerTenantId) throws Exception {
        MockHttpServletRequestBuilder request =
            get(uri).accept(MediaType.APPLICATION_JSON).with(csrf());
        if (headerTenantId != null) {
          request = request.header("X-Tenant-Ids", headerTenantId);
        }
        String response =
            mvc.perform(request)
                .andExpect(status().is2xxSuccessful())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return JsonPath.<Integer>read(response, "$.length()");
      }

      /** Two tenants with the runtime capability, both cleaned up after the test. */
      private Tenant[] twoTenants() throws Exception {
        Tenant tenantX =
            tenantHelper.createTenantWithCapabilities(
                "Tenant X", Set.of(Capability.AGENT_RUNTIME_ACCESS));
        Tenant tenantY =
            tenantHelper.createTenantWithCapabilities(
                "Tenant Y", Set.of(Capability.AGENT_RUNTIME_ACCESS));
        committedTenantIds.add(tenantX.getId());
        committedTenantIds.add(tenantY.getId());
        return new Tenant[] {tenantX, tenantY};
      }

      @Test
      @DisplayName(
          "Job search scoped to tenant X should return tenant X's own job (prefixed route)")
      void given_jobInTenantX_should_beReadableFromTenantX_searchPrefixedRoute() throws Exception {
        // -------- Arrange --------
        Tenant[] tenants = twoTenants();
        String reference = "read-search-prefixed-own-" + UUID.randomUUID();
        createTenantAssetAgentJob(tenants[0].getId(), reference);

        // -------- Act --------
        int jobs =
            jobsReturnedBySearch(
                "/api/tenants/" + tenants[0].getId() + "/endpoints/jobs", null, reference);

        // -------- Assert --------
        assertThat(jobs)
            .as("tenant X must see its own job, otherwise the cross-tenant test proves nothing")
            .isEqualTo(1);
      }

      @Test
      @DisplayName(
          "Job search scoped to tenant Y should not return tenant X's job (prefixed route)")
      void given_jobInTenantX_should_notBeReadableFromTenantY_searchPrefixedRoute()
          throws Exception {
        // -------- Arrange --------
        Tenant[] tenants = twoTenants();
        String reference = "read-search-prefixed-cross-" + UUID.randomUUID();
        createTenantAssetAgentJob(tenants[0].getId(), reference);

        // -------- Act --------
        int jobs =
            jobsReturnedBySearch(
                "/api/tenants/" + tenants[1].getId() + "/endpoints/jobs", null, reference);

        // -------- Assert --------
        assertThat(jobs).as("a search scoped to tenant Y must not return tenant X's job").isZero();
      }

      @Test
      @DisplayName(
          "Job search scoped to tenant X should return tenant X's own job (X-Tenant-Ids header"
              + " route)")
      void given_jobInTenantX_should_beReadableFromTenantX_searchHeaderRoute() throws Exception {
        // -------- Arrange --------
        Tenant[] tenants = twoTenants();
        String reference = "read-search-header-own-" + UUID.randomUUID();
        createTenantAssetAgentJob(tenants[0].getId(), reference);

        // -------- Act --------
        int jobs = jobsReturnedBySearch(ENDPOINT_URI + "/jobs", tenants[0].getId(), reference);

        // -------- Assert --------
        assertThat(jobs).as("tenant X must see its own job on the header route too").isEqualTo(1);
      }

      @Test
      @DisplayName(
          "Job search scoped to tenant Y should not return tenant X's job (X-Tenant-Ids header"
              + " route)")
      void given_jobInTenantX_should_notBeReadableFromTenantY_searchHeaderRoute() throws Exception {
        // -------- Arrange --------
        Tenant[] tenants = twoTenants();
        String reference = "read-search-header-cross-" + UUID.randomUUID();
        createTenantAssetAgentJob(tenants[0].getId(), reference);

        // -------- Act --------
        int jobs = jobsReturnedBySearch(ENDPOINT_URI + "/jobs", tenants[1].getId(), reference);

        // -------- Assert --------
        assertThat(jobs)
            .as("a search scoped to tenant Y via X-Tenant-Ids must not return tenant X's job")
            .isZero();
      }

      @Test
      @DisplayName(
          "Deprecated job read scoped to tenant X should return tenant X's own job (prefixed"
              + " route)")
      void given_jobInTenantX_should_beReadableFromTenantX_byReferencePrefixedRoute()
          throws Exception {
        // -------- Arrange --------
        Tenant[] tenants = twoTenants();
        String reference = "read-byref-prefixed-own-" + UUID.randomUUID();
        createTenantAssetAgentJob(tenants[0].getId(), reference);

        // -------- Act --------
        int jobs =
            jobsReturnedByReference(
                "/api/tenants/" + tenants[0].getId() + "/endpoints/jobs/" + reference, null);

        // -------- Assert --------
        assertThat(jobs).as("tenant X must see its own job on the deprecated route").isEqualTo(1);
      }

      @Test
      @DisplayName(
          "Deprecated job read scoped to tenant Y should not return tenant X's job (prefixed"
              + " route)")
      void given_jobInTenantX_should_notBeReadableFromTenantY_byReferencePrefixedRoute()
          throws Exception {
        // -------- Arrange --------
        Tenant[] tenants = twoTenants();
        String reference = "read-byref-prefixed-cross-" + UUID.randomUUID();
        createTenantAssetAgentJob(tenants[0].getId(), reference);

        // -------- Act --------
        int jobs =
            jobsReturnedByReference(
                "/api/tenants/" + tenants[1].getId() + "/endpoints/jobs/" + reference, null);

        // -------- Assert --------
        assertThat(jobs)
            .as("the deprecated route scoped to tenant Y must not return tenant X's job")
            .isZero();
      }

      @Test
      @DisplayName(
          "Deprecated job read scoped to tenant X should return tenant X's own job (X-Tenant-Ids"
              + " header route)")
      void given_jobInTenantX_should_beReadableFromTenantX_byReferenceHeaderRoute()
          throws Exception {
        // -------- Arrange --------
        Tenant[] tenants = twoTenants();
        String reference = "read-byref-header-own-" + UUID.randomUUID();
        createTenantAssetAgentJob(tenants[0].getId(), reference);

        // -------- Act --------
        int jobs = jobsReturnedByReference(ENDPOINT_URI + "/jobs/" + reference, tenants[0].getId());

        // -------- Assert --------
        assertThat(jobs)
            .as("tenant X must see its own job on the deprecated header route")
            .isEqualTo(1);
      }

      @Test
      @DisplayName(
          "Deprecated job read scoped to tenant Y should not return tenant X's job (X-Tenant-Ids"
              + " header route)")
      void given_jobInTenantX_should_notBeReadableFromTenantY_byReferenceHeaderRoute()
          throws Exception {
        // -------- Arrange --------
        Tenant[] tenants = twoTenants();
        String reference = "read-byref-header-cross-" + UUID.randomUUID();
        createTenantAssetAgentJob(tenants[0].getId(), reference);

        // -------- Act --------
        int jobs = jobsReturnedByReference(ENDPOINT_URI + "/jobs/" + reference, tenants[1].getId());

        // -------- Assert --------
        assertThat(jobs)
            .as("the deprecated header route scoped to tenant Y must not return tenant X's job")
            .isZero();
      }

      @Test
      @DisplayName(
          "Asset agent job created in tenant X should be deletable from tenant X (X-Tenant-Ids"
              + " header route)")
      void given_jobInTenantX_should_beDeletableFromTenantX_headerRoute() throws Exception {
        // -------- Arrange --------
        Tenant tenantX =
            tenantHelper.createTenantWithCapabilities(
                "Tenant X", Set.of(Capability.AGENT_RUNTIME_ACCESS));
        committedTenantIds.add(tenantX.getId());
        AssetAgentJob jobX = createTenantAssetAgentJob(tenantX.getId());

        // -------- Act --------
        mvc.perform(
                delete(ENDPOINT_URI + "/jobs/" + jobX.getId())
                    .header("X-Tenant-Ids", tenantX.getId())
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful());

        // -------- Assert --------
        assertThat(assetAgentJobRowStillExists(jobX.getId())).isFalse();
      }

      @Test
      @DisplayName(
          "Asset agent job created in tenant X should be deletable by a caller who also belongs to"
              + " tenant Y and holds the right in every tenant it belongs to (no selector, plain"
              + " TxCtx)")
      void given_callerInTenantXAndY_should_beAbleToDeleteJobInTenantX_noSelector()
          throws Exception {
        // -------- Arrange --------
        Tenant[] tenants = twoTenants();
        // With no selector the scope is every membership, the default tenant included (see
        // setup()), and the caller must hold the right in each tenant of its scope.
        tenantHelper.grantCapabilitiesInTenant(
            Tenant.DEFAULT_TENANT_UUID, Set.of(Capability.AGENT_RUNTIME_ACCESS));
        AssetAgentJob jobX = createTenantAssetAgentJob(tenants[0].getId());

        // -------- Act --------
        // No path tenant, no X-Tenant-Ids header: the caller's scope is its whole membership set
        // (tenant X and tenant Y), so this must succeed rather than 400 (a plain TxCtx has no
        // @RequireTenantSelector to demand a single tenant on a multi-tenant caller).
        mvc.perform(delete(ENDPOINT_URI + "/jobs/" + jobX.getId()).with(csrf()))
            .andExpect(status().is2xxSuccessful());

        // -------- Assert --------
        assertThat(assetAgentJobRowStillExists(jobX.getId())).isFalse();
      }
    }

    @Nested
    class AgentExecutorJoin {

      @Test
      @DisplayName(
          "Given same executor type in two tenants, endpoint API should return agent without duplicates")
      void givenSameExecutorInTwoTenants_endpointShouldReturnAgentWithoutDuplicates()
          throws Exception {
        // -- Arrange --
        ExecutorComposer.Composer executorComposerA =
            executorComposer.forExecutor(executorFixture.getDefaultExecutor());
        Executor executorA = executorComposerA.get();

        Endpoint endpointA = EndpointFixture.createEndpoint("Endpoint-TenantA");
        AgentComposer.Composer agentComposerA =
            agentComposer.forAgent(createDefaultAgentService()).withExecutor(executorComposerA);
        EndpointComposer.Composer endpointComposerA =
            endpointComposer.forEndpoint(endpointA).withAgent(agentComposerA);
        endpointComposerA.persist();

        // Flush and clear to avoid "Tenant is immutable" when creating tenant B
        entityManager.flush();
        entityManager.clear();

        // Create tenant B with the same executor ID to reproduce the cross-tenant join bug
        Tenant tenantB = tenantHelper.createTenantWithCurrentUser("TenantB-CompositeKey");

        Executor executorB = executorFixture.createDefaultExecutor("OpenAEV-B");
        executorB.setId(executorA.getId());
        executorB.setTenantId(tenantB.getId());
        executorComposer.forExecutor(executorB).persist().get();
        entityManager.flush();
        entityManager.clear();

        // -- Act --
        String response =
            mvc.perform(
                    get(ENDPOINT_URI + "/" + endpointA.getId())
                        .accept(MediaType.APPLICATION_JSON)
                        .with(csrf()))
                .andExpect(status().is2xxSuccessful())
                .andReturn()
                .getResponse()
                .getContentAsString();

        // -- Assert --
        assertThatJson(response)
            .inPath("$.asset_agents")
            .isArray()
            .as(
                "Endpoint should have exactly 1 agent — not duplicated by cross-tenant executor join")
            .hasSize(1);

        assertThatJson(response)
            .inPath("$.asset_agents[0].agent_executor.executor_id")
            .asString()
            .as("Returned agent_id should match tenant A's agent and not a cross-tenant agent")
            .isEqualTo(executorA.getId());
      }
    }
  }

  @Nested
  @DisplayName("Agent jobs")
  @WithMockUser(isAdmin = true)
  class AgentJobs {

    @Test
    @DisplayName("Given endpoint register input, should return endpoint jobs from service")
    void given_endpointRegisterInput_should_returnEndpointJobsFromService() throws Exception {
      // -- PREPARE --
      EndpointRegisterInput input = createWindowsEndpointRegisterInput(List.of(), "jobs-ext-ref");
      input.setExecutedByUser("jobs-user");
      input.setService(true);
      input.setElevated(false);

      Agent agent = new Agent();
      agent.setId("agent-1");

      AssetAgentJob assetAgentJob = new AssetAgentJob();
      assetAgentJob.setId("job-1");
      assetAgentJob.setCommand("whoami");
      assetAgentJob.setAgent(agent);

      Mockito.doReturn(List.of(assetAgentJob))
          .when(endpointService)
          .getEndpointJobs(Mockito.any(EndpointRegisterInput.class));

      // -- EXECUTE --
      mvc.perform(
              post(ENDPOINT_URI + "/jobs")
                  .content(asJsonString(input))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful())
          .andExpect(jsonPath("$[0].asset_agent_id").value("job-1"))
          .andExpect(jsonPath("$[0].asset_agent_command").value("whoami"));

      // -- ASSERT --
      Mockito.verify(endpointService).getEndpointJobs(Mockito.any(EndpointRegisterInput.class));
    }

    @Test
    @DisplayName("Given existing asset agent job id, should trace retrieval and delete job")
    void given_existingAssetAgentJobId_should_traceRetrievalAndDeleteJob() throws Exception {
      // -- PREPARE --
      String assetAgentJobId = "job-to-clean";
      AssetAgentJob assetAgentJob = new AssetAgentJob();
      assetAgentJob.setId(assetAgentJobId);
      assetAgentJob.setCommand("command");

      Mockito.doReturn(java.util.Optional.of(assetAgentJob))
          .when(assetAgentJobRepository)
          .findById(assetAgentJobId);

      // -- EXECUTE --
      mvc.perform(delete(ENDPOINT_URI + "/jobs/" + assetAgentJobId).with(csrf()))
          .andExpect(status().is2xxSuccessful());

      // -- ASSERT --
      Mockito.verify(assetAgentJobRepository).findById(assetAgentJobId);
      Mockito.verify(injectStatusService).addJobRetrievalTraces(assetAgentJob);
      Mockito.verify(assetAgentJobRepository).deleteById(assetAgentJobId);
    }

    @Test
    @DisplayName(
        "Given unknown asset agent job id, should not trace retrieval and should not delete")
    void given_unknownAssetAgentJobId_should_notTraceRetrievalAndShouldNotDelete()
        throws Exception {
      // -- PREPARE --
      String assetAgentJobId = "job-missing";
      Mockito.doReturn(java.util.Optional.empty())
          .when(assetAgentJobRepository)
          .findById(assetAgentJobId);

      // -- EXECUTE --
      mvc.perform(delete(ENDPOINT_URI + "/jobs/" + assetAgentJobId).with(csrf()))
          .andExpect(status().is2xxSuccessful());

      // -- ASSERT --
      Mockito.verify(assetAgentJobRepository).findById(assetAgentJobId);
      Mockito.verify(injectStatusService, Mockito.never())
          .addJobRetrievalTraces(Mockito.any(AssetAgentJob.class));
      Mockito.verify(assetAgentJobRepository, Mockito.never()).deleteById(assetAgentJobId);
    }
  }

  @Nested
  @DisplayName("POST /api/assets/search - marking filters and text search")
  @WithMockUser(isAdmin = true)
  class MarkingFilters {

    private MarkingDefinition persistDefaultTenantMarking() {
      MarkingDefinition marking =
          persistMarking(MarkingDefinitionFixture.createDefaultMarkingDefinition());
      clearCaller(marking);
      return marking;
    }

    private MarkingDefinition persistMarking(MarkingDefinition marking) {
      return markingDefinitionComposer
          .forMarkingDefinition(marking)
          .withTenantId(Tenant.DEFAULT_TENANT_UUID)
          .persist()
          .get();
    }

    /** The caller sees a marked asset only through a group holding its marking. */
    private void clearCaller(MarkingDefinition marking) {
      Group group = TenantGroupFixture.getGroup("marking-filters-" + UUID.randomUUID());
      group.setMarkings(new HashSet<>(Set.of(marking)));
      group.setUsers(new ArrayList<>(List.of(testUserHolder.get())));
      tenantGroupComposer.forGroup(group).persist();
      // The clearance is read through raw JDBC: the rows must be flushed to be seen.
      entityManager.flush();
      markingClearanceCacheManager.evictForUser(testUserHolder.get().getId());
    }

    private Endpoint persistEndpointMarkedWith(String name, MarkingDefinition marking) {
      Endpoint endpoint = createEndpoint(name);
      endpoint.setMarkingIds(new String[] {marking.getId()});
      return endpointRepository.save(endpoint);
    }

    private String performAssetSearch(String uri, SearchPaginationInput input) throws Exception {
      return mvc.perform(
              post(uri)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input))
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isOk())
          .andReturn()
          .getResponse()
          .getContentAsString();
    }

    @Test
    @DisplayName("given_eqOperator_should_returnOnlyAssetsCarryingThatMarking")
    void given_eqOperator_should_returnOnlyAssetsCarryingThatMarking() throws Exception {
      // Arrange
      MarkingDefinition marking = persistDefaultTenantMarking();
      Endpoint marked = persistEndpointMarkedWith("MarkingEqMarked", marking);
      Endpoint unmarked = createEndpoint("MarkingEqUnmarked");
      endpointRepository.save(unmarked);

      SearchPaginationInput input =
          PaginationFixture.simpleSearchWithOrOperator(
              "asset_markings", marking.getId(), Filters.FilterOperator.eq);

      // Act
      String response = performAssetSearch(ASSET_URI + "/search", input);

      // Assert
      List<String> ids = JsonPath.read(response, "$.content[*].asset_id");
      assertThat(ids).contains(marked.getId()).doesNotContain(unmarked.getId());
    }

    @Test
    @DisplayName("given_notEqOperator_should_excludeAssetsCarryingThatMarking")
    void given_notEqOperator_should_excludeAssetsCarryingThatMarking() throws Exception {
      // Arrange
      MarkingDefinition marking = persistDefaultTenantMarking();
      Endpoint marked = persistEndpointMarkedWith("MarkingNotEqMarked", marking);
      Endpoint unmarked = createEndpoint("MarkingNotEqUnmarked");
      endpointRepository.save(unmarked);

      SearchPaginationInput input =
          PaginationFixture.simpleSearchWithOrOperator(
              "asset_markings", marking.getId(), Filters.FilterOperator.not_eq);

      // Act
      String response = performAssetSearch(ASSET_URI + "/search", input);

      // Assert
      List<String> ids = JsonPath.read(response, "$.content[*].asset_id");
      assertThat(ids).contains(unmarked.getId()).doesNotContain(marked.getId());
    }

    @Test
    @DisplayName("given_emptyOperator_should_returnOnlyUnmarkedAssets")
    void given_emptyOperator_should_returnOnlyUnmarkedAssets() throws Exception {
      // Arrange
      MarkingDefinition marking = persistDefaultTenantMarking();
      Endpoint marked = persistEndpointMarkedWith("MarkingEmptyMarked", marking);
      Endpoint unmarked = createEndpoint("MarkingEmptyUnmarked");
      endpointRepository.save(unmarked);

      SearchPaginationInput input =
          PaginationFixture.simpleSearchWithOrOperator(
              "asset_markings", null, Filters.FilterOperator.empty);

      // Act
      String response = performAssetSearch(ASSET_URI + "/search", input);

      // Assert
      List<String> ids = JsonPath.read(response, "$.content[*].asset_id");
      assertThat(ids).contains(unmarked.getId()).doesNotContain(marked.getId());
    }

    @Test
    @DisplayName("given_notEmptyOperator_should_returnOnlyMarkedAssets")
    void given_notEmptyOperator_should_returnOnlyMarkedAssets() throws Exception {
      // Arrange
      MarkingDefinition marking = persistDefaultTenantMarking();
      Endpoint marked = persistEndpointMarkedWith("MarkingNotEmptyMarked", marking);
      Endpoint unmarked = createEndpoint("MarkingNotEmptyUnmarked");
      endpointRepository.save(unmarked);

      SearchPaginationInput input =
          PaginationFixture.simpleSearchWithOrOperator(
              "asset_markings", null, Filters.FilterOperator.not_empty);

      // Act
      String response = performAssetSearch(ASSET_URI + "/search", input);

      // Assert
      List<String> ids = JsonPath.read(response, "$.content[*].asset_id");
      assertThat(ids).contains(marked.getId()).doesNotContain(unmarked.getId());
    }

    // %s is a unique marking type, so no other marking of the database matches the search.
    @ParameterizedTest(name = "definition {0}, search {1}")
    @CsvSource({
      "LOW, %s",
      "LOW, %s:low",
      // A definition that already carries its type is displayed as is (TLP:RED).
      "%s:RED, %s:red"
    })
    @DisplayName("given_textInMarkingLabel_should_returnAssetsCarryingThatMarking")
    void given_textInMarkingLabel_should_returnAssetsCarryingThatMarking(
        String definitionTemplate, String searchTemplate) throws Exception {
      // Arrange
      String type = MarkingDefinitionFixture.uniqueSearchToken();
      MarkingDefinition marking =
          persistMarking(
              MarkingDefinitionFixture.createMarkingDefinition(
                  type,
                  definitionTemplate.formatted(type),
                  MarkingDefinitionFixture.DEFAULT_ORDER,
                  MarkingDefinitionFixture.DEFAULT_COLOR));
      clearCaller(marking);
      Endpoint marked = persistEndpointMarkedWith("MarkingLabelMarked", marking);
      Endpoint unmarked = endpointRepository.save(createEndpoint("MarkingLabelUnmarked"));

      // Act
      String response =
          performAssetSearch(
              ASSET_URI + "/search",
              PaginationFixture.simpleTextSearch(
                  searchTemplate.formatted(type).toLowerCase(Locale.ROOT)));

      // Assert
      List<String> ids = JsonPath.read(response, "$.content[*].asset_id");
      assertThat(ids).containsExactly(marked.getId()).doesNotContain(unmarked.getId());
    }

    @Test
    @DisplayName("given_definitionCarryingItsType_should_notMatchTheTypeTwice")
    void given_definitionCarryingItsType_should_notMatchTheTypeTwice() throws Exception {
      // Arrange
      // Displayed as TYPE:RED: TYPE:TYPE is not in its label.
      String type = MarkingDefinitionFixture.uniqueSearchToken();
      MarkingDefinition marking =
          persistMarking(
              MarkingDefinitionFixture.createMarkingDefinition(
                  type,
                  type + ":RED",
                  MarkingDefinitionFixture.DEFAULT_ORDER,
                  MarkingDefinitionFixture.DEFAULT_COLOR));
      clearCaller(marking);
      persistEndpointMarkedWith("MarkingLabelTypeTwice", marking);

      // Act
      String response =
          performAssetSearch(
              ASSET_URI + "/search", PaginationFixture.simpleTextSearch(type + ":" + type));

      // Assert
      List<String> ids = JsonPath.read(response, "$.content[*].asset_id");
      assertThat(ids).isEmpty();
    }

    @Test
    @DisplayName("given_markingAboveCallerClearance_should_notMatchItsLabel")
    void given_markingAboveCallerClearance_should_notMatchItsLabel() throws Exception {
      // Arrange
      // Not cleared: the label of a marking the caller does not hold must not reveal its assets.
      MarkingDefinition marking =
          persistMarking(
              MarkingDefinitionFixture.createMarkingDefinition(
                  MarkingDefinitionFixture.uniqueSearchToken(),
                  "LOW",
                  MarkingDefinitionFixture.DEFAULT_ORDER,
                  MarkingDefinitionFixture.DEFAULT_COLOR));
      persistEndpointMarkedWith("MarkingLabelNotCleared", marking);

      // Act
      String response =
          performAssetSearch(
              ASSET_URI + "/search", PaginationFixture.simpleTextSearch(marking.getType()));

      // Assert
      List<String> ids = JsonPath.read(response, "$.content[*].asset_id");
      assertThat(ids).isEmpty();
    }

    @Test
    @DisplayName("given_bulkSelectionByMarkingLabel_should_deleteTheListedAssetsOnly")
    void given_bulkSelectionByMarkingLabel_should_deleteTheListedAssetsOnly() throws Exception {
      // Arrange
      MarkingDefinition marking =
          persistMarking(
              MarkingDefinitionFixture.createMarkingDefinition(
                  MarkingDefinitionFixture.uniqueSearchToken(),
                  "LOW",
                  MarkingDefinitionFixture.DEFAULT_ORDER,
                  MarkingDefinitionFixture.DEFAULT_COLOR));
      clearCaller(marking);
      Endpoint marked = persistEndpointMarkedWith("MarkingLabelBulkMarked", marking);
      Endpoint unmarked = endpointRepository.save(createEndpoint("MarkingLabelBulkUnmarked"));
      AssetBulkProcessingInput input = new AssetBulkProcessingInput();
      input.setSearchPaginationInput(PaginationFixture.simpleTextSearch(marking.getType()));

      // Act
      mvc.perform(
              delete(ASSET_URI)
                  .content(asJsonString(input))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful());
      entityManager.flush();
      entityManager.clear();

      // Assert
      assertThat(endpointRepository.findById(marked.getId())).isEmpty();
      assertThat(endpointRepository.findById(unmarked.getId())).isPresent();
    }
  }

  @Nested
  @DisplayName("POST /api/endpoints/search - end of life filter and sort")
  @WithMockUser(isAdmin = true)
  class EndOfLifeFilter {

    private static final String PREFIX = "eol-filter-";

    private Endpoint persistEndpoint(String name, boolean endOfLife) {
      Endpoint endpoint = createEndpoint(PREFIX + name);
      endpoint.setEoL(endOfLife);
      return endpointRepository.save(endpoint);
    }

    private Filters.FilterGroup eolFilter(String value) {
      Filters.Filter filter = new Filters.Filter();
      filter.setKey("endpoint_is_eol");
      filter.setOperator(Filters.FilterOperator.eq);
      filter.setMode(Filters.FilterMode.or);
      filter.setValues(new ArrayList<>(List.of(value)));
      Filters.FilterGroup group = new Filters.FilterGroup();
      group.setMode(Filters.FilterMode.and);
      group.setFilters(new ArrayList<>(List.of(filter)));
      return group;
    }

    private String search(SearchPaginationInput input) throws Exception {
      return mvc.perform(
              post(ENDPOINT_URI + "/search")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input))
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isOk())
          .andReturn()
          .getResponse()
          .getContentAsString();
    }

    @Test
    @DisplayName("given_eqTrue_should_returnOnlyEndOfLifeEndpointsAndTheirTotal")
    void given_eqTrue_should_returnOnlyEndOfLifeEndpointsAndTheirTotal() throws Exception {
      // Arrange
      Endpoint eol = persistEndpoint("eol", true);
      Endpoint supported = persistEndpoint("supported", false);

      SearchPaginationInput input =
          PaginationFixture.getDefault()
              .size(100)
              .textSearch(PREFIX)
              .filterGroup(eolFilter("true"))
              .build();

      // Act
      String response = search(input);

      // Assert
      List<String> ids = JsonPath.read(response, "$.content[*].asset_id");
      assertThat(ids).containsExactly(eol.getId()).doesNotContain(supported.getId());
      assertThat(((Number) JsonPath.read(response, "$.totalElements")).intValue()).isEqualTo(1);
    }

    @Test
    @DisplayName("given_eqFalse_should_returnOnlySupportedEndpoints")
    void given_eqFalse_should_returnOnlySupportedEndpoints() throws Exception {
      // Arrange
      Endpoint eol = persistEndpoint("eol", true);
      Endpoint supported = persistEndpoint("supported", false);

      SearchPaginationInput input =
          PaginationFixture.getDefault()
              .size(100)
              .textSearch(PREFIX)
              .filterGroup(eolFilter("false"))
              .build();

      // Act
      String response = search(input);

      // Assert
      List<String> ids = JsonPath.read(response, "$.content[*].asset_id");
      assertThat(ids).containsExactly(supported.getId()).doesNotContain(eol.getId());
      assertThat(((Number) JsonPath.read(response, "$.totalElements")).intValue()).isEqualTo(1);
    }

    @Test
    @DisplayName("given_sortOnEndOfLife_should_orderEndOfLifeEndpointsLast")
    void given_sortOnEndOfLife_should_orderEndOfLifeEndpointsLast() throws Exception {
      // Arrange
      Endpoint eol = persistEndpoint("eol", true);
      Endpoint supported = persistEndpoint("supported", false);

      SearchPaginationInput input =
          PaginationFixture.getDefault()
              .size(100)
              .textSearch(PREFIX)
              .sorts(
                  List.of(
                      io.openaev.utils.pagination.SortField.builder()
                          .property("endpoint_is_eol")
                          .direction("asc")
                          .build()))
              .build();

      // Act
      String response = search(input);

      // Assert
      List<String> ids = JsonPath.read(response, "$.content[*].asset_id");
      assertThat(ids).containsExactly(supported.getId(), eol.getId());
    }

    @Test
    @DisplayName("given_unknownFilterKey_should_stillAnswerBadRequest")
    void given_unknownFilterKey_should_stillAnswerBadRequest() throws Exception {
      SearchPaginationInput input =
          PaginationFixture.simpleSearchWithAndOperator(
              "endpoint_not_a_field", "true", Filters.FilterOperator.eq);

      mvc.perform(
              post(ENDPOINT_URI + "/search")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input))
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isBadRequest());
    }
  }

  @Nested
  @DisplayName("POST /api/endpoints/search - empty / not_empty on a Boolean column")
  @WithMockUser(isAdmin = true)
  class BooleanEmptyFilter {

    private static final String PREFIX = "internet-facing-empty-";

    private Endpoint persistEndpoint(String name, Boolean internetFacing) {
      Endpoint endpoint = createEndpoint(PREFIX + name);
      endpoint.setInternetFacing(internetFacing);
      return endpointRepository.save(endpoint);
    }

    private SearchPaginationInput input(Filters.FilterOperator operator) {
      Filters.Filter filter = new Filters.Filter();
      filter.setKey("asset_internet_facing");
      filter.setOperator(operator);
      filter.setMode(Filters.FilterMode.or);
      filter.setValues(new ArrayList<>());
      Filters.FilterGroup filterGroup = new Filters.FilterGroup();
      filterGroup.setMode(Filters.FilterMode.and);
      filterGroup.setFilters(new ArrayList<>(List.of(filter)));
      return PaginationFixture.getDefault()
          .size(100)
          .textSearch(PREFIX)
          .filterGroup(filterGroup)
          .build();
    }

    private String search(SearchPaginationInput input) throws Exception {
      return mvc.perform(
              post(ENDPOINT_URI + "/search")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input))
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isOk())
          .andReturn()
          .getResponse()
          .getContentAsString();
    }

    @Test
    @DisplayName("given_emptyOperator_should_returnOnlyEndpointsWithANullValueAndTheirTotal")
    void given_emptyOperator_should_returnOnlyEndpointsWithANullValueAndTheirTotal()
        throws Exception {
      // Arrange
      Endpoint unset = persistEndpoint("unset", null);
      Endpoint exposed = persistEndpoint("exposed", true);
      Endpoint internal = persistEndpoint("internal", false);

      // Act
      String response = search(input(Filters.FilterOperator.empty));

      // Assert
      List<String> ids = JsonPath.read(response, "$.content[*].asset_id");
      assertThat(ids)
          .containsExactly(unset.getId())
          .doesNotContain(exposed.getId(), internal.getId());
      assertThat(((Number) JsonPath.read(response, "$.totalElements")).intValue()).isEqualTo(1);
    }

    @Test
    @DisplayName("given_notEmptyOperator_should_returnEndpointsWithTrueOrFalse")
    void given_notEmptyOperator_should_returnEndpointsWithTrueOrFalse() throws Exception {
      // Arrange
      Endpoint unset = persistEndpoint("unset", null);
      Endpoint exposed = persistEndpoint("exposed", true);
      Endpoint internal = persistEndpoint("internal", false);

      // Act
      String response = search(input(Filters.FilterOperator.not_empty));

      // Assert
      List<String> ids = JsonPath.read(response, "$.content[*].asset_id");
      assertThat(ids)
          .containsExactlyInAnyOrder(exposed.getId(), internal.getId())
          .doesNotContain(unset.getId());
      assertThat(((Number) JsonPath.read(response, "$.totalElements")).intValue()).isEqualTo(2);
    }
  }

  @Nested
  @DisplayName("DELETE /api/assets - bulk delete")
  class BulkDeleteAssets {

    private Endpoint createPersistedEndpoint(String name, String hostname, String ip) {
      return endpointComposer
          .forEndpoint(
              EndpointFixture.createEndpoint(
                  name,
                  Endpoint.PLATFORM_TYPE.Windows,
                  Endpoint.PLATFORM_ARCH.x86_64,
                  hostname,
                  new String[] {ip}))
          .persist()
          .get();
    }

    @Test
    @DisplayName("Given explicit asset ids, should delete only those assets")
    @WithMockUser(isAdmin = true)
    void given_explicitAssetIds_should_deleteOnlyThoseAssets() throws Exception {
      // -- PREPARE --
      Endpoint toDelete1 = createPersistedEndpoint("bulk-delete-1", "bulk-host-01", "10.1.0.1");
      Endpoint toDelete2 = createPersistedEndpoint("bulk-delete-2", "bulk-host-02", "10.1.0.2");
      Endpoint toKeep = createPersistedEndpoint("bulk-keep", "bulk-host-03", "10.1.0.3");

      AssetBulkProcessingInput input = new AssetBulkProcessingInput();
      input.setAssetIdsToProcess(List.of(toDelete1.getId(), toDelete2.getId()));

      // -- EXECUTE --
      String response =
          mvc.perform(
                  delete(ASSET_URI)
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
      JSONArray deletedIds = new JSONArray(response);
      assertEquals(2, deletedIds.length());
      assertThat(endpointRepository.findById(toDelete1.getId())).isEmpty();
      assertThat(endpointRepository.findById(toDelete2.getId())).isEmpty();
      assertThat(endpointRepository.findById(toKeep.getId())).isPresent();
    }

    @Test
    @DisplayName(
        "Given a search input with ignored ids, should delete matching assets except the ignored ones")
    @WithMockUser(isAdmin = true)
    void given_searchInputWithIgnoredIds_should_deleteMatchingAssetsExceptIgnored()
        throws Exception {
      // -- PREPARE --
      Endpoint toDelete = createPersistedEndpoint("bulkwipe-one", "bulk-host-04", "10.1.0.4");
      Endpoint toIgnore = createPersistedEndpoint("bulkwipe-two", "bulk-host-05", "10.1.0.5");
      Endpoint unrelated = createPersistedEndpoint("unrelated", "bulk-host-06", "10.1.0.6");

      AssetBulkProcessingInput input = new AssetBulkProcessingInput();
      input.setSearchPaginationInput(PaginationFixture.simpleTextSearch("bulkwipe"));
      input.setAssetIdsToIgnore(List.of(toIgnore.getId()));

      // -- EXECUTE --
      mvc.perform(
              delete(ASSET_URI)
                  .content(asJsonString(input))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful());

      entityManager.flush();
      entityManager.clear();

      // -- ASSERT --
      assertThat(endpointRepository.findById(toDelete.getId())).isEmpty();
      assertThat(endpointRepository.findById(toIgnore.getId())).isPresent();
      assertThat(endpointRepository.findById(unrelated.getId())).isPresent();
    }

    @Test
    @DisplayName("Given both explicit ids and a search input, should return a bad request")
    @WithMockUser(isAdmin = true)
    void given_bothIdsAndSearchInput_should_returnBadRequest() throws Exception {
      // -- PREPARE --
      AssetBulkProcessingInput input = new AssetBulkProcessingInput();
      input.setAssetIdsToProcess(List.of("some-id"));
      input.setSearchPaginationInput(PaginationFixture.simpleTextSearch("some text"));

      // -- EXECUTE & ASSERT --
      mvc.perform(
              delete(ASSET_URI)
                  .content(asJsonString(input))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().is4xxClientError());
    }

    @Test
    @DisplayName("Given a security platform id, should never delete it through the bulk endpoint")
    @WithMockUser(isAdmin = true)
    void given_securityPlatformId_should_neverDeleteIt() throws Exception {
      // -- PREPARE --
      SecurityPlatform securityPlatform =
          securityPlatformRepository.save(SecurityPlatformFixture.createDefault("Bulk EDR", "EDR"));

      AssetBulkProcessingInput input = new AssetBulkProcessingInput();
      input.setAssetIdsToProcess(List.of(securityPlatform.getId()));

      // -- EXECUTE --
      String response =
          mvc.perform(
                  delete(ASSET_URI)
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
      JSONArray deletedIds = new JSONArray(response);
      assertEquals(0, deletedIds.length());
      assertThat(securityPlatformRepository.findById(securityPlatform.getId())).isPresent();
    }
  }
}
