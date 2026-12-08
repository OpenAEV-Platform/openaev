package io.openaev.rest;

import static io.openaev.helper.StreamHelper.fromIterable;
import static io.openaev.rest.injector.InjectorApi.INJECT0R_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static io.openaev.utils.fixtures.CatalogConnectorFixture.createDefaultCatalogConnectorManagedByXtmComposer;
import static io.openaev.utils.fixtures.ConnectorInstanceFixture.createConnectorInstanceConfiguration;
import static io.openaev.utils.fixtures.ConnectorInstanceFixture.createDefaultConnectorInstance;
import static io.openaev.utils.fixtures.InjectorFixture.createDefaultInjector;
import static io.openaev.utils.fixtures.InjectorFixture.createDefaultInjectorContractInput;
import static io.openaev.utils.fixtures.InjectorFixture.createDefaultInjectorCreateInput;
import static io.openaev.utils.fixtures.InjectorFixture.createInjectorCreateInput;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.AssertionsForClassTypes.assertThatThrownBy;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.jayway.jsonpath.JsonPath;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import io.openaev.IntegrationTest;
import io.openaev.database.model.*;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.CatalogConnectorRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.InjectorContractRepository;
import io.openaev.database.repository.InjectorRepository;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.injector.form.InjectorCreateInput;
import io.openaev.rest.injector.form.InjectorUpdateInput;
import io.openaev.rest.injector_contract.form.InjectorContractDomainDTO;
import io.openaev.rest.injector_contract.form.InjectorContractInput;
import io.openaev.service.FileService;
import io.openaev.service.InjectorService;
import io.openaev.service.RabbitmqService;
import io.openaev.utils.AgentUtils;
import io.openaev.utils.HashUtils;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.AgentFixture;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.InjectStatusFixture;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.composers.*;
import io.openaev.utils.fixtures.composers.CatalogConnectorComposer;
import io.openaev.utils.fixtures.composers.ConnectorInstanceComposer;
import io.openaev.utils.fixtures.composers.ConnectorInstanceConfigurationComposer;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.persistence.EntityManager;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@Transactional
@DisplayName("Injector Api Integration Tests")
@WithMockUser(withCapabilities = {Capability.ACCESS_TENANT_SETTINGS})
public class InjectorApiTest extends IntegrationTest {
  @Autowired private MockMvc mvc;

  @Autowired private InjectorRepository injectorRepository;
  @Autowired private InjectorContractRepository injectorContractRepository;
  @Autowired private InjectRepository injectRepository;
  @Autowired private EntityManager em;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private FileService fileService;
  @Autowired private InjectorService injectorService;
  @Autowired private RabbitmqService rabbitmqService;
  @Autowired private ConnectionFactory connectionFactory;
  @Autowired private CatalogConnectorRepository catalogConnectorRepository;

  @Autowired private InjectComposer injectComposer;
  @Autowired private InjectStatusComposer injectStatusComposer;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private AgentComposer agentComposer;
  @Autowired private CatalogConnectorComposer catalogConnectorComposer;
  @Autowired private ConnectorInstanceComposer connectorInstanceComposer;
  @Autowired private ConnectorInstanceConfigurationComposer connectorInstanceConfigurationComposer;

  private MockMultipartFile buildInputPart(InjectorCreateInput input) {
    return new MockMultipartFile(
        "input", "input.json", MediaType.APPLICATION_JSON_VALUE, asJsonString(input).getBytes());
  }

  private MockMultipartFile buildEmptyIconPart() {
    return new MockMultipartFile("icon", "icon.png", MediaType.IMAGE_PNG_VALUE, new byte[0]);
  }

  private InjectorContractInput buildContractInput(String contractId) {
    InjectorContractInput contract = new InjectorContractInput();
    contract.setId(contractId);
    contract.setLabels(Map.of("en", "Test Contract"));
    contract.setContent("{\"fields\":[]}");
    return contract;
  }

  private ConnectorInstancePersisted getInjectorInstance(String injectorId, String injectorName)
      throws JsonProcessingException {
    return connectorInstanceComposer
        .forConnectorInstance(createDefaultConnectorInstance())
        .withCatalogConnector(
            catalogConnectorComposer.forCatalogConnector(
                createDefaultCatalogConnectorManagedByXtmComposer(
                    injectorName, ConnectorType.INJECTOR)))
        .withConnectorInstanceConfiguration(
            connectorInstanceConfigurationComposer.forConnectorInstanceConfiguration(
                createConnectorInstanceConfiguration("INJECTOR_ID", injectorId)))
        .persist()
        .get();
  }

  private Injector getInjector(String injectorName) {
    Injector injector = createDefaultInjector(injectorName);
    return injectorRepository.save(injector);
  }

  @Nested
  @DisplayName("Retrieve injectors")
  class GetInjectors {
    @Test
    @WithMockUser(
        withCapabilities = {Capability.ACCESS_TENANT_SETTINGS},
        autoJoinDefaultTenant = true)
    @DisplayName("Should retrieve all injectors")
    void shouldRetrieveAllInjectors() throws Exception {
      Injector injector = getInjector("nuclei");
      List<Injector> existingInjectors = fromIterable(injectorRepository.findAll());
      getInjectorInstance("PENDING_INJECTOR_ID", "Pending injector");
      ConnectorInstancePersisted connectorInstanceLinkToCreatedInjector =
          getInjectorInstance(injector.getId(), injector.getName());

      String response =
          mvc.perform(
                  get(INJECT0R_URI)
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      assertThatJson(response).isArray().size().isEqualTo(existingInjectors.size());

      assertThatJson(response)
          .inPath("[*].injector_id")
          .isArray()
          .containsExactlyInAnyOrderElementsOf(
              existingInjectors.stream().map(Injector::getId).toList());

      String path = "$[?(@.injector_id == '" + injector.getId() + "')]";

      assertThatJson(response)
          .inPath(path + ".catalog.catalog_connector_id")
          .isArray()
          .containsExactly(connectorInstanceLinkToCreatedInjector.getCatalogConnector().getId());

      assertThatJson(response).inPath(path + ".is_verified").isArray().containsExactly(true);
    }

    @Test
    @WithMockUser(
        withCapabilities = {Capability.ACCESS_TENANT_SETTINGS},
        autoJoinDefaultTenant = true)
    @DisplayName(
        "Given queryParams include_next to true should retrieve all injectors and and pending injectors")
    void givenQueryParamsIncludeNextToTrue_shouldRetrieveAllInjectorsAndPendingInjectors()
        throws Exception {
      getInjector("Mitre Attack");
      List<Injector> existingInjectors = fromIterable(injectorRepository.findAll());
      String pendingInjectorId = "PENDING_INJECTOR_ID";
      ConnectorInstancePersisted pendingInjectorInstance =
          getInjectorInstance(pendingInjectorId, "PENDING INJECTOR");

      String response =
          mvc.perform(
                  get(INJECT0R_URI + "?include_next=true")
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      assertThatJson(response).isArray().size().isEqualTo(existingInjectors.size() + 1);

      assertThatJson(response)
          .inPath("[*].injector_id")
          .isArray()
          .containsExactlyInAnyOrderElementsOf(
              Stream.concat(
                      existingInjectors.stream().map(Injector::getId), Stream.of(pendingInjectorId))
                  .toList());
      String path = "$[?(@.injector_id == '" + pendingInjectorId + "')]";

      assertThatJson(response)
          .inPath(path + ".catalog.catalog_connector_id")
          .isArray()
          .containsExactly(pendingInjectorInstance.getCatalogConnector().getId());

      assertThatJson(response).inPath(path + ".is_verified").isArray().containsExactly(true);
    }
  }

  @Nested
  @DisplayName("Retrieve one injector")
  class GetInjector {
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @WithMockUser(
        withCapabilities = {Capability.ACCESS_TENANT_SETTINGS},
        autoJoinDefaultTenant = true)
    @DisplayName("Given an injector, should return whether it allows custom contracts")
    void given_injector_should_returnCustomContracts(boolean customContracts) throws Exception {
      // Arrange
      Injector injector = createDefaultInjector("custom-contracts-injector");
      injector.setCustomContracts(customContracts);
      injector = injectorRepository.save(injector);

      // Act
      String response =
          mvc.perform(
                  get(INJECT0R_URI + "/" + injector.getId())
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      assertThatJson(response).inPath("injector_custom_contracts").isEqualTo(customContracts);
    }
  }

  @Nested
  @DisplayName("Related injectors ids")
  class GetRelatedInjectorIds {

    @BeforeEach
    void grantCurrentUserDefaultTenant() {
      // Fixture injectors are created in the default tenant; the related-ids endpoint requires a
      // single-tenant scope to safely look up connector_instance_configurations (native query), so
      // the mock user needs real membership in that tenant.
      tenantHelper.grantCapabilitiesInTenant(
          Tenant.DEFAULT_TENANT_UUID, Set.of(Capability.ACCESS_TENANT_SETTINGS));
    }

    @Test
    @DisplayName(
        "Given injector managed by XTM Composer, should return linked connector instance ID and catalog ID")
    void givenLinkedInjector_shouldReturnInstanceAndCatalogId() throws Exception {
      Injector injector = getInjector("nmap");
      ConnectorInstancePersisted instance =
          getInjectorInstance(injector.getId(), injector.getName());
      String response =
          mvc.perform(
                  get(INJECT0R_URI + "/" + injector.getId() + "/related-ids")
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();
      assertThatJson(response).inPath("connector_instance_id").isEqualTo(instance.getId());
      assertThatJson(response)
          .inPath("catalog_connector_id")
          .isEqualTo(instance.getCatalogConnector().getId());
      assertThatJson(response).inPath("connector_registered").isEqualTo(true);
    }

    @Test
    @DisplayName(
        "Given injector matching a catalog type, should return matching catalog ID without connector instance ID")
    void givenInjectorWithType_shouldReturnCatalogWithMatchingSlug() throws Exception {
      Injector injector = getInjector("nmap-injector");
      CatalogConnector catalogConnector =
          catalogConnectorComposer
              .forCatalogConnector(
                  createDefaultCatalogConnectorManagedByXtmComposer("nmap-injector"))
              .persist()
              .get();

      String response =
          mvc.perform(
                  get(INJECT0R_URI + "/" + injector.getId() + "/related-ids")
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();
      assertThatJson(response).inPath("connector_instance_id").isEqualTo(null);
      assertThatJson(response).inPath("catalog_connector_id").isEqualTo(catalogConnector.getId());
      assertThatJson(response).inPath("connector_registered").isEqualTo(true);
    }

    @Test
    @DisplayName("Given unlinked injector, should return empty catalog ID and empty instance ID")
    void givenUnlinkedInjector_shouldReturnEmptyInstanceAndCatalogId() throws Exception {
      Injector injector = getInjector("http-query-injector");
      String response =
          mvc.perform(
                  get(INJECT0R_URI + "/" + injector.getId() + "/related-ids")
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();
      assertThatJson(response).inPath("connector_instance_id").isEqualTo(null);
      assertThatJson(response).inPath("catalog_connector_id").isEqualTo(null);
      assertThatJson(response).inPath("connector_registered").isEqualTo(true);
    }
  }

  @Nested
  @DisplayName("Register external injector")
  @WithMockUser(withCapabilities = {Capability.MANAGE_TENANT_SETTINGS})
  class RegisterExternalInjector {

    private String tenantId;

    @BeforeEach
    void grantCurrentUserATenant() throws Exception {
      // The mock user's default group carries no explicit tenant membership, so a create on the
      // default tenant path is refused (TenantAccessDeniedException). Grant real membership in a
      // fresh tenant, same pattern as TenantIsolationApi below.
      tenantId =
          tenantHelper
              .createTenantWithCapabilities(
                  "Register External Injector", Set.of(Capability.MANAGE_TENANT_SETTINGS))
              .getId();
    }

    @Test
    @DisplayName(
        "Should register a new external injector with contracts and return RabbitMQ connection info")
    void shouldRegisterNewExternalInjectorWithContracts() throws Exception {
      // -- ARRANGE --
      String injectorId = "ext-injector-id";
      String injectorType = "openaev_ext_type";
      String contractId = "ext-contract-1";

      InjectorCreateInput input = new InjectorCreateInput();
      input.setId(injectorId);
      input.setName("External Injector");
      input.setType(injectorType);
      input.setCategory("attack");
      input.setCustomContracts(false);
      input.setPayloads(false);
      input.setExecutorCommands(Map.of("linux", "bash -c '#{command}'"));
      input.setExecutorClearCommands(Map.of("linux", "bash -c '#{clear}'"));
      input.setContracts(List.of(buildContractInput(contractId)));

      // -- ACT --
      String response =
          mvc.perform(
                  multipart("/api/tenants/" + tenantId + "/injectors")
                      .file(buildInputPart(input))
                      .file(buildEmptyIconPart())
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -- ASSERT --
      assertThatJson(response).inPath("connection").isNotNull();
      assertThatJson(response).inPath("connection.host").isNotNull();
      assertThatJson(response).inPath("connection.port").isNotNull();
      assertThatJson(response).inPath("listen").isString().contains("_injector_" + injectorId);

      Optional<Injector> persisted = injectorRepository.findByInjectorId(injectorId);
      assertThat(persisted).isPresent();
      assertThat(persisted.get().isExternal()).isTrue();
      assertThat(persisted.get().getName()).isEqualTo("External Injector");
      assertThat(persisted.get().getType()).isEqualTo(injectorType);
      assertThat(persisted.get().getCategory()).isEqualTo("attack");
      assertThat(persisted.get().getExecutorCommands())
          .containsEntry("linux", "bash -c '#{command}'");

      List<InjectorContract> contracts =
          injectorContractRepository.findByInjectorsContaining(persisted.get());
      assertThat(contracts).hasSize(1);
      assertThat(contracts.getFirst().getId()).isEqualTo(contractId);
    }

    @Test
    @DisplayName("Should store external contract content as-is when argumentType is absent")
    void shouldRegisterExternalInjectorWithoutArgumentTypeInContractContent() throws Exception {
      String injectorId = "ext-injector-without-argument-type";
      String injectorType = "openaev_ext_no_argument_type";
      String contractId = "ext-contract-no-argument-type";

      InjectorContractInput contract = new InjectorContractInput();
      contract.setId(contractId);
      contract.setLabels(Map.of("en", "Contract without argumentType"));
      contract.setContent(
          """
          {
            "fields": [
              {
                "key": "target",
                "label": "target",
                "type": "text",
                "mandatory": true,
                "defaultValue": "srv-01"
              }
            ]
          }
          """);

      InjectorCreateInput input = new InjectorCreateInput();
      input.setId(injectorId);
      input.setName("External Injector Without Argument Type");
      input.setType(injectorType);
      input.setCategory("attack");
      input.setPayloads(false);
      input.setContracts(List.of(contract));

      mvc.perform(
              multipart("/api/tenants/" + tenantId + "/injectors")
                  .file(buildInputPart(input))
                  .file(buildEmptyIconPart())
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful());

      Optional<Injector> persisted = injectorRepository.findByInjectorId(injectorId);
      assertThat(persisted).isPresent();

      List<InjectorContract> contracts =
          injectorContractRepository.findByInjectorsContaining(persisted.get());
      assertThat(contracts).hasSize(1);
      String storedContent = contracts.getFirst().getContent();
      String fieldKey = JsonPath.read(storedContent, "$.fields[0].key");
      assertThat(fieldKey).isEqualTo("target");
      assertThat(storedContent).doesNotContain("argumentType");
    }

    @Test
    @DisplayName("Should update an existing external injector when re-registering with the same ID")
    void shouldUpdateExistingExternalInjectorOnReRegistration() throws Exception {
      // -- ARRANGE --
      String injectorId = "upsert-injector-id";
      String injectorType = "openaev_upsert_type";

      InjectorCreateInput initialInput = new InjectorCreateInput();
      initialInput.setId(injectorId);
      initialInput.setName("Initial Name");
      initialInput.setType(injectorType);
      initialInput.setCategory("initial-category");
      initialInput.setContracts(List.of(buildContractInput("upsert-contract-1")));

      mvc.perform(
              multipart("/api/tenants/" + tenantId + "/injectors")
                  .file(buildInputPart(initialInput))
                  .file(buildEmptyIconPart())
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful());

      InjectorCreateInput updateInput = new InjectorCreateInput();
      updateInput.setId(injectorId);
      updateInput.setName("Updated Name");
      updateInput.setType(injectorType);
      updateInput.setCategory("updated-category");
      updateInput.setContracts(List.of(buildContractInput("upsert-contract-1")));

      // -- ACT --
      mvc.perform(
              multipart("/api/tenants/" + tenantId + "/injectors")
                  .file(buildInputPart(updateInput))
                  .file(buildEmptyIconPart())
                  .with(csrf())
                  .accept(MediaType.APPLICATION_JSON))
          .andExpect(status().is2xxSuccessful());

      // -- ASSERT --
      Optional<Injector> persisted = injectorRepository.findByInjectorId(injectorId);
      assertThat(persisted).isPresent();
      assertThat(persisted.get().getName()).isEqualTo("Updated Name");
      assertThat(persisted.get().getCategory()).isEqualTo("updated-category");
      assertThat(persisted.get().isExternal()).isTrue();
    }

    private void registerWithStart(String injectorId, Instant startedAt) throws Exception {
      InjectorCreateInput input = new InjectorCreateInput();
      input.setId(injectorId);
      input.setName("Restarting Injector");
      input.setType("openaev_restarting");
      input.setContracts(List.of(buildContractInput("restarting-contract")));
      input.setStartedAt(startedAt);
      mvc.perform(
              multipart("/api/tenants/" + tenantId + "/injectors")
                  .file(buildInputPart(input))
                  .file(buildEmptyIconPart())
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful());
    }

    private Inject persistInjectOfInjector(String injectorId, InjectStatus status) {
      Injector injector =
          injectorRepository.findByIdAndTenantId(injectorId, tenantId).orElseThrow();
      Inject inject = InjectFixture.getDefaultInject();
      inject.setInjector(injector);
      injectComposer
          .forInject(inject)
          .withTenant(new Tenant(tenantId))
          .withInjectStatus(injectStatusComposer.forInjectStatus(status))
          .persist();
      em.flush();
      return inject;
    }

    private InjectStatus reloadStatus(Inject inject) {
      em.flush();
      em.clear();
      return injectRepository.findById(inject.getId()).orElseThrow().getStatus().orElseThrow();
    }

    @Test
    @DisplayName(
        "Given an injector restart, the injects its previous process received fail with a restart trace")
    void given_injectorRestart_should_failInjectsReceivedByThePreviousProcess() throws Exception {
      // -- ARRANGE --
      String injectorId = "restarting-injector-lost";
      Instant firstStart = Instant.now().minus(Duration.ofHours(1)).truncatedTo(ChronoUnit.SECONDS);
      registerWithStart(injectorId, firstStart);
      Inject lost =
          persistInjectOfInjector(
              injectorId,
              InjectStatusFixture.createPendingInjectStatusSentAt(
                  Instant.now().minus(Duration.ofMinutes(10))));
      Instant restart = Instant.now().minus(Duration.ofMinutes(1)).truncatedTo(ChronoUnit.SECONDS);

      // -- ACT --
      registerWithStart(injectorId, restart);

      // -- ASSERT --
      InjectStatus status = reloadStatus(lost);
      assertThat(status.getName()).isEqualTo(ExecutionStatus.ERROR);
      assertThat(status.getTrackingEndDate()).isNotNull();
      assertThat(status.getTraces())
          .anySatisfy(
              trace -> {
                assertThat(trace.getStatus()).isEqualTo(ExecutionTraceStatus.ERROR);
                assertThat(trace.getMessage()).contains("restarted at " + restart);
              });
      assertThat(injectorRepository.findByIdAndTenantId(injectorId, tenantId).orElseThrow())
          .extracting(Injector::getStartedAt)
          .isEqualTo(restart);
    }

    @Test
    @DisplayName(
        "Given the same process pinging again, the injects it is executing stay in execution")
    void given_samePingStart_should_keepInjectsInExecution() throws Exception {
      // -- ARRANGE --
      String injectorId = "restarting-injector-same";
      Instant start = Instant.now().minus(Duration.ofHours(1)).truncatedTo(ChronoUnit.SECONDS);
      registerWithStart(injectorId, start);
      Inject running =
          persistInjectOfInjector(
              injectorId,
              InjectStatusFixture.createPendingInjectStatusSentAt(
                  Instant.now().minus(Duration.ofMinutes(10))));

      // -- ACT --
      registerWithStart(injectorId, start);

      // -- ASSERT --
      assertThat(reloadStatus(running).getName()).isEqualTo(ExecutionStatus.PENDING);
    }

    @Test
    @DisplayName(
        "Given a restart, an inject sent after the restart or not received yet stays in execution")
    void given_restart_should_keepInjectsSentAfterItOrNotReceived() throws Exception {
      // -- ARRANGE --
      String injectorId = "restarting-injector-after";
      registerWithStart(injectorId, Instant.now().minus(Duration.ofHours(1)));
      Instant restart = Instant.now().minus(Duration.ofMinutes(5)).truncatedTo(ChronoUnit.SECONDS);
      Inject sentAfter =
          persistInjectOfInjector(
              injectorId,
              InjectStatusFixture.createPendingInjectStatusSentAt(
                  Instant.now().minus(Duration.ofMinutes(1))));
      Inject notReceived =
          persistInjectOfInjector(
              injectorId,
              InjectStatusFixture.createExecutingInjectStatusSentAt(
                  Instant.now().minus(Duration.ofMinutes(10))));

      // -- ACT --
      registerWithStart(injectorId, restart);

      // -- ASSERT --
      assertThat(reloadStatus(sentAfter).getName()).isEqualTo(ExecutionStatus.PENDING);
      assertThat(reloadStatus(notReceived).getName()).isEqualTo(ExecutionStatus.EXECUTING);
    }

    @Test
    @DisplayName("Given an injector that sends no start time, its injects stay in execution")
    void given_noStartTime_should_keepInjectsInExecution() throws Exception {
      // -- ARRANGE --
      String injectorId = "restarting-injector-legacy";
      registerWithStart(injectorId, null);
      Inject running =
          persistInjectOfInjector(
              injectorId,
              InjectStatusFixture.createPendingInjectStatusSentAt(
                  Instant.now().minus(Duration.ofMinutes(10))));

      // -- ACT --
      registerWithStart(injectorId, null);

      // -- ASSERT --
      assertThat(reloadStatus(running).getName()).isEqualTo(ExecutionStatus.PENDING);
    }

    @Test
    @DisplayName(
        "Should register an external injector without executor commands when none are provided")
    void shouldRegisterExternalInjectorWithoutExecutorCommands() throws Exception {
      // -- ARRANGE --
      String injectorId = "no-commands-injector";
      String injectorType = "openaev_no_cmds";

      InjectorCreateInput input = new InjectorCreateInput();
      input.setId(injectorId);
      input.setName("No Commands Injector");
      input.setType(injectorType);
      input.setContracts(List.of(buildContractInput("no-cmds-contract")));

      // -- ACT --
      mvc.perform(
              multipart("/api/tenants/" + tenantId + "/injectors")
                  .file(buildInputPart(input))
                  .file(buildEmptyIconPart())
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful());

      // -- ASSERT --
      Optional<Injector> persisted = injectorRepository.findByInjectorId(injectorId);
      assertThat(persisted).isPresent();
      assertThat(persisted.get().isExternal()).isTrue();
      assertThat(persisted.get().getExecutorCommands()).isNullOrEmpty();
      assertThat(persisted.get().getExecutorClearCommands()).isNullOrEmpty();
    }

    @Test
    @DisplayName(
        "Should adopt an injector-less contract (starter-pack import) on injector registration")
    void shouldAdoptInjectorlessContractOnRegistration() throws Exception {
      // -- ARRANGE --
      // Simulate a starter-pack import: the contract exists in the registering tenant without any
      // injector link
      InjectorContract orphanContract = InjectorContractFixture.createDefaultInjectorContract();
      orphanContract.setTenant(new Tenant(tenantId));
      orphanContract.clearInjectors();
      em.persist(orphanContract);
      injectorContractRepository.save(orphanContract);
      em.flush();

      String orphanContractId = orphanContract.getId();
      String realInjectorId = "real-injector-for-orphan";

      InjectorCreateInput input = new InjectorCreateInput();
      input.setId(realInjectorId);
      input.setName("Real Injector");
      input.setType("openaev_orphan_test");
      // The real injector registers a contract with the SAME id as the imported one
      input.setContracts(List.of(buildContractInput(orphanContractId)));

      // -- ACT --
      mvc.perform(
              multipart("/api/tenants/" + tenantId + "/injectors")
                  .file(buildInputPart(input))
                  .file(buildEmptyIconPart())
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful());

      // -- ASSERT --
      Optional<Injector> realInjector = injectorRepository.findByInjectorId(realInjectorId);
      assertThat(realInjector).isPresent();
      assertThat(realInjector.get().isExternal()).isTrue();

      // The orphan was seeded in tenantId, the tenant the registration writes to: a built-in-shaped
      // id repeats across tenants (#8485), so the assertion reads that tenant's row, not a bare id
      // lookup.
      Optional<InjectorContract> adoptedContract =
          injectorContractRepository.findByContractIdAndTenant(orphanContractId, tenantId);
      assertThat(adoptedContract).isPresent();
      assertThat(adoptedContract.get().getInjectors())
          .extracting(Injector::getId)
          .contains(realInjectorId);
    }

    @Test
    @DisplayName(
        "Should assign distinct per-instance RabbitMQ queues when registering two injectors of the same type")
    void shouldAssignDistinctQueuesForTwoInjectorsOfSameType() throws Exception {
      // -- ARRANGE --
      String sharedType = "openaev_shared_type";

      InjectorCreateInput firstInput = new InjectorCreateInput();
      firstInput.setId("instance-1");
      firstInput.setName("First Instance");
      firstInput.setType(sharedType);
      firstInput.setContracts(List.of(buildContractInput("shared-contract-1")));

      InjectorCreateInput secondInput = new InjectorCreateInput();
      secondInput.setId("instance-2");
      secondInput.setName("Second Instance");
      secondInput.setType(sharedType);
      secondInput.setContracts(List.of(buildContractInput("shared-contract-1")));

      // -- ACT --
      String firstResponse =
          mvc.perform(
                  multipart("/api/tenants/" + tenantId + "/injectors")
                      .file(buildInputPart(firstInput))
                      .file(buildEmptyIconPart())
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      String secondResponse =
          mvc.perform(
                  multipart("/api/tenants/" + tenantId + "/injectors")
                      .file(buildInputPart(secondInput))
                      .file(buildEmptyIconPart())
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -- ASSERT --
      assertThatJson(firstResponse).inPath("listen").isString().contains("_injector_instance-1");
      assertThatJson(secondResponse).inPath("listen").isString().contains("_injector_instance-2");

      assertThat(firstResponse).isNotEqualTo(secondResponse);
    }

    @Nested
    @DisplayName("When an injector sends the same registration again")
    class WhenAnInjectorSendsTheSameRegistrationAgain {

      private static final String INJECTOR_ID = "heartbeat-injector-id";

      private InjectorContractInput contract(String contractId, String label) {
        InjectorContractInput contract = createDefaultInjectorContractInput(contractId);
        contract.setLabels(Map.of("en", label));
        contract.setAttackPatternsExternalIds(List.of("T1059", "T1082"));
        contract.setDomains(Set.of(domain("Endpoint"), domain("Network"), domain("Cloud")));
        return contract;
      }

      private InjectorContractDomainDTO domain(String name) {
        InjectorContractDomainDTO domain = new InjectorContractDomainDTO();
        domain.setId(name.toLowerCase());
        domain.setName(name);
        domain.setColor("#123456");
        return domain;
      }

      // The author is declared: renaming the injector keeps the author of its contracts.
      private InjectorCreateInput registration(String name, InjectorContractInput... contracts) {
        return registration(INJECTOR_ID, name, contracts);
      }

      private InjectorCreateInput registration(
          String injectorId, String name, InjectorContractInput... contracts) {
        return createInjectorCreateInput(
            injectorId,
            name,
            "openaev_heartbeat_type",
            "Heartbeat publisher",
            "commit-" + name,
            new ArrayList<>(List.of(contracts)));
      }

      private MvcResult register(InjectorCreateInput input) throws Exception {
        MvcResult result =
            mvc.perform(
                    multipart("/api/tenants/" + tenantId + "/injectors")
                        .file(buildInputPart(input))
                        .file(buildEmptyIconPart())
                        .accept(MediaType.APPLICATION_JSON)
                        .with(csrf()))
                .andExpect(status().is2xxSuccessful())
                .andReturn();
        em.flush();
        em.clear();
        return result;
      }

      // The request attribute AuditLogContext.setEnabled writes.
      private boolean auditEnabled(MvcResult result) {
        return !Boolean.FALSE.equals(result.getRequest().getAttribute("openaev.audit.enabled"));
      }

      private void moveLastContactBack(Duration age) {
        Injector injector =
            injectorRepository.findByIdAndTenantId(INJECTOR_ID, tenantId).orElseThrow();
        injector.setUpdatedAt(Instant.now().minus(age));
        em.flush();
        em.clear();
      }

      private Duration pastTheFullSyncInterval() {
        return InjectorService.fullSyncInterval(INJECTOR_ID).plusMinutes(1);
      }

      private Injector reloadInjector() {
        Injector injector =
            injectorRepository.findByIdAndTenantId(INJECTOR_ID, tenantId).orElseThrow();
        em.detach(injector);
        return injector;
      }

      private List<String> contractIds() {
        Injector injector =
            injectorRepository.findByIdAndTenantId(INJECTOR_ID, tenantId).orElseThrow();
        List<String> ids =
            injectorContractRepository.findByInjectorsContaining(injector).stream()
                .map(InjectorContract::getId)
                .sorted()
                .toList();
        em.clear();
        return ids;
      }

      private void deleteContractByHand(String contractId) {
        injectorContractRepository.deleteAllByIdAndTenantId(new String[] {contractId}, tenantId);
        em.flush();
        em.clear();
      }

      private void moveLastFullSyncBack(Duration age) {
        Injector injector =
            injectorRepository.findByIdAndTenantId(INJECTOR_ID, tenantId).orElseThrow();
        injector.setContractsSyncedAt(Instant.now().minus(age));
        em.flush();
        em.clear();
      }

      private Statistics enabledStatistics() {
        Statistics statistics =
            em.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        statistics.clear();
        return statistics;
      }

      @Test
      @DisplayName(
          "Given the same contracts, should not read any contract and still update the injector")
      void given_sameContracts_should_notReadAnyContractAndStillUpdateTheInjector()
          throws Exception {
        // -- ARRANGE --
        register(registration("first", contract("hb-1", "One"), contract("hb-2", "Two")));
        Statistics statistics = enabledStatistics();

        // -- ACT --
        try {
          register(registration("second", contract("hb-2", "Two"), contract("hb-1", "One")));

          // -- ASSERT --
          assertThat(
                  statistics.getEntityStatistics(InjectorContract.class.getName()).getLoadCount())
              .isZero();
          assertThat(
                  statistics
                      .getEntityStatistics(InjectorInjectorContract.class.getName())
                      .getLoadCount())
              .isZero();
        } finally {
          statistics.setStatisticsEnabled(false);
        }
        Injector injector = reloadInjector();
        assertThat(injector.getName()).isEqualTo("second");
        assertThat(injector.getCommit()).isEqualTo("commit-second");
      }

      @Test
      @DisplayName(
          "Given the very same registration, should only record the contact, without audit event")
      void given_theVerySameRegistration_should_onlyRecordTheContactWithoutAuditEvent()
          throws Exception {
        // -- ARRANGE --
        InjectorCreateInput input =
            registration("first", contract("hb-1", "One"), contract("hb-2", "Two"));
        register(input);
        moveLastContactBack(Duration.ofHours(1));
        Statistics statistics = enabledStatistics();

        // -- ACT --
        MvcResult result;
        try {
          result = register(input);

          // -- ASSERT --
          assertThat(
                  statistics.getEntityStatistics(InjectorContract.class.getName()).getLoadCount())
              .isZero();
          assertThat(statistics.getEntityStatistics(Injector.class.getName()).getUpdateCount())
              .isEqualTo(1);
        } finally {
          statistics.setStatisticsEnabled(false);
        }
        assertThat(reloadInjector().getUpdatedAt())
            .isAfter(Instant.now().minus(Duration.ofMinutes(1)));
        assertThat(auditEnabled(result)).isFalse();
      }

      @Test
      @DisplayName("Given a renamed injector with the same contracts, should keep the audit event")
      void given_renamedInjectorWithSameContracts_should_keepTheAuditEvent() throws Exception {
        // -- ARRANGE --
        register(registration("first", contract("hb-1", "One")));

        // -- ACT --
        MvcResult result = register(registration("renamed", contract("hb-1", "One")));

        // -- ASSERT --
        assertThat(contractIds()).containsExactly("hb-1");
        assertThat(auditEnabled(result)).isTrue();
      }

      @Test
      @DisplayName(
          "Given changed contracts and the same injector fields, should keep the audit event")
      void given_changedContractsAndSameInjectorFields_should_keepTheAuditEvent() throws Exception {
        // -- ARRANGE --
        register(registration("first", contract("hb-1", "One")));

        // -- ACT --
        MvcResult result =
            register(registration("first", contract("hb-1", "One"), contract("hb-2", "Two")));

        // -- ASSERT --
        assertThat(contractIds()).containsExactly("hb-1", "hb-2");
        assertThat(auditEnabled(result)).isTrue();
      }

      @Test
      @DisplayName(
          "Given a periodic full sync that brings nothing new, should drop the audit event")
      void given_periodicFullSyncThatBringsNothingNew_should_dropTheAuditEvent() throws Exception {
        // -- ARRANGE --
        InjectorCreateInput input = registration("first", contract("hb-1", "One"));
        register(input);
        moveLastFullSyncBack(pastTheFullSyncInterval());

        // -- ACT --
        MvcResult result = register(input);

        // -- ASSERT --
        assertThat(reloadInjector().getContractsSyncedAt())
            .isAfter(Instant.now().minus(Duration.ofMinutes(1)));
        assertThat(auditEnabled(result)).isFalse();
      }

      @Test
      @DisplayName("Given a contract removed from the registration, should unlink it")
      void given_contractRemovedFromTheRegistration_should_unlinkIt() throws Exception {
        // -- ARRANGE --
        register(registration("first", contract("hb-1", "One"), contract("hb-2", "Two")));

        // -- ACT --
        register(registration("first", contract("hb-1", "One")));

        // -- ASSERT --
        assertThat(contractIds()).containsExactly("hb-1");
      }

      @Test
      @DisplayName("Given a changed contract list, should sync the contracts")
      void given_changedContractList_should_syncTheContracts() throws Exception {
        // -- ARRANGE --
        register(registration("first", contract("hb-1", "One")));

        // -- ACT --
        register(registration("first", contract("hb-1", "One"), contract("hb-2", "Two")));

        // -- ASSERT --
        assertThat(contractIds()).containsExactly("hb-1", "hb-2");
      }

      @Test
      @DisplayName("Given a changed contract, should apply the change")
      void given_changedContract_should_applyTheChange() throws Exception {
        // -- ARRANGE --
        register(registration("first", contract("hb-1", "One")));

        // -- ACT --
        register(registration("first", contract("hb-1", "Renamed")));

        // -- ASSERT --
        Injector injector =
            injectorRepository.findByIdAndTenantId(INJECTOR_ID, tenantId).orElseThrow();
        assertThat(injectorContractRepository.findByInjectorsContaining(injector))
            .singleElement()
            .satisfies(contract -> assertThat(contract.getLabels()).containsEntry("en", "Renamed"));
      }

      @Test
      @DisplayName(
          "Given a recent full sync, should leave a contract deleted by hand until the next one")
      void given_recentFullSync_should_leaveAContractDeletedByHandUntilTheNextOne()
          throws Exception {
        // -- ARRANGE --
        InjectorCreateInput input =
            registration("first", contract("hb-1", "One"), contract("hb-2", "Two"));
        register(input);
        deleteContractByHand("hb-2");

        // -- ACT --
        register(input);

        // -- ASSERT --
        assertThat(contractIds()).containsExactly("hb-1");
      }

      @Test
      @DisplayName("Given a full sync 14 minutes old, should still skip the sync")
      void given_fullSync14MinutesOld_should_stillSkipTheSync() throws Exception {
        // -- ARRANGE --
        InjectorCreateInput input =
            registration("first", contract("hb-1", "One"), contract("hb-2", "Two"));
        register(input);
        deleteContractByHand("hb-2");
        moveLastFullSyncBack(Duration.ofMinutes(14));

        // -- ACT --
        register(input);

        // -- ASSERT --
        assertThat(contractIds()).containsExactly("hb-1");
      }

      @Test
      @DisplayName(
          "Given a full sync older than its interval, should restore a contract deleted by hand")
      void given_fullSyncOlderThanItsInterval_should_restoreAContractDeletedByHand()
          throws Exception {
        // -- ARRANGE --
        InjectorCreateInput input =
            registration("first", contract("hb-1", "One"), contract("hb-2", "Two"));
        register(input);
        deleteContractByHand("hb-2");
        moveLastFullSyncBack(pastTheFullSyncInterval());

        // -- ACT --
        register(input);

        // -- ASSERT --
        assertThat(contractIds()).containsExactly("hb-1", "hb-2");
        assertThat(reloadInjector().getContractsSyncedAt())
            .isAfter(Instant.now().minus(Duration.ofMinutes(1)));
      }

      @Test
      @DisplayName(
          "Given a manual edit of the injector, should run a full sync at the next registration")
      void given_manualEditOfTheInjector_should_runAFullSyncAtTheNextRegistration()
          throws Exception {
        // -- ARRANGE --
        InjectorCreateInput input =
            registration("first", contract("hb-1", "One"), contract("hb-2", "Two"));
        register(input);
        InjectorUpdateInput manualEdit = new InjectorUpdateInput();
        manualEdit.setName("edited by hand");
        manualEdit.setContracts(List.of(contract("hb-1", "Edited"), contract("hb-2", "Two")));
        manualEdit.setCustomContracts(false);
        manualEdit.setPayloads(false);
        mvc.perform(
                put("/api/tenants/" + tenantId + "/injectors/" + INJECTOR_ID)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(manualEdit))
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful());
        em.flush();
        em.clear();
        assertThat(contractLabel("hb-1")).isEqualTo("Edited");

        // -- ACT --
        register(input);

        // -- ASSERT --
        assertThat(contractLabel("hb-1")).isEqualTo("One");
      }

      private String contractLabel(String contractId) {
        String label =
            injectorContractRepository
                .findByIdOrExternalId(contractId, contractId)
                .orElseThrow()
                .getLabels()
                .get("en");
        em.clear();
        return label;
      }

      @Test
      @DisplayName("Given an injector without fingerprint, should run a full sync and store one")
      void given_injectorWithoutFingerprint_should_runAFullSyncAndStoreOne() throws Exception {
        // -- ARRANGE --
        InjectorCreateInput input =
            registration("first", contract("hb-1", "One"), contract("hb-2", "Two"));
        register(input);
        Injector injector =
            injectorRepository.findByIdAndTenantId(INJECTOR_ID, tenantId).orElseThrow();
        injector.setContractsHash(null);
        injector.setContractsSyncedAt(null);
        em.flush();
        em.clear();
        deleteContractByHand("hb-2");

        // -- ACT --
        MvcResult result = register(input);

        // -- ASSERT --
        assertThat(contractIds()).containsExactly("hb-1", "hb-2");
        Injector synced = reloadInjector();
        assertThat(synced.getContractsHash()).isNotBlank();
        assertThat(synced.getContractsSyncedAt()).isNotNull();
        assertThat(auditEnabled(result))
            .as("no known fingerprint, as after the migration: no audit event for the same fields")
            .isFalse();
      }

      @Test
      @DisplayName("Given a registration without contracts, should register the injector")
      void given_registrationWithoutContracts_should_registerTheInjector() throws Exception {
        // -- ARRANGE --
        InjectorCreateInput input = registration("first");
        input.setContracts(null);

        // -- ACT --
        register(input);

        // -- ASSERT --
        assertThat(contractIds()).isEmpty();
        assertThat(reloadInjector().getContractsHash()).isNotBlank();
      }

      @Test
      @DisplayName(
          "Given another injector linked to a contract this one drops, should sync it at its next"
              + " registration")
      void given_anotherInjectorLinkedToADroppedContract_should_syncItAtItsNextRegistration()
          throws Exception {
        // -- ARRANGE --
        String otherInjectorId = "heartbeat-injector-other";
        InjectorCreateInput other =
            registration(
                otherInjectorId, "other", contract("hb-1", "One"), contract("hb-2", "Two"));
        register(other);
        register(registration("first", contract("hb-1", "One"), contract("hb-2", "Two")));
        // A registration moves a contract to the last injector that syncs it: share it by hand.
        injectorRepository
            .findByIdAndTenantId(otherInjectorId, tenantId)
            .orElseThrow()
            .linkContract(
                injectorContractRepository.findByIdOrExternalId("hb-2", "hb-2").orElseThrow());
        em.flush();
        em.clear();

        // -- ACT --
        register(registration("first", contract("hb-1", "One")));

        // -- ASSERT --
        Injector otherInjector =
            injectorRepository.findByIdAndTenantId(otherInjectorId, tenantId).orElseThrow();
        assertThat(otherInjector.getContractsHash()).isNull();
        em.clear();
        register(other);
        Injector synced =
            injectorRepository.findByIdAndTenantId(otherInjectorId, tenantId).orElseThrow();
        assertThat(
                injectorContractRepository.findByInjectorsContaining(synced).stream()
                    .map(InjectorContract::getId)
                    .sorted()
                    .toList())
            .containsExactly("hb-1", "hb-2");
      }
    }
  }

  @Nested
  @DisplayName("Implant downloads")
  public class ImplantDownloadsTest {
    private static Stream<Arguments> platformArchCombinationsImplantSuccess() {
      return Stream.of(
          Arguments.of(Endpoint.PLATFORM_TYPE.MacOS.name(), Endpoint.PLATFORM_ARCH.arm64.name()),
          Arguments.of(Endpoint.PLATFORM_TYPE.MacOS.name(), Endpoint.PLATFORM_ARCH.x86_64.name()),
          Arguments.of(Endpoint.PLATFORM_TYPE.Linux.name(), Endpoint.PLATFORM_ARCH.arm64.name()),
          Arguments.of(Endpoint.PLATFORM_TYPE.Linux.name(), Endpoint.PLATFORM_ARCH.x86_64.name()),
          Arguments.of(Endpoint.PLATFORM_TYPE.Windows.name(), Endpoint.PLATFORM_ARCH.arm64.name()),
          Arguments.of(Endpoint.PLATFORM_TYPE.Windows.name(), Endpoint.PLATFORM_ARCH.x86_64.name()),
          Arguments.of(Endpoint.PLATFORM_TYPE.MacOS.name(), "Aarch64"),
          Arguments.of(Endpoint.PLATFORM_TYPE.Linux.name(), "Aarch64"),
          Arguments.of(Endpoint.PLATFORM_TYPE.Windows.name(), "Aarch64"));
    }

    @ParameterizedTest(name = "GET implant for platform \"{0}\" arch \"{1}\" should succeed")
    @MethodSource("platformArchCombinationsImplantSuccess")
    public void given_platformAndArch_then_downloadExecutableSucceeds(String platform, String arch)
        throws Exception {
      InjectComposer.Composer injectWrapper =
          injectComposer.forInject(InjectFixture.getDefaultInject()).persist();
      AgentComposer.Composer agentWrapper =
          agentComposer.forAgent(AgentFixture.createDefaultAgentService());
      endpointComposer
          .forEndpoint(EndpointFixture.createEndpoint())
          .withAgent(agentWrapper)
          .persist();
      byte[] agentBytes =
          mvc.perform(
                  get("/api/implant/openaev/%s/%s".formatted(platform, arch))
                      .contentType(MediaType.APPLICATION_OCTET_STREAM_VALUE)
                      .accept(MediaType.APPLICATION_OCTET_STREAM_VALUE)
                      .queryParam("injectId", injectWrapper.get().getId())
                      .queryParam("agentId", agentWrapper.get().getId()))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsByteArray();

      String baseFilename = "openaev-implant-Testing";
      String filename =
          switch (platform) {
            case "Windows" -> "%s.exe".formatted(baseFilename);
            default -> baseFilename;
          };
      assertThat(HashUtils.getSha256HexDigest(agentBytes))
          .isEqualTo(
              HashUtils.getSha256HexDigest(
                  "/implants/openaev-implant/%s/%s/%s"
                      .formatted(
                          platform.toLowerCase(),
                          AgentUtils.getCanonicalArchitectureString(arch.toLowerCase()),
                          filename)));
    }

    private static Stream<Arguments> platformArchCombinationsImplantFailure() {
      return Stream.of(
          Arguments.of(Endpoint.PLATFORM_TYPE.MacOS.name(), "not an arch"),
          Arguments.of(Endpoint.PLATFORM_TYPE.Linux.name(), "not an arch"),
          Arguments.of(Endpoint.PLATFORM_TYPE.Windows.name(), "not an arch"));
    }

    @ParameterizedTest(name = "GET implant for platform \"{0}\" arch \"{1}\" should fail")
    @MethodSource("platformArchCombinationsImplantFailure")
    public void given_platformAndArch_then_downloadExecutableFails(String platform, String arch) {
      InjectComposer.Composer injectWrapper =
          injectComposer.forInject(InjectFixture.getDefaultInject()).persist();
      AgentComposer.Composer agentWrapper =
          agentComposer.forAgent(AgentFixture.createDefaultAgentService());
      endpointComposer
          .forEndpoint(EndpointFixture.createEndpoint())
          .withAgent(agentWrapper)
          .persist();
      assertThatThrownBy(
              () ->
                  mvc.perform(
                      get("/api/implant/openaev/%s/%s".formatted(platform, arch))
                          .contentType(MediaType.APPLICATION_OCTET_STREAM_VALUE)
                          .accept(MediaType.APPLICATION_OCTET_STREAM_VALUE)
                          .queryParam("injectId", injectWrapper.get().getId())
                          .queryParam("agentId", agentWrapper.get().getId())))
          .hasCauseInstanceOf(IllegalArgumentException.class);
    }
  }

  @Nested
  @DisplayName("Tenant Isolation")
  @WithMockUser(isAdmin = true)
  class TenantIsolation {

    @Test
    @DisplayName(
        "Given same injector type in two tenants, loading inject should reference correct tenant injector")
    void givenSameInjectorInTwoTenants_injectShouldReferenceCorrectInjector() throws Exception {
      // -- Arrange --
      String tenantA = Tenant.DEFAULT_TENANT_UUID;

      Injector injectorA = getInjector("Email Injector");

      Inject injectA = InjectFixture.getDefaultInject();
      injectA.setInjector(injectorA);
      injectComposer.forInject(injectA).persist();

      em.flush();
      em.clear();

      // Create tenant B with same injector type
      Tenant tenantB = tenantHelper.createTenantWithCurrentUser("TenantB-Injector");

      Injector injectorB = createDefaultInjector("Email Injector");
      injectorB.setTenantId(tenantB.getId());
      injectorRepository.save(injectorB);

      // Reload the inject of tenant A
      em.flush();
      em.clear();

      Inject reloadedInject = injectRepository.findById(injectA.getId()).orElseThrow();

      // -- Assert --
      assertThat(reloadedInject.getInjector())
          .as("Inject should have an injector (not null)")
          .isNotNull();

      assertThat(reloadedInject.getInjector().getTenantId())
          .as("Injector should belong to tenant A")
          .isEqualTo(tenantA);
    }
  }

  @Nested
  @DisplayName("Tenant Isolation API")
  @WithMockUser
  class TenantIsolationApi {

    // The cross-tenant "created in X must not appear in Y's list" case is covered by
    // InjectorHttpIsolationTest#listUnderTenantAReturnsOnlyA / #underTenantBPath instead of here:
    // this test class is @Transactional at the class level, so a single test method touching two
    // DIFFERENT tenant paths hits the TenantScopeTransactionAspect nesting guard (a scoped
    // transaction must not redefine its TxCtx mid-transaction). The isolation test class is not
    // @Transactional and gives each tenant path its own committed transaction instead.

    @Test
    @DisplayName("Injector created in tenant X should appear in tenant X list")
    void given_injectorInTenantX_should_appearInTenantXList() throws Exception {
      // -------- Arrange --------
      Tenant tenantX =
          tenantHelper.createTenantWithCapabilities(
              "Tenant X",
              Set.of(Capability.MANAGE_TENANT_SETTINGS, Capability.ACCESS_TENANT_SETTINGS));

      InjectorCreateInput input =
          createDefaultInjectorCreateInput(
              "tenant-x-injector-visible",
              "Tenant X Injector Visible",
              "tenant_x_visible_type",
              "tenant-x-visible-contract");

      mvc.perform(
              multipart("/api/tenants/" + tenantX.getId() + "/injectors")
                  .file(buildInputPart(input))
                  .file(buildEmptyIconPart())
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful());

      em.flush();
      em.clear();

      // -------- Act --------
      String response =
          mvc.perform(
                  get("/api/tenants/" + tenantX.getId() + "/injectors")
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -------- Assert --------
      List<String> injectorIds = JsonPath.read(response, "$[*].injector_id");
      assertThat(injectorIds).contains(input.getId());
    }
  }

  @Nested
  @DisplayName("Injector image")
  class InjectorImage {
    @Test
    @WithMockUser(
        withCapabilities = {Capability.ACCESS_TENANT_SETTINGS},
        autoJoinDefaultTenant = true)
    @DisplayName("Given existing injector image should return image")
    void given_existingInjectorImage_should_returnImage() throws Exception {
      // -- Arrange --
      String injectorType = "test-injector-type";
      fileService.uploadStream(
          Tenant.DEFAULT_TENANT_UUID,
          FileService.INJECTORS_IMAGES_BASE_PATH,
          injectorType + FileService.EXT_PNG,
          new java.io.ByteArrayInputStream(new byte[] {1, 2, 3}));

      // -- Act / Assert --
      mvc.perform(get(INJECT0R_URI + "/" + injectorType + "/image")).andExpect(status().isOk());
    }

    @Test
    @WithMockUser(
        withCapabilities = {Capability.ACCESS_TENANT_SETTINGS},
        autoJoinDefaultTenant = true)
    @DisplayName("Given missing injector image should return 404")
    void given_missingInjectorImage_should_return404() throws Exception {
      // -- Act / Assert --
      mvc.perform(get(INJECT0R_URI + "/nonexistent-type/image")).andExpect(status().isNotFound());
    }
  }

  @Nested
  @DisplayName("Deleting a managed injector")
  class DeleteManagedInjector {

    private final List<String> declaredQueues = new ArrayList<>();
    private final List<String> pendingCatalogConnectorIds = new ArrayList<>();
    private final List<String> committedCatalogConnectorIds = new ArrayList<>();

    @AfterEach
    void cleanUp() {
      declaredQueues.forEach(rabbitmqService::safeDeleteQueue);
      declaredQueues.clear();
      // Rows of a test that failed before committing are rolled back with its transaction.
      pendingCatalogConnectorIds.clear();
      if (!committedCatalogConnectorIds.isEmpty()) {
        catalogConnectorRepository.deleteAllById(committedCatalogConnectorIds);
        committedCatalogConnectorIds.clear();
        commitTestTransaction();
      }
    }

    /** The queue is only deleted once the injector deletion commits. */
    private void commitTestTransaction() {
      TestTransaction.flagForCommit();
      TestTransaction.end();
      TestTransaction.start();
      committedCatalogConnectorIds.addAll(pendingCatalogConnectorIds);
      pendingCatalogConnectorIds.clear();
    }

    private void rollbackTestTransaction() {
      TestTransaction.end();
      TestTransaction.start();
      pendingCatalogConnectorIds.clear();
    }

    private void persistInstance(Injector injector) throws Exception {
      ConnectorInstancePersisted instance =
          getInjectorInstance(injector.getId(), injector.getName());
      pendingCatalogConnectorIds.add(instance.getCatalogConnector().getId());
    }

    private Injector persistExternalInjector(String name, Instant lastHeartbeat) {
      Injector injector = createDefaultInjector(name);
      injector.setExternal(true);
      injector.setUpdatedAt(lastHeartbeat);
      return injectorRepository.save(injector);
    }

    private String registerQueue(Injector injector) throws Exception {
      String queueName = rabbitmqService.registerQueue(injector.getId());
      declaredQueues.add(queueName);
      return queueName;
    }

    /** A passive declare fails with a 404 channel error when the queue does not exist. */
    private boolean queueExists(String queueName) throws Exception {
      try (Connection connection = connectionFactory.newConnection();
          Channel channel = connection.createChannel()) {
        channel.queueDeclarePassive(queueName);
        return true;
      } catch (IOException e) {
        return false;
      }
    }

    @Test
    @DisplayName(
        "Is refused while its container is still registering, even once a stop is requested")
    void givenStillPingingInjector_should_refuseDeletion() throws Exception {
      // Instance stopped, but only the heartbeat says whether the container is really gone.
      Injector injector = persistExternalInjector("nmap-alive", Instant.now());
      getInjectorInstance(injector.getId(), injector.getName());

      assertThatThrownBy(() -> injectorService.deleteInjector(injector.getId()))
          .isInstanceOf(BadRequestException.class)
          .hasMessageContaining("still running");

      assertThat(
              injectorRepository.findByIdAndTenantId(injector.getId(), Tenant.DEFAULT_TENANT_UUID))
          .isPresent();
    }

    @Test
    @DisplayName("Goes through once the container has stopped pinging, with its pending injects")
    void givenSilentInjector_should_deleteItAndItsQueue() throws Exception {
      // Arrange
      Injector injector =
          persistExternalInjector("nmap-silent", Instant.now().minus(Duration.ofHours(1)));
      persistInstance(injector);
      String queueName = registerQueue(injector);
      rabbitmqService.publish(injector.getId(), "{\"inject\":\"stale\"}");

      // Act
      injectorService.deleteInjector(injector.getId());
      commitTestTransaction();

      // Assert
      assertThat(
              injectorRepository.findByIdAndTenantId(injector.getId(), Tenant.DEFAULT_TENANT_UUID))
          .isEmpty();
      assertThat(queueExists(queueName)).isFalse();
    }

    @Test
    @DisplayName("Keeps the queue when the deletion is rolled back")
    void givenDeletionRolledBack_should_keepQueue() throws Exception {
      // Arrange
      Injector injector =
          persistExternalInjector("nmap-rollback", Instant.now().minus(Duration.ofHours(1)));
      persistInstance(injector);
      String queueName = registerQueue(injector);

      // Act
      injectorService.deleteInjector(injector.getId());
      rollbackTestTransaction();

      // Assert
      assertThat(queueExists(queueName)).isTrue();
    }

    @Test
    @DisplayName("Keeps the queue while another deployment with the same id still reads it")
    void givenQueueStillConsumed_should_deleteInjectorAndKeepQueue() throws Exception {
      // Arrange
      Injector injector =
          persistExternalInjector("nmap-shared", Instant.now().minus(Duration.ofHours(1)));
      persistInstance(injector);
      String queueName = registerQueue(injector);
      try (Connection connection = connectionFactory.newConnection();
          Channel consumer = connection.createChannel()) {
        consumer.basicConsume(queueName, true, (tag, delivery) -> {}, tag -> {});

        // Act
        injectorService.deleteInjector(injector.getId());
        commitTestTransaction();

        // Assert
        assertThat(
                injectorRepository.findByIdAndTenantId(
                    injector.getId(), Tenant.DEFAULT_TENANT_UUID))
            .isEmpty();
        assertThat(queueExists(queueName)).isTrue();
      }
    }

    @Test
    @DisplayName("Deletes the queue of an injector not deployed by the Integration Manager")
    void givenUnmanagedInjector_should_deleteItsQueue() throws Exception {
      // Arrange
      Injector injector =
          persistExternalInjector("nmap-unmanaged", Instant.now().minus(Duration.ofHours(1)));
      String queueName = registerQueue(injector);

      // Act
      injectorService.deleteInjector(injector.getId());
      commitTestTransaction();

      // Assert
      assertThat(queueExists(queueName)).isFalse();
    }
  }
}
