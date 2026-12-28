package io.openaev.rest.payload;

import static io.openaev.database.model.InjectorContract.CONTRACT_ELEMENT_CONTENT_KEY_TARGETED_ASSET_SEPARATOR;
import static io.openaev.database.model.InjectorContract.CONTRACT_ELEMENT_CONTENT_KEY_TARGETED_PROPERTY;
import static io.openaev.database.specification.InjectorContractSpecification.byPayloadId;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.assertj.core.api.AssertionsForClassTypes.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.config.OpenAEVConfig;
import io.openaev.database.model.*;
import io.openaev.database.repository.CollectorRepository;
import io.openaev.database.repository.DocumentRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.InjectorContractRepository;
import io.openaev.database.repository.PayloadRepository;
import io.openaev.database.repository.SecurityPlatformRepository;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.integration.ManagerFactory;
import io.openaev.integration.impl.injectors.openaev.OpenaevInjectorIntegrationFactory;
import io.openaev.rest.collector.form.CollectorCreateInput;
import io.openaev.rest.payload.form.*;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.BuiltinConnectorRegistration;
import io.openaev.utils.fixtures.CollectorFixture;
import io.openaev.utils.fixtures.DocumentFixture;
import io.openaev.utils.fixtures.DomainFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.PaginationFixture;
import io.openaev.utils.fixtures.PayloadFixture;
import io.openaev.utils.fixtures.PayloadInputFixture;
import io.openaev.utils.fixtures.SecurityPlatformFixture;
import io.openaev.utils.fixtures.composers.CollectorComposer;
import io.openaev.utils.fixtures.composers.DomainComposer;
import io.openaev.utils.fixtures.composers.SecurityPlatformComposer;
import io.openaev.utils.injector_contract.InjectorContractContentUtils;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utils.pagination.SearchPaginationInput;
import jakarta.annotation.Resource;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
class PayloadApiTest extends IntegrationTest {

  private static final String PAYLOAD_URI = "/api/payloads";
  private static Document EXECUTABLE_FILE;

  @Autowired private BuiltinConnectorRegistration builtinConnectorRegistration;
  @Autowired private MockMvc mvc;
  @Autowired private DocumentRepository documentRepository;
  @Autowired private InjectorContractRepository injectorContractRepository;
  @Autowired private PayloadRepository payloadRepository;
  @Autowired private CollectorRepository collectorRepository;
  @Autowired private SecurityPlatformRepository securityPlatformRepository;
  @Autowired private OpenaevInjectorIntegrationFactory openaevInjectorIntegrationFactory;

  @Autowired private CollectorComposer collectorComposer;
  @Autowired private SecurityPlatformComposer securityPlatformComposer;
  @Autowired private DomainComposer domainComposer;
  @Autowired private TenantIsolationTestHelper tenantIsolationHelper;
  @Autowired private jakarta.persistence.EntityManager entityManager;
  @Autowired private ManagerFactory managerFactory;
  @Autowired private io.openaev.context.TenantScopedTransaction tenantScopedTransaction;
  @Autowired private OpenAEVConfig openAEVConfig;
  @Autowired private CacheManager cacheManager;
  @Autowired private InjectRepository injectRepository;
  @Autowired private InjectorContractContentUtils injectorContractContentUtils;

  @Resource private ObjectMapper objectMapper;

  @MockitoBean private EnterpriseEditionService enterpriseEditionService;

  @BeforeEach
  void beforeEach() throws Exception {
    builtinConnectorRegistration.register(
        openaevInjectorIntegrationFactory, Tenant.DEFAULT_TENANT_UUID);
    managerFactory.getManager(Tenant.DEFAULT_TENANT_UUID).monitorIntegrations();
  }

  /**
   * Reads an {@link InjectorContract} by its payload id outside the request scope that created it
   * (the assertion side of these tests, not an HTTP call), so it needs its own explicit tenant
   * scope now that {@code payloads} is read-filtered: an unscoped read on an active table is
   * fail-closed and would otherwise come back {@code null} regardless of the row's real tenant.
   */
  private InjectorContract findInjectorContractByPayloadId(String payloadId) {
    return tenantScopedTransaction.execute(
        io.openaev.context.TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
        () -> injectorContractRepository.findOne(byPayloadId(payloadId)).orElse(null));
  }

  private List<String> securityPlatformIds;

  @BeforeAll
  void beforeAll() {
    collectorComposer.reset();
    collectorComposer.forCollector(CollectorFixture.createDefaultCollector("CS")).persist();
    collectorComposer.forCollector(CollectorFixture.createDefaultCollector("SENTINEL")).persist();
    collectorComposer.forCollector(CollectorFixture.createDefaultCollector("DEFENDER")).persist();
    securityPlatformComposer.reset();
    securityPlatformIds =
        List.of(
            securityPlatformComposer
                .forSecurityPlatform(
                    SecurityPlatformFixture.createDefault("CrowdStrike Falcon", "EDR"))
                .persist()
                .get()
                .getId(),
            securityPlatformComposer
                .forSecurityPlatform(
                    SecurityPlatformFixture.createDefault("Microsoft Sentinel", "SIEM"))
                .persist()
                .get()
                .getId(),
            securityPlatformComposer
                .forSecurityPlatform(
                    SecurityPlatformFixture.createDefault("Microsoft Defender", "EDR"))
                .persist()
                .get()
                .getId());
    EXECUTABLE_FILE = documentRepository.save(PayloadInputFixture.createDefaultExecutableFile());
  }

  @AfterAll
  void afterAll() {
    this.payloadRepository.deleteAll();
    if (EXECUTABLE_FILE != null) {
      this.documentRepository.deleteById(EXECUTABLE_FILE.getId());
    }
    this.collectorRepository.deleteAll();
    if (securityPlatformIds != null) {
      this.securityPlatformRepository.deleteAllById(securityPlatformIds);
    }
  }

  @Nested
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  @DisplayName("Create Payload")
  class CreatePayload {

    @Test
    @DisplayName("Create Payload")
    void createExecutablePayload() throws Exception {

      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      PayloadCreateInput input =
          PayloadInputFixture.createDefaultPayloadCreateInputForExecutable(List.of(domain.getId()));
      input.setExecutableFile(EXECUTABLE_FILE.getId());

      mvc.perform(
              post(PAYLOAD_URI)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input))
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful())
          .andExpect(jsonPath("$.payload_name").value("My Executable Payload"))
          .andExpect(jsonPath("$.payload_description").value("Executable description"))
          .andExpect(jsonPath("$.payload_source").value("MANUAL"))
          .andExpect(jsonPath("$.payload_status").value("VERIFIED"))
          .andExpect(jsonPath("$.payload_platforms.[0]").value("Linux"))
          .andExpect(
              jsonPath("$.payload_execution_arch")
                  .value(Payload.PAYLOAD_EXECUTION_ARCH.x86_64.name()));
    }

    @Test
    @DisplayName("Creating a Payload with a null as arch should fail")
    void createPayloadWithNullArch() throws Exception {

      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      PayloadCreateInput input =
          PayloadInputFixture.createDefaultPayloadCreateInputForCommandLine(
              List.of(domain.getId()));
      input.setExecutionArch(null);
      mvc.perform(
              post(PAYLOAD_URI)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input))
                  .with(csrf()))
          .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName(
        "Creating an executable Payload with an arch different from x86_64 or arm64 should fail")
    void createExecutablePayloadWithoutArch() throws Exception {
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();

      PayloadCreateInput input =
          PayloadInputFixture.createDefaultPayloadCreateInputForExecutable(List.of(domain.getId()));
      input.setExecutableFile(EXECUTABLE_FILE.getId());
      input.setExecutionArch(Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES);

      mvc.perform(
              post(PAYLOAD_URI)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input))
                  .with(csrf()))
          .andExpect(status().isBadRequest())
          .andExpect(
              result -> {
                String errorMessage = result.getResolvedException().getMessage();
                assertTrue(
                    errorMessage.contains("Executable architecture must be x86_64 or arm64"));
              });
    }

    @Test
    @DisplayName("Create Payload with output parser")
    void given_payload_create_input_with_output_parsers_should_return_payload_with_output_parsers()
        throws Exception {

      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      PayloadCreateInput input =
          PayloadInputFixture.createDefaultPayloadCreateInputWithOutputParser(
              List.of(domain.getId()));

      mvc.perform(
              post(PAYLOAD_URI)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input))
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful())
          .andExpect(jsonPath("$.payload_name").value("Command line payload"))
          .andExpect(
              jsonPath("$.payload_output_parsers[0].output_parser_mode")
                  .value(ParserMode.STDOUT.name()))
          .andExpect(
              jsonPath("$.payload_output_parsers[0].output_parser_type")
                  .value(ParserType.REGEX.name()))
          .andExpect(
              jsonPath(
                      "$.payload_output_parsers[0].output_parser_contract_output_elements[0].contract_output_element_rule")
                  .value("rule"))
          .andExpect(
              jsonPath(
                      "$.payload_output_parsers[0].output_parser_contract_output_elements[0].contract_output_element_key")
                  .value("IPV6"));
    }

    @Test
    @DisplayName("Create Payload with detection remediations")
    void
        given_payload_create_input_with_detection_remediation_should_return_payload_with_detection_remediation()
            throws Exception {
      when(enterpriseEditionService.isEnterpriseLicenseInactive(any())).thenReturn(false);

      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      PayloadCreateInput input =
          PayloadInputFixture.createDefaultPayloadCreateInputWithDetectionRemediation(
              List.of(domain.getId()), securityPlatformIds);

      mvc.perform(
              post(PAYLOAD_URI)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input))
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful())
          .andExpect(jsonPath("$.payload_name").value("Command line payload"))
          .andExpect(jsonPath("$.payload_detection_remediations.length()").value(3));
    }

    @Test
    @DisplayName("Create Payload with detection remediations and then update remediation")
    void
        given_payload_update_input_with_detection_remediation_should_return_payload_with_detection_remediation_updated()
            throws Exception {
      when(enterpriseEditionService.isEnterpriseLicenseInactive(any())).thenReturn(false);
      /******* Create *******/
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      PayloadCreateInput input =
          PayloadInputFixture.createDefaultPayloadCreateInputWithDetectionRemediation(
              List.of(domain.getId()), securityPlatformIds);

      String response =
          mvc.perform(
                  post(PAYLOAD_URI)
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input))
                      .with(csrf()))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      String payloadId = JsonPath.read(response, "$.payload_id");

      /******* Update *******/
      PayloadUpdateInput updateInput =
          PayloadInputFixture.getDefaultCommandPayloadUpdateInput(List.of(domain.getId()));
      String updatedValues = "test values";
      List<DetectionRemediationInput> detectionRemediation =
          PayloadInputFixture.buildDetectionRemediations(securityPlatformIds);
      detectionRemediation.stream().forEach(dr -> dr.setValues(updatedValues));
      updateInput.setDetectionRemediations(detectionRemediation);
      mvc.perform(
              put(PAYLOAD_URI + "/" + payloadId)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(updateInput))
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful())
          .andExpect(jsonPath("$.payload_detection_remediations.length()").value(3))
          .andExpect(
              jsonPath("$.payload_detection_remediations[0].detection_remediation_values")
                  .value(updatedValues));
    }

    @Test
    @DisplayName("Create Payload with targeted asset")
    void given_targetedAssetArgument_should_create_payload_with_targeted_asset() throws Exception {
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      PayloadCreateInput input =
          PayloadInputFixture.createDefaultPayloadCreateInputForCommandLine(
              List.of(domain.getId()));

      PayloadArgument targetedAssetArgument = new PayloadArgument();
      targetedAssetArgument.setKey("URL");
      targetedAssetArgument.setType(PrimitiveType.TargetedAsset);
      targetedAssetArgument.setDefaultValue("hostname");
      targetedAssetArgument.setSeparator("-u");
      input.setArguments(List.of(targetedAssetArgument));

      String response =
          mvc.perform(
                  post(PAYLOAD_URI)
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input))
                      .with(csrf()))
              .andExpect(status().is2xxSuccessful())
              .andExpect(jsonPath("$.payload_name").value("Command line payload"))
              //              .andExpect(jsonPath("$.payload_arguments]").value("targeted-asset"))
              .andReturn()
              .getResponse()
              .getContentAsString();

      assertEquals("1", JsonPath.read(response, "$.payload_arguments.length()").toString());
      assertEquals("targeted-asset", JsonPath.read(response, "$.payload_arguments[0].type"));
      InjectorContract injectorContract =
          findInjectorContractByPayloadId(JsonPath.read(response, "$.payload_id"));

      assertNotNull(injectorContract);

      ArrayNode fields = (ArrayNode) injectorContract.getConvertedContent().get("fields");
      List<JsonNode> fieldsForTargetedAsset = new ArrayList<>();
      fields.forEach(
          f -> {
            String key = f.get("key").asText();
            String type = f.get("type").asText();

            if ("URL".equals(key)) {
              assertEquals("targeted-asset", type);
              assertEquals("targeted-asset", f.get("argumentType").asText());
              fieldsForTargetedAsset.add(f);
            } else if ((CONTRACT_ELEMENT_CONTENT_KEY_TARGETED_PROPERTY + "-URL").equals(key)) {
              assertEquals("select", type);
              assertEquals("[\"hostname\"]", f.get("defaultValue").toString());
              fieldsForTargetedAsset.add(f);
            } else if ((CONTRACT_ELEMENT_CONTENT_KEY_TARGETED_ASSET_SEPARATOR + "-URL")
                .equals(key)) {
              assertEquals("text", type);
              assertEquals("-u", f.get("defaultValue").asText());
              fieldsForTargetedAsset.add(f);
            }
          });
      assertEquals(3, fieldsForTargetedAsset.size(), "Fields size should be 3");
    }
  }

  // ---- Payload Arguments ----

  @Nested
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  @DisplayName("Payload Arguments")
  class PayloadArguments {

    /**
     * Primitive argument types must generate a {@code text} contract field so they are visible and
     * editable in the inject form.
     */
    @Test
    @DisplayName(
        "Given all string-type arguments, should produce a text field in the injector contract for each")
    void given_allStringTypeArguments_should_each_produce_text_field_in_contract()
        throws Exception {
      // Arrange

      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      PayloadCreateInput input =
          PayloadInputFixture.createDefaultPayloadCreateInputForCommandLine(
              List.of(domain.getId()));
      input.setArguments(
          List.of(
              PayloadFixture.createPayloadArgument("arg_text", PrimitiveType.Text, "hello", null),
              PayloadFixture.createPayloadArgument("arg_number", PrimitiveType.Number, "42", null),
              PayloadFixture.createPayloadArgument("arg_port", PrimitiveType.Port, "8080", null),
              PayloadFixture.createPayloadArgument("arg_host", PrimitiveType.Host, "srv-01", null),
              PayloadFixture.createPayloadArgument(
                  "arg_ipv4", PrimitiveType.IPv4, "10.0.0.1", null),
              PayloadFixture.createPayloadArgument("arg_ipv6", PrimitiveType.IPv6, "::1", null),
              PayloadFixture.createPayloadArgument(
                  "arg_username", PrimitiveType.Username, "admin", null),
              PayloadFixture.createPayloadArgument(
                  "arg_cve", PrimitiveType.CVE, "CVE-2024-1234", null)));

      // Act
      String response =
          mvc.perform(
                  post(PAYLOAD_URI)
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input)))
              .andExpect(status().is2xxSuccessful())
              .andExpect(jsonPath("$.payload_arguments.length()").value(8))
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert — every argument is round-tripped with the correct type label
      assertEquals("text", JsonPath.read(response, "$.payload_arguments[0].type"));
      assertEquals("number", JsonPath.read(response, "$.payload_arguments[1].type"));
      assertEquals("port", JsonPath.read(response, "$.payload_arguments[2].type"));
      assertEquals("host", JsonPath.read(response, "$.payload_arguments[3].type"));
      assertEquals("ipv4", JsonPath.read(response, "$.payload_arguments[4].type"));
      assertEquals("ipv6", JsonPath.read(response, "$.payload_arguments[5].type"));
      assertEquals("username", JsonPath.read(response, "$.payload_arguments[6].type"));
      assertEquals("cve", JsonPath.read(response, "$.payload_arguments[7].type"));

      // Assert — every argument key produces a "text" field in the injector contract
      InjectorContract injectorContract =
          findInjectorContractByPayloadId(JsonPath.read(response, "$.payload_id"));
      assertNotNull(injectorContract);

      Set<String> argumentKeys =
          Set.of(
              "arg_text",
              "arg_number",
              "arg_port",
              "arg_host",
              "arg_ipv4",
              "arg_ipv6",
              "arg_username",
              "arg_cve");
      Map<String, String> keyToContractType = new HashMap<>();
      Map<String, String> keyToArgumentType = new HashMap<>();
      ArrayNode contractFields = (ArrayNode) injectorContract.getConvertedContent().get("fields");
      contractFields.forEach(
          f -> {
            String key = f.get("key").asText();
            if (argumentKeys.contains(key)) {
              keyToContractType.put(key, f.get("type").asText());
              keyToArgumentType.put(key, f.get("argumentType").asText());
            }
          });

      assertEquals(
          8, keyToContractType.size(), "All 8 argument keys must appear in the injector contract");
      keyToContractType.forEach(
          (key, type) ->
              assertEquals(
                  "text", type, "Argument '" + key + "' must produce a text contract field"));
      assertEquals("text", keyToArgumentType.get("arg_text"));
      assertEquals("number", keyToArgumentType.get("arg_number"));
      assertEquals("port", keyToArgumentType.get("arg_port"));
      assertEquals("host", keyToArgumentType.get("arg_host"));
      assertEquals("ipv4", keyToArgumentType.get("arg_ipv4"));
      assertEquals("ipv6", keyToArgumentType.get("arg_ipv6"));
      assertEquals("username", keyToArgumentType.get("arg_username"));
      assertEquals("cve", keyToArgumentType.get("arg_cve"));
    }

    @Test
    @DisplayName("Given argument types, should persist them on generated injector contract fields")
    void given_argumentTypes_should_propagate_to_injectorContract_fields() throws Exception {
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      // The default value of a Document-type argument now resolves within the payload's own
      // write tenant (an id of another tenant is refused like an unknown id), so it must name a
      // real document here rather than an arbitrary string.
      Document document = DocumentFixture.getDocumentJpeg();
      document.setName("payload-argument-type-" + UUID.randomUUID());
      document.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
      String documentId = documentRepository.save(document).getId();
      PayloadCreateInput input =
          PayloadInputFixture.createDefaultPayloadCreateInputForCommandLine(
              List.of(domain.getId()));
      input.setArguments(
          List.of(
              PayloadFixture.createPayloadArgument("arg_text", PrimitiveType.Text, "hello", null),
              PayloadFixture.createPayloadArgument("arg_port", PrimitiveType.Port, "8080", null),
              PayloadFixture.createPayloadArgument(
                  "arg_username", PrimitiveType.Username, "admin", null),
              PayloadFixture.createPayloadArgument(
                  "arg_targeted_asset", PrimitiveType.TargetedAsset, "hostname", "-u"),
              PayloadFixture.createPayloadArgument(
                  "arg_document", PrimitiveType.Document, documentId, null)));

      String response =
          mvc.perform(
                  post(PAYLOAD_URI)
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input)))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      InjectorContract injectorContract =
          findInjectorContractByPayloadId(JsonPath.read(response, "$.payload_id"));
      assertNotNull(injectorContract);

      Map<String, String> expectedArgumentTypes =
          Map.of(
              "arg_text", "text",
              "arg_port", "port",
              "arg_username", "username",
              "arg_targeted_asset", "targeted-asset",
              "arg_document", "document");

      Map<String, String> actualArgumentTypes = new HashMap<>();
      ArrayNode contractFields = (ArrayNode) injectorContract.getConvertedContent().get("fields");
      contractFields.forEach(
          f -> {
            String key = f.get("key").asText();
            if (expectedArgumentTypes.containsKey(key) && f.has("argumentType")) {
              actualArgumentTypes.put(key, f.get("argumentType").asText());
            }
            if ("arg_document".equals(key)) {
              assertEquals("document", f.get("type").asText());
              assertEquals(documentId, f.get("defaultValue").asText());
            }
          });

      assertEquals(expectedArgumentTypes, actualArgumentTypes);
    }

    /** Primitive argument types are persisted and returned in the payload response. */
    @Test
    @DisplayName("Given primitive arguments, should persist and return the correct type for each")
    void given_primitiveArguments_should_persist_and_return_types() throws Exception {
      // Arrange
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      PayloadCreateInput input =
          PayloadInputFixture.createDefaultPayloadCreateInputForCommandLine(
              List.of(domain.getId()));
      input.setArguments(
          List.of(
              PayloadFixture.createPayloadArgument(
                  "scan_host", PrimitiveType.Host, "192.168.1.10", null),
              PayloadFixture.createPayloadArgument(
                  "cred_user", PrimitiveType.Username, "admin", null),
              PayloadFixture.createPayloadArgument(
                  "cve_severity", PrimitiveType.Severity, "high", null)));

      // Act
      String response =
          mvc.perform(
                  post(PAYLOAD_URI)
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input)))
              .andExpect(status().is2xxSuccessful())
              .andExpect(jsonPath("$.payload_arguments.length()").value(3))
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert — primitive type is round-tripped correctly for each argument
      assertEquals("host", JsonPath.read(response, "$.payload_arguments[0].type"));
      assertEquals("username", JsonPath.read(response, "$.payload_arguments[1].type"));
      assertEquals("severity", JsonPath.read(response, "$.payload_arguments[2].type"));
    }

    /** A primitive argument still produces a plain {@code text} contract field. */
    @Test
    @DisplayName("Given a primitive argument, should produce a text field in the injector contract")
    void given_primitiveArgument_should_produce_text_field_in_contract() throws Exception {
      // Arrange

      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      PayloadCreateInput input =
          PayloadInputFixture.createDefaultPayloadCreateInputForCommandLine(
              List.of(domain.getId()));
      input.setArguments(
          List.of(
              PayloadFixture.createPayloadArgument(
                  "scan_result", PrimitiveType.Host, "srv-01", null)));

      // Act
      String response =
          mvc.perform(
                  post(PAYLOAD_URI)
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input)))
              .andExpect(status().is2xxSuccessful())
              .andExpect(jsonPath("$.payload_arguments[0].type").value("host"))
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert — contract field type is still "text"; default value is preserved
      InjectorContract injectorContract =
          findInjectorContractByPayloadId(JsonPath.read(response, "$.payload_id"));
      assertNotNull(injectorContract);

      JsonNode scanField = null;
      ArrayNode contractFields = (ArrayNode) injectorContract.getConvertedContent().get("fields");
      for (JsonNode f : contractFields) {
        if ("scan_result".equals(f.get("key").asText())) {
          scanField = f;
          break;
        }
      }
      assertNotNull(scanField, "Contract must contain a field for 'scan_result'");
      assertEquals("text", scanField.get("type").asText());
      assertEquals("srv-01", scanField.get("defaultValue").asText());
      assertEquals("host", scanField.get("argumentType").asText());
    }
  }

  @Nested
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  @DisplayName("Logging expectation in the payload contract")
  class LoggingExpectationInContract {

    private String originalDevFeatures;

    @BeforeEach
    void saveDevFeatures() {
      originalDevFeatures = openAEVConfig.getEnabledDevFeatures();
    }

    @AfterEach
    void restoreDevFeatures() {
      // The config bean is shared by the Spring context: restore the flags of the test profile
      openAEVConfig.setEnabledDevFeatures(originalDevFeatures);
      Optional.ofNullable(cacheManager.getCache("global")).ifPresent(Cache::clear);
    }

    @ParameterizedTest(name = "flag enabled: {0}")
    @ValueSource(booleans = {true, false})
    @DisplayName("given a payload expecting logging should offer it only while the flag is on")
    void given_payload_expecting_logging_should_offer_it_only_while_flag_is_on(boolean flagOn)
        throws Exception {
      // Arrange
      openAEVConfig.setEnabledDevFeatures(
          flagOn ? PreviewFeature.LOGGING_EXPECTATION.getValue() : "");
      Optional.ofNullable(cacheManager.getCache("global")).ifPresent(Cache::clear);
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      PayloadCreateInput input =
          PayloadInputFixture.createDefaultPayloadCreateInputForCommandLine(
              List.of(domain.getId()));
      input.setExpectations(
          new BaseInjectExpectation.EXPECTATION_TYPE[] {
            BaseInjectExpectation.EXPECTATION_TYPE.DETECTION,
            BaseInjectExpectation.EXPECTATION_TYPE.LOGGING
          });

      // Act
      String response =
          mvc.perform(
                  post(PAYLOAD_URI)
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input)))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      InjectorContract injectorContract =
          findInjectorContractByPayloadId(JsonPath.read(response, "$.payload_id"));
      assertNotNull(injectorContract);
      JsonNode expectationsField = null;
      for (JsonNode field : injectorContract.getConvertedContent().get("fields")) {
        if ("expectations".equals(field.path("key").asText())) {
          expectationsField = field;
        }
      }
      assertNotNull(expectationsField, "Contract must contain the expectations field");
      Optional<JsonNode> logging = Optional.empty();
      for (JsonNode expectation : expectationsField.get("availableExpectations")) {
        if ("LOGGING".equals(expectation.path("expectation_type").asText())) {
          logging = Optional.of(expectation);
        }
      }
      assertEquals(flagOn, logging.isPresent());
      logging.ifPresent(
          expectation -> assertTrue(expectation.path("expectation_is_predefined").asBoolean()));
    }
  }

  @Nested
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_PAYLOADS},
      autoJoinDefaultTenant = true)
  @DisplayName("Logging expectation on payload upsert")
  class LoggingExpectationOnUpsert {

    private static final BaseInjectExpectation.EXPECTATION_TYPE[] DETECTION_AND_PREVENTION = {
      BaseInjectExpectation.EXPECTATION_TYPE.DETECTION,
      BaseInjectExpectation.EXPECTATION_TYPE.PREVENTION
    };
    private static final BaseInjectExpectation.EXPECTATION_TYPE[] WITH_LOGGING = {
      BaseInjectExpectation.EXPECTATION_TYPE.DETECTION,
      BaseInjectExpectation.EXPECTATION_TYPE.PREVENTION,
      BaseInjectExpectation.EXPECTATION_TYPE.LOGGING
    };

    private String originalDevFeatures;

    @BeforeEach
    void saveDevFeatures() {
      originalDevFeatures = openAEVConfig.getEnabledDevFeatures();
    }

    @AfterEach
    void restoreDevFeatures() {
      // The config bean is shared by the Spring context: restore the flags of the test profile
      setLoggingFeature(originalDevFeatures);
    }

    private void setLoggingFeature(String devFeatures) {
      openAEVConfig.setEnabledDevFeatures(devFeatures);
      Optional.ofNullable(cacheManager.getCache("global")).ifPresent(Cache::clear);
    }

    private void setLoggingFeature(boolean on) {
      setLoggingFeature(on ? PreviewFeature.LOGGING_EXPECTATION.getValue() : "");
    }

    private PayloadUpsertInput upsertInput(
        String externalId, BaseInjectExpectation.EXPECTATION_TYPE[] expectations) {
      PayloadUpsertInput input = PayloadInputFixture.getDefaultCommandPayloadUpsertInput(Set.of());
      input.setExternalId(externalId);
      input.setExpectations(expectations);
      Map<BaseInjectExpectation.EXPECTATION_TYPE, List<SecurityPlatform.SECURITY_PLATFORM_TYPE>>
          platforms = new HashMap<>();
      for (BaseInjectExpectation.EXPECTATION_TYPE type : expectations) {
        platforms.put(type, List.of(SecurityPlatform.SECURITY_PLATFORM_TYPE.SIEM));
      }
      input.setExpectedSecurityPlatforms(platforms);
      return input;
    }

    private String upsert(PayloadUpsertInput input) throws Exception {
      String response =
          mvc.perform(
                  post(PAYLOAD_URI + "/upsert")
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input))
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();
      return JsonPath.read(response, "$.payload_id");
    }

    /** An inject storing the contract's expectations, Logging left out as a user can do. */
    private String persistInjectStoringDetectionAndPrevention(InjectorContract contract) {
      ArrayNode expectations = objectMapper.createArrayNode();
      injectorContractContentUtils.getPredefinedExpectationNodes(contract).stream()
          .filter(node -> !"LOGGING".equals(node.path("expectation_type").asText()))
          .forEach(node -> expectations.add(node.deepCopy()));
      Inject inject = InjectFixture.createInject(contract, "Inject");
      inject.setContent(objectMapper.createObjectNode().set("expectations", expectations));
      return tenantScopedTransaction.execute(
          io.openaev.context.TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
          () -> injectRepository.save(inject).getId());
    }

    private Set<String> injectExpectationTypes(String injectId) {
      JsonNode expectations =
          tenantScopedTransaction
              .execute(
                  io.openaev.context.TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
                  () -> injectRepository.findById(injectId).orElseThrow().getContent())
              .get("expectations");
      Set<String> types = new HashSet<>();
      expectations.forEach(node -> types.add(node.path("expectation_type").asText()));
      return types;
    }

    private boolean contractOffersLogging(String payloadId) {
      return Arrays.asList(
              injectorContractContentUtils.getPredefinedExpectations(
                  findInjectorContractByPayloadId(payloadId)))
          .contains(BaseInjectExpectation.EXPECTATION_TYPE.LOGGING);
    }

    private Payload findPayload(String payloadId) {
      return tenantScopedTransaction.execute(
          io.openaev.context.TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
          () -> payloadRepository.findById(payloadId).orElseThrow());
    }

    @Test
    @DisplayName("Should add Logging to the injects when the contract newly offers it")
    void given_contractNewlyOfferingLogging_should_addLoggingToInjects() throws Exception {
      // Arrange
      setLoggingFeature(true);
      String externalId = "logging-upsert-" + UUID.randomUUID();
      String payloadId = upsert(upsertInput(externalId, DETECTION_AND_PREVENTION));
      String injectId =
          persistInjectStoringDetectionAndPrevention(findInjectorContractByPayloadId(payloadId));

      // Act
      upsert(upsertInput(externalId, WITH_LOGGING));

      // Assert
      assertEquals(Set.of("DETECTION", "PREVENTION", "LOGGING"), injectExpectationTypes(injectId));
      assertTrue(
          Arrays.asList(findPayload(payloadId).getExpectations())
              .contains(BaseInjectExpectation.EXPECTATION_TYPE.LOGGING));
      assertTrue(contractOffersLogging(payloadId));
    }

    @Test
    @DisplayName("Should not give Logging back to an inject whose user removed it")
    void given_contractAlreadyOfferingLogging_should_leaveInjectsUntouched() throws Exception {
      // Arrange
      setLoggingFeature(true);
      String externalId = "logging-upsert-" + UUID.randomUUID();
      String payloadId = upsert(upsertInput(externalId, WITH_LOGGING));
      String injectId =
          persistInjectStoringDetectionAndPrevention(findInjectorContractByPayloadId(payloadId));

      // Act
      upsert(upsertInput(externalId, WITH_LOGGING));

      // Assert
      assertEquals(Set.of("DETECTION", "PREVENTION"), injectExpectationTypes(injectId));
    }

    @Test
    @DisplayName("Should store no Logging while the preview feature is off")
    void given_featureOff_should_storePayloadAndContractWithoutLogging() throws Exception {
      // Arrange
      setLoggingFeature(false);
      String externalId = "logging-upsert-" + UUID.randomUUID();
      String payloadId = upsert(upsertInput(externalId, DETECTION_AND_PREVENTION));
      String injectId =
          persistInjectStoringDetectionAndPrevention(findInjectorContractByPayloadId(payloadId));

      // Act
      upsert(upsertInput(externalId, WITH_LOGGING));

      // Assert
      Payload payload = findPayload(payloadId);
      assertEquals(Set.of(DETECTION_AND_PREVENTION), Set.of(payload.getExpectations()));
      assertFalse(
          payload
              .getExpectedSecurityPlatforms()
              .containsKey(BaseInjectExpectation.EXPECTATION_TYPE.LOGGING));
      assertFalse(contractOffersLogging(payloadId));
      assertEquals(Set.of("DETECTION", "PREVENTION"), injectExpectationTypes(injectId));
    }

    @Test
    @DisplayName("Should add Logging at the first sync after the preview feature is turned on")
    void given_upsertedWhileFeatureOff_should_addLoggingAtNextSyncWithFeatureOn() throws Exception {
      // Arrange
      setLoggingFeature(false);
      String externalId = "logging-upsert-" + UUID.randomUUID();
      String payloadId = upsert(upsertInput(externalId, WITH_LOGGING));
      String injectId =
          persistInjectStoringDetectionAndPrevention(findInjectorContractByPayloadId(payloadId));
      setLoggingFeature(true);

      // Act
      upsert(upsertInput(externalId, WITH_LOGGING));

      // Assert
      assertEquals(Set.of("DETECTION", "PREVENTION", "LOGGING"), injectExpectationTypes(injectId));
    }
  }

  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  @DisplayName("Update Executable Payload")
  void updateExecutablePayload() throws Exception {

    Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
    PayloadCreateInput createInput =
        PayloadInputFixture.createDefaultPayloadCreateInputForExecutable(List.of(domain.getId()));
    createInput.setExecutableFile(EXECUTABLE_FILE.getId());

    String response =
        mvc.perform(
                post(PAYLOAD_URI)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(createInput))
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andExpect(jsonPath("$.payload_name").value("My Executable Payload"))
            .andExpect(jsonPath("$.payload_platforms.[0]").value("Linux"))
            .andExpect(
                jsonPath("$.payload_execution_arch")
                    .value(Payload.PAYLOAD_EXECUTION_ARCH.x86_64.name()))
            .andReturn()
            .getResponse()
            .getContentAsString();

    var payloadId = JsonPath.read(response, "$.payload_id");

    PayloadUpdateInput updateInput =
        PayloadInputFixture.getDefaultExecutablePayloadUpdateInput(List.of(domain.getId()));
    updateInput.setExecutableFile(EXECUTABLE_FILE.getId());

    mvc.perform(
            put(PAYLOAD_URI + "/" + payloadId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(updateInput))
                .with(csrf()))
        .andExpect(status().is2xxSuccessful())
        .andExpect(jsonPath("$.payload_name").value("My Updated Executable Payload"))
        .andExpect(jsonPath("$.payload_platforms.[0]").value("MacOS"))
        .andExpect(
            jsonPath("$.payload_execution_arch")
                .value(Payload.PAYLOAD_EXECUTION_ARCH.arm64.name()));
  }

  @Test
  @DisplayName("Updating an Executed Payload with null as arch should fail")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void updateExecutablePayloadWithoutArch() throws Exception {
    Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
    PayloadCreateInput createInput =
        PayloadInputFixture.createDefaultPayloadCreateInputForExecutable(List.of(domain.getId()));
    createInput.setExecutableFile(EXECUTABLE_FILE.getId());

    String response =
        mvc.perform(
                post(PAYLOAD_URI)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(createInput))
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    var payloadId = JsonPath.read(response, "$.payload_id");

    PayloadUpdateInput updateInput =
        PayloadInputFixture.getDefaultExecutablePayloadUpdateInput(List.of(domain.getId()));
    updateInput.setExecutableFile(EXECUTABLE_FILE.getId());
    updateInput.setExecutionArch(Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES);

    mvc.perform(
            put(PAYLOAD_URI + "/" + payloadId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(updateInput))
                .with(csrf()))
        .andExpect(status().isBadRequest())
        .andExpect(
            result -> {
              String errorMessage = result.getResolvedException().getMessage();
              assertTrue(errorMessage.contains("Executable architecture must be x86_64 or arm64"));
            });
  }

  @Test
  @DisplayName("Updating a Payload no Executable without arch should set ALL_ARCHITECTURES")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void updatePayloadNoExecutableWithoutArch() throws Exception {
    Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();

    PayloadCreateInput createInput =
        PayloadInputFixture.createDefaultPayloadCreateInputForCommandLine(List.of(domain.getId()));

    String response =
        mvc.perform(
                post(PAYLOAD_URI)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(createInput))
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    var payloadId = JsonPath.read(response, "$.payload_id");

    PayloadUpdateInput updateInput =
        PayloadInputFixture.getDefaultCommandPayloadUpdateInput(List.of(domain.getId()));
    updateInput.setExecutableFile(EXECUTABLE_FILE.getId());

    mvc.perform(
            put(PAYLOAD_URI + "/" + payloadId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(updateInput))
                .with(csrf()))
        .andExpect(status().is2xxSuccessful())
        .andExpect(jsonPath("$.payload_name").value("Updated Command line payload"))
        .andExpect(jsonPath("$.payload_platforms.[0]").value("MacOS"))
        .andExpect(
            jsonPath("$.payload_execution_arch")
                .value(Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES.name()));
  }

  @Test
  @DisplayName("Update Payload with output parser")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void
      given_payload_update_input_with_output_parsers_should_return_updated_payloadd_with_output_parsers()
          throws Exception {

    Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
    PayloadCreateInput createInput =
        PayloadInputFixture.createDefaultPayloadCreateInputForCommandLine(List.of(domain.getId()));

    String response =
        mvc.perform(
                post(PAYLOAD_URI)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(createInput))
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    var payloadId = JsonPath.read(response, "$.payload_id");

    PayloadUpdateInput updateInput =
        PayloadInputFixture.getDefaultCommandPayloadUpdateInputWithOutputParser(
            List.of(domain.getId()));

    mvc.perform(
            put(PAYLOAD_URI + "/" + payloadId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(updateInput))
                .with(csrf()))
        .andExpect(status().is2xxSuccessful())
        .andExpect(jsonPath("$.payload_name").value("Updated Command line payload"))
        .andExpect(
            jsonPath("$.payload_output_parsers[0].output_parser_mode")
                .value(ParserMode.STDOUT.name()))
        .andExpect(
            jsonPath("$.payload_output_parsers[0].output_parser_type")
                .value(ParserType.REGEX.name()))
        .andExpect(
            jsonPath(
                    "$.payload_output_parsers[0].output_parser_contract_output_elements[0].contract_output_element_rule")
                .value("rule"))
        .andExpect(
            jsonPath(
                    "$.payload_output_parsers[0].output_parser_contract_output_elements[0].contract_output_element_key")
                .value("IPV6"));
  }

  @Test
  @DisplayName("Update Payload with detection remediations")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void
      given_payload_update_input_with_detection_remediations_should_return_updated_payload_with_detection_remediations()
          throws Exception {
    when(enterpriseEditionService.isEnterpriseLicenseInactive(any())).thenReturn(false);

    Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
    PayloadCreateInput createInput =
        PayloadInputFixture.createDefaultPayloadCreateInputForCommandLine(List.of(domain.getId()));

    String response =
        mvc.perform(
                post(PAYLOAD_URI)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(createInput))
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andExpect(jsonPath("$.payload_detection_remediations.length()").value(0))
            .andReturn()
            .getResponse()
            .getContentAsString();

    var payloadId = JsonPath.read(response, "$.payload_id");

    PayloadUpdateInput updateInput =
        PayloadInputFixture.getDefaultPayloadUpdateInputWithDetectionRemediation(
            List.of(domain.getId()), securityPlatformIds);

    mvc.perform(
            put(PAYLOAD_URI + "/" + payloadId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(updateInput))
                .with(csrf()))
        .andExpect(status().is2xxSuccessful())
        .andExpect(jsonPath("$.payload_detection_remediations.length()").value(3));
    ;
  }

  @Test
  @DisplayName("Upsert architecture of a Payload")
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_PAYLOADS},
      autoJoinDefaultTenant = true)
  void upsertCommandPayloadToValidateArchitecture() throws Exception {
    Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
    Payload defaultCommand = PayloadFixture.createDefaultCommand();
    defaultCommand.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    Payload payload = payloadRepository.save(defaultCommand);
    payload.setExternalId("external-id");

    // -- Without property architecture
    PayloadUpsertInput upsertInput =
        PayloadInputFixture.getDefaultCommandPayloadUpsertInput(Set.of(domain));
    upsertInput.setExternalId(payload.getExternalId());
    mvc.perform(
            post(PAYLOAD_URI + "/upsert")
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(upsertInput))
                .with(csrf()))
        .andExpect(status().isOk())
        .andExpect(
            jsonPath("$.payload_execution_arch")
                .value(Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES.name()));

    // -- With property architecture and null value
    upsertInput.setExecutionArch(null);
    mvc.perform(
            post(PAYLOAD_URI + "/upsert")
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(upsertInput))
                .with(csrf()))
        .andExpect(status().isBadRequest())
        .andExpect(
            result -> {
              String errorMessage = result.getResolvedException().getMessage();
              assertTrue(errorMessage.contains("Payload architecture cannot be null"));
            });
  }

  @Test
  @DisplayName("Upsert leaves a catalogue version of the same external ID alone")
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_PAYLOADS},
      autoJoinDefaultTenant = true)
  void given_catalogueVersionWithSameExternalId_should_upsertAPayloadOfItsOwn() throws Exception {
    // Arrange
    Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
    Payload catalogueVersion = PayloadFixture.createDefaultCommand();
    catalogueVersion.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    catalogueVersion.setExternalId("shared-external-id");
    catalogueVersion.setVersion(Payload.FIRST_VERSION);
    catalogueVersion.getIdentity().setRepository("filigran/openaev-payloads");
    catalogueVersion = payloadRepository.save(catalogueVersion);
    PayloadUpsertInput upsertInput =
        PayloadInputFixture.getDefaultCommandPayloadUpsertInput(Set.of(domain));
    upsertInput.setExternalId("shared-external-id");

    // Act
    String response =
        mvc.perform(
                post(PAYLOAD_URI + "/upsert")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(upsertInput))
                    .with(csrf()))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // Assert
    assertNotEquals(catalogueVersion.getId(), JsonPath.read(response, "$.payload_id"));
  }

  @Test
  @DisplayName("Upsert Payload with output parser")
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_PAYLOADS},
      autoJoinDefaultTenant = true)
  void
      given_payload_upsert_input_with_output_parsers_should_return_updated_payload_with_output_parsers()
          throws Exception {

    Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
    PayloadCreateInput input =
        PayloadInputFixture.createDefaultPayloadCreateInputWithOutputParser(
            List.of(domain.getId()));

    mvc.perform(
            post(PAYLOAD_URI)
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(input))
                .with(csrf()))
        .andExpect(status().is2xxSuccessful());

    PayloadUpsertInput upsertInput =
        PayloadInputFixture.getDefaultCommandPayloadUpsertInputWithOutputParser(Set.of(domain));
    upsertInput.setExternalId("external-id");

    mvc.perform(
            post(PAYLOAD_URI + "/upsert")
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(upsertInput))
                .with(csrf()))
        .andExpect(status().isOk())
        .andExpect(
            jsonPath("$.payload_output_parsers[0].output_parser_mode")
                .value(ParserMode.STDOUT.name()))
        .andExpect(
            jsonPath("$.payload_output_parsers[0].output_parser_type")
                .value(ParserType.REGEX.name()))
        .andExpect(
            jsonPath(
                    "$.payload_output_parsers[0].output_parser_contract_output_elements[0].contract_output_element_rule")
                .value("regex xPath"))
        .andExpect(
            jsonPath(
                    "$.payload_output_parsers[0].output_parser_contract_output_elements[0].contract_output_element_key")
                .value("username"))
        .andExpect(
            jsonPath(
                    "$.payload_output_parsers[0].output_parser_contract_output_elements[0].contract_output_element_regex_groups[0].regex_group_field")
                .value("username"))
        .andExpect(
            jsonPath(
                    "$.payload_output_parsers[0].output_parser_contract_output_elements[0].contract_output_element_regex_groups[0].regex_group_index_values")
                .value("$1"));
  }

  @Test
  @DisplayName("Upsert Payload with detection remediations")
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_PAYLOADS},
      autoJoinDefaultTenant = true)
  void
      given_payload_upsert_input_with_detection_remediation_should_return_updated_payload_with_detection_remediations()
          throws Exception {
    when(enterpriseEditionService.isEnterpriseLicenseInactive(any())).thenReturn(false);

    Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
    PayloadCreateInput input =
        PayloadInputFixture.createDefaultPayloadCreateInputForCommandLine(List.of(domain.getId()));

    mvc.perform(
            post(PAYLOAD_URI)
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(input))
                .with(csrf()))
        .andExpect(status().is2xxSuccessful())
        .andExpect(jsonPath("$.payload_detection_remediations.length()").value(0));

    PayloadUpsertInput upsertInput =
        PayloadInputFixture.getDefaultCommandPayloadUpsertInputWithDetectionRemediations(
            Set.of(domain), securityPlatformIds);
    upsertInput.setExternalId("external-id");

    mvc.perform(
            post(PAYLOAD_URI + "/upsert")
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(upsertInput))
                .with(csrf()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.payload_detection_remediations.length()").value(3));
  }

  // -- CHECK CLEANUP AND EXECUTOR --

  @Test
  @DisplayName("Creating Command Line payload with both set executor and content should succeed")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void createCommandLinePayloadWithBothSetExecutorAndContent() throws Exception {

    Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
    PayloadCreateInput createInput =
        PayloadInputFixture.createDefaultPayloadCreateInputForCommandLine(List.of(domain.getId()));

    createInput.setExecutor("sh");
    createInput.setExecutor("echo hello world");

    mvc.perform(
            post(PAYLOAD_URI)
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(createInput))
                .with(csrf()))
        .andExpect(status().isOk());
  }

  @Test
  @DisplayName(
      "Creating Command Line payload with both null cleanup executor and command should succeed")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void createCommandLinePayloadWithBothNullCleanupExecutorAndCommand() throws Exception {

    Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
    PayloadCreateInput createInput =
        PayloadInputFixture.createDefaultPayloadCreateInputForCommandLine(List.of(domain.getId()));

    createInput.setCleanupExecutor(null);
    createInput.setCleanupCommand(null);

    mvc.perform(
            post(PAYLOAD_URI)
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(createInput))
                .with(csrf()))
        .andExpect(status().isOk());
  }

  @Test
  @DisplayName(
      "Creating Command Line payload with both set cleanup executor and command should succeed")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void createCommandLinePayloadWithBothSetCleanupExecutorAndCommand() throws Exception {

    Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
    PayloadCreateInput createInput =
        PayloadInputFixture.createDefaultPayloadCreateInputForCommandLine(List.of(domain.getId()));

    createInput.setCleanupExecutor("sh");
    createInput.setCleanupCommand("cleanup this mess");

    mvc.perform(
            post(PAYLOAD_URI)
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(createInput))
                .with(csrf()))
        .andExpect(status().isOk());
  }

  @Test
  @DisplayName(
      "Creating Command Line payload with only set cleanup executor and null command should fail")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void createCommandLinePayloadWithOnlySetCleanupExecutorAndNullCommand() throws Exception {

    Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
    PayloadCreateInput createInput =
        PayloadInputFixture.createDefaultPayloadCreateInputForCommandLine(List.of(domain.getId()));

    createInput.setCleanupExecutor("sh");
    createInput.setCleanupCommand(null);

    mvc.perform(
            post(PAYLOAD_URI)
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(createInput))
                .with(csrf()))
        .andExpect(status().isConflict());
  }

  @Test
  @DisplayName(
      "Creating Command Line payload with only set cleanup command and null executor should fail")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void createCommandLinePayloadWithOnlySetCommandAndNullExecutor() throws Exception {

    Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
    PayloadCreateInput createInput =
        PayloadInputFixture.createDefaultPayloadCreateInputForCommandLine(List.of(domain.getId()));

    createInput.setCleanupExecutor(null);
    createInput.setCleanupCommand("cleanup this mess");

    mvc.perform(
            post(PAYLOAD_URI)
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(createInput))
                .with(csrf()))
        .andExpect(status().isConflict());
  }

  @Test
  @DisplayName(
      "Updating Command Line payload with only set cleanup command and null executor should fail")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void updateCommandLinePayloadWithOnlySetCommandAndNullExecutor() throws Exception {

    Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
    PayloadCreateInput createInput =
        PayloadInputFixture.createDefaultPayloadCreateInputForCommandLine(List.of(domain.getId()));

    createInput.setCleanupExecutor(null);
    createInput.setCleanupCommand(null);

    String response =
        mvc.perform(
                post(PAYLOAD_URI)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(createInput))
                    .with(csrf()))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    var payloadId = JsonPath.read(response, "$.payload_id");

    PayloadUpdateInput updateInput = new PayloadUpdateInput();
    updateInput.setName("updated command line payload");
    updateInput.setContent("echo world again");
    updateInput.setExecutor("sh");
    updateInput.setDomainIds(List.of(domain.getId()));
    updateInput.setPlatforms(new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Linux});

    updateInput.setCleanupCommand("cleanup this mess");

    mvc.perform(
            put(PAYLOAD_URI + "/" + payloadId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(updateInput))
                .with(csrf()))
        .andExpect(status().isConflict());
  }

  @Test
  @DisplayName(
      "Duplicating a Community and Verified Payload should result in a Manual and Unverified Payload")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void duplicateExecutablePayload() throws Exception {

    Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
    PayloadCreateInput createInput =
        PayloadInputFixture.createDefaultPayloadCreateInputForExecutable(List.of(domain.getId()));
    createInput.setExecutableFile(EXECUTABLE_FILE.getId());
    createInput.setSource(Payload.PAYLOAD_SOURCE.COMMUNITY);
    createInput.setStatus(Payload.PAYLOAD_STATUS.VERIFIED);

    String createdPayload =
        mvc.perform(
                post(PAYLOAD_URI)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(createInput))
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andExpect(jsonPath("$.payload_name").value("My Executable Payload"))
            .andExpect(jsonPath("$.payload_platforms.[0]").value("Linux"))
            .andExpect(
                jsonPath("$.payload_execution_arch")
                    .value(Payload.PAYLOAD_EXECUTION_ARCH.x86_64.name()))
            .andExpect(jsonPath("$.payload_source").value("COMMUNITY"))
            .andExpect(jsonPath("$.payload_status").value("VERIFIED"))
            .andReturn()
            .getResponse()
            .getContentAsString();

    var payloadId = JsonPath.read(createdPayload, "$.payload_id");

    mvc.perform(post(PAYLOAD_URI + "/" + payloadId + "/duplicate").with(csrf()))
        .andExpect(status().is2xxSuccessful())
        .andExpect(jsonPath("$.payload_name").value("My Executable Payload (duplicate)"))
        .andExpect(jsonPath("$.payload_platforms.[0]").value("Linux"))
        .andExpect(
            jsonPath("$.payload_execution_arch")
                .value(Payload.PAYLOAD_EXECUTION_ARCH.x86_64.name()))
        .andExpect(jsonPath("$.payload_source").value("MANUAL"))
        .andExpect(jsonPath("$.payload_status").value("UNVERIFIED"));
  }

  @Test
  @DisplayName("Process Deprecated Payloads")
  @WithMockUser(isAdmin = true)
  @Transactional
  void processDeprecatedPayloads() throws Exception {
    // Ensure the mock user is a member of the default tenant for the tenant-scoped collector
    // registration endpoint.
    tenantRepository.addUserToTenant(
        testUserHolder.get().getId(), io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID);
    tenantMembershipCacheManager.evict(
        testUserHolder.get().getId(), io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID);

    String collectorId = "039eee9b-b95d-4b11-95bb-a9ac233f1738";
    CollectorCreateInput collectorCreateInput = new CollectorCreateInput();
    collectorCreateInput.setId(collectorId);
    collectorCreateInput.setName("My Collector");
    collectorCreateInput.setType("openaev_atomic_red_team");

    MockMultipartFile inputMultipart =
        new MockMultipartFile(
            "input",
            null,
            "application/json",
            objectMapper.writeValueAsString(collectorCreateInput).getBytes());

    mvc.perform(
            multipart(
                    "/api/tenants/"
                        + io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID
                        + "/collectors")
                .file(inputMultipart)
                .with(csrf()))
        .andExpect(status().is2xxSuccessful());

    Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();

    PayloadUpsertInput payloadUpsertInput1 =
        PayloadInputFixture.getDefaultCommandPayloadUpsertInput(Set.of(domain));
    payloadUpsertInput1.setCollector(collectorId);
    payloadUpsertInput1.setExternalId("54e03fc3-e906-4b8e-865a-972e3e339d60");

    PayloadUpsertInput payloadUpsertInput2 =
        PayloadInputFixture.getDefaultCommandPayloadUpsertInput(Set.of(domain));
    payloadUpsertInput2.setName("Command Payload 2");
    payloadUpsertInput2.setCollector(collectorId);
    payloadUpsertInput2.setExternalId("7a1ecc3c-3201-45cb-9a93-58405c0a680d");

    String upsertedPayload1 =
        mvc.perform(
                post(PAYLOAD_URI + "/upsert")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(payloadUpsertInput1))
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    String upsertedPayload2 =
        mvc.perform(
                post(PAYLOAD_URI + "/upsert")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(payloadUpsertInput2))
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();
    String payloadId1 = JsonPath.read(upsertedPayload1, "$.payload_id");
    String payloadId2 = JsonPath.read(upsertedPayload2, "$.payload_id");

    PayloadsDeprecateInput payloadsDeprecateInput =
        new PayloadsDeprecateInput(collectorId, List.of(payloadUpsertInput2.getExternalId()));

    mvc.perform(
            post(PAYLOAD_URI + "/deprecate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(payloadsDeprecateInput))
                .with(csrf()))
        .andExpect(status().is2xxSuccessful());

    mvc.perform(get(PAYLOAD_URI + "/" + payloadId1).with(csrf()))
        .andExpect(status().is2xxSuccessful())
        .andExpect(jsonPath("$.payload_name").value("My Command Payload"))
        .andExpect(jsonPath("$.payload_collector_type").value(collectorCreateInput.getType()))
        .andExpect(jsonPath("$.payload_status").value("DEPRECATED"));

    mvc.perform(get(PAYLOAD_URI + "/" + payloadId2).with(csrf()))
        .andExpect(status().is2xxSuccessful())
        .andExpect(jsonPath("$.payload_name").value("Command Payload 2"))
        .andExpect(jsonPath("$.payload_collector_type").value(collectorCreateInput.getType()))
        .andExpect(jsonPath("$.payload_status").value("UNVERIFIED"));
  }

  @Nested
  @DisplayName("Tenant Isolation")
  @WithMockUser(
      withCapabilities = {
        Capability.MANAGE_PAYLOADS,
        Capability.ACCESS_PAYLOADS,
        Capability.DELETE_PAYLOADS
      })
  @org.springframework.transaction.annotation.Transactional
  class TenantIsolation {

    /**
     * Creates a payload directly in the given tenant via native SQL, bypassing the creation service
     * which requires injector integration to be registered for the tenant.
     */
    private String createPayloadInTenant(Tenant tenant, String name) {
      String payloadId = UUID.randomUUID().toString();
      entityManager
          .createNativeQuery(
              "INSERT INTO payload_identities (payload_identity_id, tenant_id, payload_source)"
                  + " VALUES (:id, :tenantId, 'MANUAL')")
          .setParameter("id", payloadId)
          .setParameter("tenantId", tenant.getId())
          .executeUpdate();
      entityManager
          .createNativeQuery(
              "INSERT INTO payloads (payload_id, payload_type, payload_name, payload_status, tenant_id, payload_identity, payload_version, payload_created_at, payload_updated_at) "
                  + "VALUES (:id, 'Command', :name, 'VERIFIED', :tenantId, :id, '1.0.0', now(), now())")
          .setParameter("id", payloadId)
          .setParameter("name", name)
          .setParameter("tenantId", tenant.getId())
          .executeUpdate();
      entityManager.flush();
      entityManager.clear();
      return payloadId;
    }

    @Test
    @Disabled
    @DisplayName("Payload created in tenant X should NOT be readable from tenant Y")
    void given_payloadInTenantX_should_notBeReadableFromTenantY() throws Exception {
      Tenant tenantX =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant X", Set.of(Capability.MANAGE_PAYLOADS, Capability.ACCESS_PAYLOADS));
      Tenant tenantY =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant Y", Set.of(Capability.ACCESS_PAYLOADS));

      String payloadId = createPayloadInTenant(tenantX, "IsolationReadTest");

      int responseStatus =
          mvc.perform(
                  get("/api/tenants/" + tenantY.getId() + "/payloads/" + payloadId)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andReturn()
              .getResponse()
              .getStatus();

      assertThat(responseStatus).isEqualTo(HttpStatus.NOT_FOUND.value());
    }

    @Test
    @Disabled
    @DisplayName("Payload created in tenant X should be readable from tenant X")
    void given_payloadInTenantX_should_beReadableFromTenantX() throws Exception {
      Tenant tenantX =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant X", Set.of(Capability.MANAGE_PAYLOADS, Capability.ACCESS_PAYLOADS));

      String payloadId = createPayloadInTenant(tenantX, "IsolationSameTenantTest");

      mvc.perform(
              get("/api/tenants/" + tenantX.getId() + "/payloads/" + payloadId)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isOk());
    }

    @Test
    @DisplayName("Payload search in tenant Y should NOT return payloads from tenant X")
    void given_payloadInTenantX_should_notAppearInTenantYSearch() throws Exception {
      Tenant tenantX =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant X", Set.of(Capability.MANAGE_PAYLOADS, Capability.ACCESS_PAYLOADS));
      Tenant tenantY =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant Y", Set.of(Capability.ACCESS_PAYLOADS));

      createPayloadInTenant(tenantX, "CrossTenantPayloadSearch");

      SearchPaginationInput searchInput =
          PaginationFixture.simpleTextSearch("CrossTenantPayloadSearch");

      String searchResponse =
          mvc.perform(
                  post("/api/tenants/" + tenantY.getId() + "/payloads/search")
                      .content(asJsonString(searchInput))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      assertEquals(Integer.valueOf(0), JsonPath.read(searchResponse, "$.totalElements"));
    }

    @Test
    @Disabled
    @DisplayName("Payload created in tenant X should NOT be deletable from tenant Y")
    void given_payloadInTenantX_should_notBeDeletableFromTenantY() throws Exception {
      Tenant tenantX =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant X", Set.of(Capability.MANAGE_PAYLOADS, Capability.ACCESS_PAYLOADS));
      Tenant tenantY =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant Y", Set.of(Capability.DELETE_PAYLOADS, Capability.ACCESS_PAYLOADS));

      String payloadId = createPayloadInTenant(tenantX, "IsolationDeleteTest");

      int responseStatus =
          mvc.perform(
                  delete("/api/tenants/" + tenantY.getId() + "/payloads/" + payloadId).with(csrf()))
              .andReturn()
              .getResponse()
              .getStatus();

      assertThat(responseStatus).isEqualTo(HttpStatus.NOT_FOUND.value());
    }
  }
}
