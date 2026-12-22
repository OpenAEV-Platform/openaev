package io.openaev.api.threat_arsenal;

import static io.openaev.rest.atomic_testing.AtomicTestingApi.ATOMIC_TESTING_URI;
import static io.openaev.service.UserService.buildAuthenticationToken;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static io.openaev.utils.StringUtils.DUPLICATE_SUFFIX;
import static io.openaev.utils.fixtures.payload_fixture.ContractOutputElementInputFixture.createDefaultContractOutputElementInputIPV6;
import static io.openaev.utils.fixtures.payload_fixture.OutputParserInputFixture.createDefaultOutputParseInput;
import static io.openaev.utils.fixtures.payload_fixture.RegexGroupInputFixture.createDefaultRegexGroupInputIPV6;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.api.threat_arsenal.dto.ThreatArsenalActionCreateInput;
import io.openaev.api.threat_arsenal.dto.ThreatArsenalActionUpdateInput;
import io.openaev.api.threat_arsenal.dto.ThreatArsenalRemediationInput;
import io.openaev.config.OpenAEVConfig;
import io.openaev.database.model.*;
import io.openaev.database.model.Tag;
import io.openaev.database.model.guidance.GuidanceAuthor;
import io.openaev.database.model.guidance.GuidanceContent;
import io.openaev.database.model.guidance.GuidanceReference;
import io.openaev.database.model.guidance.GuidanceStep;
import io.openaev.database.model.remediation.Remediation;
import io.openaev.database.model.remediation.RemediationPatchStatus;
import io.openaev.database.repository.CollectorRepository;
import io.openaev.database.repository.DocumentRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.InjectorContractRepository;
import io.openaev.database.repository.InjectorRepository;
import io.openaev.database.repository.PayloadRepository;
import io.openaev.database.repository.RemediationRepository;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.integration.impl.injectors.openaev.OpenaevInjectorIntegrationFactory;
import io.openaev.rest.injector_contract.input.InjectorContractSearchPaginationInput;
import io.openaev.rest.payload.contract_output_element.ContractOutputElementInput;
import io.openaev.rest.payload.output_parser.OutputParserInput;
import io.openaev.rest.payload.service.PayloadService;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.*;
import io.openaev.utils.fixtures.composers.*;
import io.openaev.utils.fixtures.files.AttackPatternFixture;
import io.openaev.utils.helpers.UserTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utils.pagination.SearchPaginationInput;
import io.openaev.utils.pagination.SortField;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@Transactional
public class ThreatArsenalApiTest extends IntegrationTest {

  private static final String THREAT_ARSENAL_URI = "/api/threat_arsenals";
  private static final String TENANT_THREAT_ARSENAL_URI = "/api/tenants/{tenantId}/threat_arsenals";
  private static Document EXECUTABLE_FILE;

  @Autowired private BuiltinConnectorRegistration builtinConnectorRegistration;
  @Autowired private MockMvc mvc;
  @Autowired private DocumentRepository documentRepository;
  @Autowired private PayloadRepository payloadRepository;
  @Autowired private InjectorContractRepository injectorContractRepository;
  @Autowired private CollectorRepository collectorRepository;
  @Autowired private InjectorRepository injectorRepository;
  @Autowired private OpenaevInjectorIntegrationFactory openaevInjectorIntegrationFactory;
  @Autowired private DomainComposer domainComposer;
  @Autowired private TagComposer tagComposer;
  @Autowired private PayloadComposer payloadComposer;
  @Autowired private AttackPatternComposer attackPatternComposer;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private InjectorFixture injectorFixture;
  @Autowired private DetectionRemediationComposer detectionRemediationComposer;
  @Autowired private SecurityPlatformComposer securityPlatformComposer;
  @Autowired private UserTestHelper userTestHelper;
  @Autowired private TenantIsolationTestHelper tenantHelper;

  @Autowired private RemediationRepository remediationRepository;
  @Autowired private InjectRepository injectRepository;

  @MockitoBean private EnterpriseEditionService enterpriseEditionService;
  @Autowired private OpenAEVConfig openAEVConfig;
  @Autowired private CacheManager cacheManager;
  private String originalDevFeatures;

  @BeforeEach
  void beforeEach() throws Exception {
    builtinConnectorRegistration.register(
        openaevInjectorIntegrationFactory, Tenant.DEFAULT_TENANT_UUID);
    injectorContractComposer.reset();
    attackPatternComposer.reset();
    tagComposer.reset();
    domainComposer.reset();
    detectionRemediationComposer.reset();
    securityPlatformComposer.reset();
    // The write endpoints resolve a single write tenant from the request scope (injectors /
    // connector_instances v2 activation). The mock user from @WithMockUser has no tenant
    // membership row, so without this grant the resolved scope is empty and tenantForWrite
    // refuses the write with a 400. Skipped for tests that manage their own users.
    if (testUserHolder.isSet()) {
      tenantRepository.addUserToTenant(testUserHolder.get().getId(), Tenant.DEFAULT_TENANT_UUID);
    }
  }

  @BeforeAll
  void beforeAll() {
    EXECUTABLE_FILE = documentRepository.save(PayloadInputFixture.createDefaultExecutableFile());
  }

  @AfterAll
  void afterAll() {
    payloadRepository.deleteAll();
    if (EXECUTABLE_FILE != null) {
      documentRepository.deleteById(EXECUTABLE_FILE.getId());
    }
    collectorRepository.deleteAll();
  }

  @Nested
  @WithMockUser(isAdmin = true)
  @DisplayName("Create Threat Arsenal Action")
  class CreateThreatArsenalAction {

    @Test
    @DisplayName(
        "Creating an executable action should succeed create injector contract and payload")
    void given_validExecutableActionInput_should_createPayloadWithInjectorContract()
        throws Exception {
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      ThreatArsenalActionCreateInput input =
          ThreatArsenalInputFixture.createDefaultExecutableAction(
              List.of(domain.getId()), EXECUTABLE_FILE.getId());

      String response =
          mvc.perform(
                  post(THREAT_ARSENAL_URI)
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input)))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      assertNotNull(response);
      String payloadId = JsonPath.read(response, "$.action_payload.payload_id");
      Payload payload = payloadRepository.findById(payloadId).orElse(null);
      assertNotNull(payload);
      assertEquals(payload.getName(), input.name());
      assertEquals(Payload.PAYLOAD_STATUS.VERIFIED, payload.getStatus());
      assertInstanceOf(Executable.class, payload);
      Executable executable = (Executable) payload;
      assertEquals(executable.getExecutableFile().getId(), EXECUTABLE_FILE.getId());
      InjectorContract contract =
          injectorContractRepository.findInjectorContractByPayload(payload).orElse(null);
      assertNotNull(contract);
      assertEquals(1, contract.getDomains().size());
      assertEquals(domain.getId(), contract.getDomains().stream().findFirst().get().getId());
    }

    @Test
    @DisplayName("Creating a command line action should succeed and create injector contract")
    void given_validCommandLineActionInput_should_createPayloadWithInjectorContract()
        throws Exception {
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      ThreatArsenalActionCreateInput input =
          ThreatArsenalInputFixture.createDefaultCommandLineAction(List.of(domain.getId()));

      String response =
          mvc.perform(
                  post(THREAT_ARSENAL_URI)
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input)))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      assertNotNull(response);
      String payloadId = JsonPath.read(response, "$.action_payload.payload_id");
      Payload payload = payloadRepository.findById(payloadId).orElse(null);
      assertNotNull(payload);
      assertEquals(payload.getName(), input.name());
      assertInstanceOf(Command.class, payload);

      Command command = (Command) payload;
      assertEquals(command.getContent(), input.content());
      InjectorContract contract =
          injectorContractRepository.findInjectorContractByPayload(payload).orElse(null);
      assertNotNull(contract);
      assertEquals(1, contract.getDomains().size());
      assertEquals(domain.getId(), contract.getDomains().stream().findFirst().get().getId());
    }

    @Test
    @DisplayName("Creating an action with omitted tag and attack pattern id lists should succeed")
    void given_nullTagAndAttackPatternIds_should_createPayloadWithInjectorContract()
        throws Exception {
      // Regression test: the action -> payload input conversion goes through
      // BeanUtils.copyProperties, which copies the action DTO's null id collections over the
      // payload input's empty-list defaults. The nulls used to reach Spring Data's findAllById,
      // which throws IllegalArgumentException ("Ids must not be null"), surfacing as an HTTP 400
      // on every creation where action_tags / action_attack_patterns were omitted (the AI
      // orchestrator hit this on threat arsenal action creation).
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      ThreatArsenalActionCreateInput input =
          new ThreatArsenalActionCreateInput(
              Command.COMMAND_TYPE,
              "Command line payload without associations",
              Payload.PAYLOAD_SOURCE.MANUAL,
              Payload.PAYLOAD_STATUS.VERIFIED,
              new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Linux},
              Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES,
              new BaseInjectExpectation.EXPECTATION_TYPE[] {},
              Collections.emptyMap(),
              null,
              "bash",
              "echo hello",
              null,
              null,
              null,
              null,
              null,
              null,
              null,
              null, // action_tags omitted from the JSON payload
              null, // action_attack_patterns omitted from the JSON payload
              null,
              null,
              List.of(domain.getId()),
              null);

      String response =
          mvc.perform(
                  post(THREAT_ARSENAL_URI)
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input)))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      String payloadId = JsonPath.read(response, "$.action_payload.payload_id");
      Payload payload = payloadRepository.findById(payloadId).orElse(null);
      assertNotNull(payload);
      InjectorContract contract =
          injectorContractRepository.findInjectorContractByPayload(payload).orElse(null);
      assertNotNull(contract);
      assertTrue(contract.getAttackPatterns().isEmpty());
      assertTrue(contract.getTags().isEmpty());
    }

    @Test
    @DisplayName("Creating an action with null arch should fail")
    void given_nullArch_should_returnBadRequest() throws Exception {
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      ThreatArsenalActionCreateInput input =
          new ThreatArsenalActionCreateInput(
              Command.COMMAND_TYPE,
              "Command line payload",
              Payload.PAYLOAD_SOURCE.MANUAL,
              Payload.PAYLOAD_STATUS.VERIFIED,
              new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Linux},
              null,
              new BaseInjectExpectation.EXPECTATION_TYPE[] {},
              Collections.emptyMap(),
              null,
              "bash",
              "echo hello",
              null,
              null,
              null,
              null,
              null,
              null,
              null,
              List.of(),
              List.of(),
              null,
              null,
              List.of(domain.getId()),
              null);

      mvc.perform(
              post(THREAT_ARSENAL_URI)
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input)))
          .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("Creating an executable action with ALL_ARCHITECTURES arch should fail")
    void given_executableWithAllArchitectures_should_returnBadRequest() throws Exception {
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      ThreatArsenalActionCreateInput input =
          new ThreatArsenalActionCreateInput(
              Executable.EXECUTABLE_TYPE,
              "My Executable Payload",
              Payload.PAYLOAD_SOURCE.MANUAL,
              Payload.PAYLOAD_STATUS.VERIFIED,
              new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Linux},
              Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES,
              new BaseInjectExpectation.EXPECTATION_TYPE[] {},
              Collections.emptyMap(),
              null,
              null,
              null,
              EXECUTABLE_FILE.getId(),
              null,
              null,
              null,
              null,
              null,
              null,
              List.of(),
              List.of(),
              null,
              null,
              List.of(domain.getId()),
              null);

      mvc.perform(
              post(THREAT_ARSENAL_URI)
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input)))
          .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("Creating an action with output parsers should create payload with output parsers")
    void given_inputWithOutputParsers_should_createPayloadWithOutputParsers() throws Exception {
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      ThreatArsenalActionCreateInput input =
          ThreatArsenalInputFixture.createCommandLineActionWithOutputParser(
              List.of(domain.getId()));

      String response =
          mvc.perform(
                  post(THREAT_ARSENAL_URI)
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input))
                      .with(csrf()))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();
      assertNotNull(response);
      String payloadId = JsonPath.read(response, "$.action_payload.payload_id");
      Payload payload = payloadRepository.findById(payloadId).orElse(null);
      assertNotNull(payload);
      assertEquals(1, payload.getOutputParsers().size());
    }

    @Test
    @DisplayName("Creating an action with output_parser_type=credentials should return 400 not 500")
    void given_outputParserTypeCredentials_should_returnBadRequest() throws Exception {
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      ThreatArsenalActionCreateInput input =
          ThreatArsenalInputFixture.createCommandLineActionWithOutputParser(
              List.of(domain.getId()));
      String json =
          asJsonString(input)
              .replace(
                  "\"output_parser_type\":\"REGEX\"", "\"output_parser_type\":\"credentials\"");

      mvc.perform(
              post(THREAT_ARSENAL_URI)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(json)
                  .with(csrf()))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.message", containsString("output_parser_type must be REGEX")));
    }

    @Test
    @DisplayName("Creating an action with an unknown output_parser_mode should return 400 not 500")
    void given_unknownOutputParserMode_should_returnBadRequest() throws Exception {
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      ThreatArsenalActionCreateInput input =
          ThreatArsenalInputFixture.createCommandLineActionWithOutputParser(
              List.of(domain.getId()));
      String json =
          asJsonString(input)
              .replace("\"output_parser_mode\":\"STDOUT\"", "\"output_parser_mode\":\"pipe\"");

      mvc.perform(
              post(THREAT_ARSENAL_URI)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(json)
                  .with(csrf()))
          .andExpect(status().isBadRequest())
          .andExpect(
              jsonPath(
                  "$.message",
                  containsString("output_parser_mode must be STDOUT, STDERR, or READ_FILE")));
    }

    @Test
    @DisplayName(
        "Creating an action carrying a credentials output parser should succeed and persist the"
            + " credentials finding element")
    void given_credentialsOutputParser_should_createPayloadWithCredentialsFinding()
        throws Exception {
      // credentials is a valid ContractOutputType on the contract output element; the parser type
      // stays REGEX. A well-formed request must succeed and yield a finding-flagged credentials
      // element (the AI orchestrator forks crack actions this way).
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      ThreatArsenalActionCreateInput input =
          ThreatArsenalInputFixture.createCommandLineActionWithCredentialsOutputParser(
              List.of(domain.getId()));

      String response =
          mvc.perform(
                  post(THREAT_ARSENAL_URI)
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input)))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      String payloadId = JsonPath.read(response, "$.action_payload.payload_id");
      Payload payload = payloadRepository.findById(payloadId).orElse(null);
      assertNotNull(payload);
      assertEquals(1, payload.getOutputParsers().size());
      OutputParser outputParser = payload.getOutputParsers().iterator().next();
      assertEquals(ParserType.REGEX, outputParser.getType());
      Set<ContractOutputElement> elements = outputParser.getContractOutputElements();
      assertEquals(1, elements.size());
      ContractOutputElement credentialsElement = elements.iterator().next();
      assertEquals(ContractOutputType.Credentials, credentialsElement.getType());
      assertTrue(
          credentialsElement.isFinding(),
          "the credentials contract output element must be flagged as a finding");
    }

    @Test
    @DisplayName(
        "Creating an action with a malformed output parser (blank contract output element rule)"
            + " should return 400, not 500")
    void given_outputParserWithBlankRule_should_returnBadRequest() throws Exception {
      // Regression: a contract output element with no rule slipped past validation (nested
      // output-parser inputs were not @Valid-cascaded) and reached StringUtils.isValidRegex(null),
      // which threw a raw NullPointerException surfaced as a 500.
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();

      ContractOutputElementInput malformedElement = new ContractOutputElementInput();
      malformedElement.setFinding(true);
      malformedElement.setName("creds");
      malformedElement.setKey("creds");
      malformedElement.setType(ContractOutputType.Credentials);
      malformedElement.setRule(null);
      OutputParserInput malformedParser = new OutputParserInput();
      malformedParser.setMode(ParserMode.STDOUT);
      malformedParser.setType(ParserType.REGEX);
      malformedParser.setContractOutputElements(Set.of(malformedElement));

      ThreatArsenalActionCreateInput input =
          new ThreatArsenalActionCreateInput(
              Command.COMMAND_TYPE,
              "Command line payload with malformed parser",
              Payload.PAYLOAD_SOURCE.MANUAL,
              Payload.PAYLOAD_STATUS.VERIFIED,
              new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Linux},
              Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES,
              new BaseInjectExpectation.EXPECTATION_TYPE[] {},
              Collections.emptyMap(),
              null,
              "bash",
              "echo hello",
              null,
              null,
              null,
              null,
              null,
              null,
              null,
              Collections.emptyList(),
              Collections.emptyList(),
              null,
              Set.of(malformedParser),
              List.of(domain.getId()),
              null);

      mvc.perform(
              post(THREAT_ARSENAL_URI)
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input)))
          .andExpect(status().is4xxClientError());
    }

    @Test
    @DisplayName("Creating an action with tags should create injectorContract with tags")
    void given_inputWithTags_should_createInjectorContractWithTags() throws Exception {
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      Tag tag = tagComposer.forTag(TagFixture.getTagWithText("New tag")).persist().get();
      ThreatArsenalActionCreateInput input =
          new ThreatArsenalActionCreateInput(
              Command.COMMAND_TYPE,
              "Command line payload",
              Payload.PAYLOAD_SOURCE.MANUAL,
              Payload.PAYLOAD_STATUS.VERIFIED,
              new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Linux},
              Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES,
              new BaseInjectExpectation.EXPECTATION_TYPE[] {},
              Collections.emptyMap(),
              "This does something, maybe",
              "bash",
              "echo hello",
              null,
              null,
              null,
              null,
              null,
              null,
              null,
              List.of(tag.getId()),
              Collections.emptyList(),
              null,
              null,
              List.of(domain.getId()),
              null);

      String response =
          mvc.perform(
                  post(THREAT_ARSENAL_URI)
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input)))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      String payloadId = JsonPath.read(response, "$.action_payload.payload_id");
      assertNotNull(payloadId);
      Payload payload = payloadRepository.findById(payloadId).orElse(null);
      assertNotNull(payload);
      InjectorContract contract =
          injectorContractRepository.findInjectorContractByPayload(payload).orElse(null);
      assertNotNull(contract);
      assertEquals(1, contract.getTags().size());
      assertEquals(tag.getName(), contract.getTags().stream().findFirst().get().getName());
    }

    @Test
    @DisplayName(
        "Creating an action with attack pattern should create injectorContract with Attack Pattern")
    void given_inputWithAttackPattern_should_createInjectorContractWithAttackPattern()
        throws Exception {
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      AttackPattern attackPattern =
          attackPatternComposer
              .forAttackPattern(AttackPatternFixture.createDefaultAttackPattern())
              .persist()
              .get();
      ThreatArsenalActionCreateInput input =
          new ThreatArsenalActionCreateInput(
              Command.COMMAND_TYPE,
              "Command line payload",
              Payload.PAYLOAD_SOURCE.MANUAL,
              Payload.PAYLOAD_STATUS.VERIFIED,
              new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Linux},
              Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES,
              new BaseInjectExpectation.EXPECTATION_TYPE[] {},
              Collections.emptyMap(),
              "This does something, maybe",
              "bash",
              "echo hello",
              null,
              null,
              null,
              null,
              null,
              null,
              null,
              Collections.emptyList(),
              List.of(attackPattern.getId()),
              Collections.emptyList(),
              null,
              List.of(domain.getId()),
              null);

      String response =
          mvc.perform(
                  post(THREAT_ARSENAL_URI)
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input))
                      .with(csrf()))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      String payloadId = JsonPath.read(response, "$.action_payload.payload_id");
      assertNotNull(payloadId);
      Payload payload = payloadRepository.findById(payloadId).orElse(null);
      assertNotNull(payload);
      InjectorContract contract =
          injectorContractRepository.findInjectorContractByPayload(payload).orElse(null);
      assertNotNull(contract);
      assertEquals(1, contract.getAttackPatterns().size());
      assertEquals(
          attackPattern.getName(),
          contract.getAttackPatterns().stream().findFirst().get().getName());
    }

    @DisplayName("Cleanup executor/command consistency")
    @ParameterizedTest(
        name = "given cleanupExecutor={0} and cleanupCommand={1} should return status {2}")
    @MethodSource("cleanupConsistencyProvider")
    void given_cleanupCombination_should_returnExpectedStatus(
        String cleanupExecutor, String cleanupCommand, int expectedStatus) throws Exception {
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      ThreatArsenalActionCreateInput input =
          ThreatArsenalInputFixture.createCommandLineActionWithCleanup(
              List.of(domain.getId()), cleanupExecutor, cleanupCommand);

      mvc.perform(
              post(THREAT_ARSENAL_URI)
                  .contentType(MediaType.APPLICATION_JSON)
                  .with(csrf())
                  .content(asJsonString(input)))
          .andExpect(status().is(expectedStatus));
    }

    static Stream<Arguments> cleanupConsistencyProvider() {
      return Stream.of(
          Arguments.of(null, null, 200),
          Arguments.of("sh", "cleanup this mess", 200),
          Arguments.of("sh", null, 409),
          Arguments.of(null, "cleanup this mess", 409));
    }
  }

  @Nested
  @WithMockUser(isAdmin = true)
  @DisplayName("Search Threat Arsenal Actions")
  class SearchThreatArsenalActions {
    static TagComposer.Composer tag;
    static DomainComposer.Composer domain1;
    static DomainComposer.Composer domain2;
    static String emailInjectorId;

    // Create two payloads with injector contract + two injector contract that are not payload based
    @BeforeEach
    void setUpInjectorContracts() {
      // Keep this test dataset deterministic by removing seed contracts created at app bootstrap.
      injectorContractRepository.deleteAll();

      tag = tagComposer.forTag(TagFixture.getTagWithText("tag1"));
      TagComposer.Composer tag2 = tagComposer.forTag(TagFixture.getTagWithText("tag2"));
      domain1 = domainComposer.forDomain(DomainFixture.getRandomDomain());
      domain2 = domainComposer.forDomain(DomainFixture.getRandomDomain());
      Injector emailInjector = injectorFixture.getWellKnownEmailInjector(false);
      emailInjectorId = emailInjector.getId();
      injectorContractComposer
          .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
          .withInjector(emailInjector)
          .withDomain(domain1)
          .persist();
      injectorContractComposer
          .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
          .withInjector(emailInjector)
          .withDomain(domain1)
          .withTag(tag)
          .persist();
      injectorContractComposer
          .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
          .withPayload(payloadComposer.forPayload(PayloadFixture.createDefaultCommand()))
          .withDomain(domain1)
          .withTag(tag2)
          .persist();
      injectorContractComposer
          .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
          .withPayload(payloadComposer.forPayload(PayloadFixture.createDefaultCommand()))
          .withDomain(domain2)
          .persist();
    }

    static Stream<Arguments> searchFilterProvider() {
      return Stream.of(
          Arguments.of("no filter", 4, "no-filter"),
          Arguments.of("domain1 filter", 3, "domain1-filter"),
          Arguments.of("email injector type filter", 2, "injector-email-filter"),
          Arguments.of("with tags ", 1, "action_tags"));
    }

    @DisplayName("Searching threat arsenal actions with filters")
    @ParameterizedTest(name = "given {0} should return {1} results")
    @MethodSource("searchFilterProvider")
    void given_searchFilter_should_returnExpectedResults(
        String filterTypeLabel, int expectedMinCount, String filterType) throws Exception {
      // Arrange
      SearchPaginationInput input = buildSearchInput(filterType);

      // Act
      String response =
          mvc.perform(
                  post(THREAT_ARSENAL_URI + "/search")
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input)))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      int totalElements = JsonPath.read(response, "$.totalElements");
      assertTrue(
          totalElements >= expectedMinCount,
          "Expected at least " + expectedMinCount + " results but got " + totalElements);
    }

    @Test
    @DisplayName("Searching by primary domain returns each domain's actions together")
    void given_groupByPrimaryDomain_should_returnActionsInDomainOrder() throws Exception {
      // Arrange
      // Only the actions of this test's domains: built-in email actions carry preset domains, which
      // sort before or after the random domain names by chance.
      Filters.Filter ownDomains = new Filters.Filter();
      ownDomains.setKey("action_domains");
      ownDomains.setOperator(Filters.FilterOperator.contains);
      ownDomains.setMode(Filters.FilterMode.or);
      ownDomains.setValues(List.of(domain1.get().getId(), domain2.get().getId()));
      Filters.FilterGroup filterGroup = new Filters.FilterGroup();
      filterGroup.setMode(Filters.FilterMode.and);
      filterGroup.setFilters(new ArrayList<>(List.of(ownDomains)));
      InjectorContractSearchPaginationInput input = new InjectorContractSearchPaginationInput();
      input.setSize(20);
      input.setFilterGroup(filterGroup);
      input.setSorts(
          List.of(SortField.builder().property("action_labels").direction("DESC").build()));
      input.setGroupByPrimaryDomain(true);
      String id1 = domain1.get().getId();
      String id2 = domain2.get().getId();
      List<String> expected =
          domain1.get().getName().compareTo(domain2.get().getName()) < 0
              ? List.of(id1, id1, id1, id2)
              : List.of(id2, id1, id1, id1);

      // Act
      String response =
          mvc.perform(
                  post(THREAT_ARSENAL_URI + "/search")
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input)))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      List<String> primaryDomains = JsonPath.read(response, "$.content[*].action_domains_ids[0]");
      assertThat(primaryDomains).containsExactlyElementsOf(expected);
    }

    static Stream<Arguments> domainCountFilterProvider() {
      return Stream.of(
          Arguments.of("no filter", "no-filter", 3, 1),
          Arguments.of("email injector type filter", "injector-email-filter", 2, 0),
          Arguments.of("with tags", "action_tags", 1, 0));
    }

    @DisplayName("Searching threat arsenal counter by domain")
    @ParameterizedTest(name = "given {0} should return {2} for domain1 and {3} for domain2")
    @MethodSource("domainCountFilterProvider")
    void given_searchFilter_should_returnThreatArsenalCounterByDomain(
        String filterTypeLabel,
        String filterType,
        int expectedCountForDomain1,
        int expectedCountForDomain2)
        throws Exception {
      // Arrange
      SearchPaginationInput input = buildSearchInput(filterType);

      // Act
      String response =
          mvc.perform(
                  post(THREAT_ARSENAL_URI + "/domain-counts")
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input)))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert — domain1
      List<Integer> countsDomain1 =
          JsonPath.read(response, "$[?(@.domain=='" + domain1.get().getId() + "')].count");
      assertFalse(countsDomain1.isEmpty(), "domain1 should be present in domain counts");
      assertEquals(
          expectedCountForDomain1, countsDomain1.getFirst(), "Unexpected count for domain1");

      // Assert — domain2
      List<Integer> countsDomain2 =
          JsonPath.read(response, "$[?(@.domain=='" + domain2.get().getId() + "')].count");
      if (expectedCountForDomain2 > 0) {
        assertFalse(countsDomain2.isEmpty(), "domain2 should be present in domain counts");
        assertEquals(
            expectedCountForDomain2, countsDomain2.getFirst(), "Unexpected count for domain2");
      } else {
        assertTrue(countsDomain2.isEmpty(), "domain2 should not be present in domain counts");
      }
    }

    @Test
    @DisplayName(
        "given action_domains not_eq with AND and two values should return no result for search and"
            + " domain counts")
    void given_actionDomainsNotEqAndWithTwoValues_should_returnNoResultForSearchAndDomainCounts()
        throws Exception {
      // Arrange
      SearchPaginationInput input =
          buildSearchInputForActionDomainsNotEqAnd(
              List.of(domain1.get().getId(), domain2.get().getId()));

      // Act
      String searchResponse =
          mvc.perform(
                  post(THREAT_ARSENAL_URI + "/search")
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input)))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      String countResponse =
          mvc.perform(
                  post(THREAT_ARSENAL_URI + "/domain-counts")
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input)))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      List<String> countedDomains = JsonPath.read(countResponse, "$[*].domain");
      assertFalse(
          countedDomains.contains(domain1.get().getId()),
          "domain1 should not be present in domain counts");
      assertFalse(
          countedDomains.contains(domain2.get().getId()),
          "domain2 should not be present in domain counts");

      List<List<String>> resultDomains =
          JsonPath.read(searchResponse, "$.content[*].action_domains_ids");
      assertTrue(
          resultDomains.stream().noneMatch(domains -> domains.contains(domain1.get().getId())),
          "No result should contain domain1");
      assertTrue(
          resultDomains.stream().noneMatch(domains -> domains.contains(domain2.get().getId())),
          "No result should contain domain2");
    }

    @Test
    @DisplayName(
        "given action_domains not_eq with AND and one value should keep contracts from other"
            + " domains")
    void given_actionDomainsNotEqAndWithOneValue_should_keepOtherDomains() throws Exception {
      // Arrange
      SearchPaginationInput input =
          buildSearchInputForActionDomainsNotEqAnd(List.of(domain1.get().getId()));

      // Act
      String searchResponse =
          mvc.perform(
                  post(THREAT_ARSENAL_URI + "/search")
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input)))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      String countResponse =
          mvc.perform(
                  post(THREAT_ARSENAL_URI + "/domain-counts")
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input)))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      List<Integer> countsDomain2 =
          JsonPath.read(countResponse, "$[?(@.domain=='" + domain2.get().getId() + "')].count");
      assertFalse(countsDomain2.isEmpty(), "domain2 should be present in domain counts");
      assertEquals(1, countsDomain2.getFirst(), "Unexpected count for domain2");

      List<Integer> countsDomain1 =
          JsonPath.read(countResponse, "$[?(@.domain=='" + domain1.get().getId() + "')].count");
      assertTrue(countsDomain1.isEmpty(), "domain1 should not be present in domain counts");

      List<List<String>> resultDomains =
          JsonPath.read(searchResponse, "$.content[*].action_domains_ids");
      assertTrue(
          resultDomains.stream().noneMatch(domains -> domains.contains(domain1.get().getId())),
          "No result should contain domain1");
    }

    @Test
    @DisplayName("given action_platforms eq filter should match by array membership")
    void given_actionPlatformsEqFilter_should_returnMatchingContracts() throws Exception {
      // Arrange — eq on a text[] column (platforms) used to fail with a 500
      // because lower() cannot be applied to an array expression.
      injectorContractComposer
          .forInjectorContract(
              InjectorContractFixture.createInjectorContractWithPlatforms(
                  new Endpoint.PLATFORM_TYPE[] {
                    Endpoint.PLATFORM_TYPE.Windows, Endpoint.PLATFORM_TYPE.Linux
                  }))
          .withInjector(injectorFixture.getWellKnownEmailInjector(false))
          .withDomain(domain1)
          .persist();

      // Act & Assert — single value (or mode) matches only the Windows contract
      String response =
          searchWith(
              buildSearchInputForActionPlatformsEq(List.of("Windows"), Filters.FilterMode.or));
      assertEquals(
          1, (int) JsonPath.read(response, "$.totalElements"), "Windows should match one contract");

      // and mode requires every value to be present in the array
      response =
          searchWith(
              buildSearchInputForActionPlatformsEq(
                  List.of("Windows", "Linux"), Filters.FilterMode.and));
      assertEquals(
          1,
          (int) JsonPath.read(response, "$.totalElements"),
          "Windows and Linux should match one contract");

      response =
          searchWith(
              buildSearchInputForActionPlatformsEq(
                  List.of("Windows", "MacOS"), Filters.FilterMode.and));
      assertEquals(
          0,
          (int) JsonPath.read(response, "$.totalElements"),
          "Windows and MacOS should match no contract");

      // not_eq is the negation of the membership predicate: contracts without the
      // value — including those with an empty platforms array — are kept. Assert
      // relative to the unfiltered total: the environment may register extra
      // contracts (without platforms) after the setup's deleteAll.
      int unfilteredTotal =
          JsonPath.read(searchWith(PaginationFixture.getDefault().build()), "$.totalElements");
      SearchPaginationInput notEqInput =
          buildSearchInputForActionPlatformsEq(List.of("Windows"), Filters.FilterMode.and);
      notEqInput
          .getFilterGroup()
          .getFilters()
          .getFirst()
          .setOperator(Filters.FilterOperator.not_eq);
      response = searchWith(notEqInput);
      assertEquals(
          unfilteredTotal - 1,
          (int) JsonPath.read(response, "$.totalElements"),
          "not_eq Windows should keep every contract except the Windows one");

      // starts_with exercises the symmetric array branch of startWithText (same
      // lower()-on-array 500 failure mode as eq). It matches on the joined array string.
      SearchPaginationInput startsWithInput =
          buildSearchInputForActionPlatformsEq(List.of("Wind"), Filters.FilterMode.or);
      startsWithInput
          .getFilterGroup()
          .getFilters()
          .getFirst()
          .setOperator(Filters.FilterOperator.starts_with);
      response = searchWith(startsWithInput);
      assertEquals(
          1,
          (int) JsonPath.read(response, "$.totalElements"),
          "starts_with Wind should match the Windows contract");

      SearchPaginationInput startsWithMissInput =
          buildSearchInputForActionPlatformsEq(List.of("Sola"), Filters.FilterMode.or);
      startsWithMissInput
          .getFilterGroup()
          .getFilters()
          .getFirst()
          .setOperator(Filters.FilterOperator.starts_with);
      response = searchWith(startsWithMissInput);
      assertEquals(
          0,
          (int) JsonPath.read(response, "$.totalElements"),
          "starts_with Sola should match no contract");

      // The facet count endpoints receive the same filter group and must not fail either
      SearchPaginationInput input =
          buildSearchInputForActionPlatformsEq(List.of("Windows"), Filters.FilterMode.and);
      mvc.perform(
              post(THREAT_ARSENAL_URI + "/domain-counts")
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input)))
          .andExpect(status().isOk());
      mvc.perform(
              post(THREAT_ARSENAL_URI + "/author-counts")
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input)))
          .andExpect(status().isOk());
      String facetResponse =
          mvc.perform(
                  post(THREAT_ARSENAL_URI + "/facet-counts")
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input)))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();
      // Under the Windows filter, the Windows+Linux contract is the only match:
      // both of its platforms count 1, MacOS counts 0.
      assertEquals(
          1,
          (int) JsonPath.read(facetResponse, "$.platforms.Windows"),
          "Windows facet count should match the filtered contract");
      assertEquals(
          1,
          (int) JsonPath.read(facetResponse, "$.platforms.Linux"),
          "Linux facet count should include the Windows+Linux contract");
      assertEquals(
          0,
          (int) JsonPath.read(facetResponse, "$.platforms.MacOS"),
          "No MacOS contract should match under the Windows filter");
      // The matched contract has no payload: contracts without a payload are excluded from the
      // status facet, so the statuses map is present but empty.
      Map<String, Integer> statuses = JsonPath.read(facetResponse, "$.statuses");
      assertTrue(
          statuses.isEmpty(),
          "Contracts without a payload should not contribute to status facet counts");
    }

    @Test
    @DisplayName(
        "given a providing (findings) filter the search must not fail with a SELECT DISTINCT /"
            + " ORDER BY SQL error")
    void given_providingFilter_should_returnOkAndNotFailWithDistinctOrderBy() throws Exception {
      // A providing filter (injector_contract_providing) forces query.distinct(true).
      // Combined with the default composite-id sort, whose ORDER BY expands to
      // (injector_contract_id, tenant_id), and a projection that lists only
      // injector_contract_id, PostgreSQL rejected the query with "for SELECT
      // DISTINCT, ORDER BY expressions must appear in select list" (HTTP 500).
      // This is the error the AI orchestrator hit on every findings-scoped arsenal
      // review during scenario generation.
      SearchPaginationInput input = buildProvidingFilterSearchInput();

      mvc.perform(
              post(THREAT_ARSENAL_URI + "/search")
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input)))
          .andExpect(status().isOk());

      // The non-tabletop variant shares the same criteria-builder code path.
      mvc.perform(
              post(THREAT_ARSENAL_URI + "/search/non-tabletop")
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input)))
          .andExpect(status().isOk());
    }

    @Test
    @DisplayName(
        "given a providing filter a contract linked to two injectors must appear exactly once")
    void given_providingFilterAndMultiInjectorContract_should_returnOneRowPerContract()
        throws Exception {
      // Regression: the threat arsenal projection used to GROUP BY the unselected injector
      // join id, so a contract linked to several injectors (the model enforces they share
      // the same type) produced one identical projected row per link. The redundant SELECT
      // DISTINCT hid that duplication until it was removed to fix the findings-scoped 500,
      // letting such contracts appear several times while the count query (countDistinct on
      // the root) still reported them once.
      Injector injectorA =
          InjectorFixture.createInjector(
              UUID.randomUUID().toString(), "multi-link-injector-a", "multi-link-injector-type");
      Injector injectorB =
          InjectorFixture.createInjector(
              UUID.randomUUID().toString(), "multi-link-injector-b", "multi-link-injector-type");

      Payload commandWithParser = PayloadFixture.createDefaultCommand();
      commandWithParser.setOutputParsers(Set.of(OutputParserFixture.getDefaultOutputParser()));

      InjectorContractComposer.Composer contractComposer =
          injectorContractComposer
              .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
              .withPayload(payloadComposer.forPayload(commandWithParser))
              .withInjector(injectorA);
      // withInjector replaces existing links: add the second same-type injector directly.
      contractComposer.get().addInjector(injectorB);
      contractComposer.persist();
      String contractId = contractComposer.get().getId();

      String response = searchWith(buildProvidingFilterSearchInput());

      List<String> returnedIds = JsonPath.read(response, "$.content[*].injector_contract_id");
      assertEquals(
          1,
          returnedIds.stream().filter(contractId::equals).count(),
          "a contract linked to two injectors must appear exactly once in the page content");
      int totalElements = JsonPath.read(response, "$.totalElements");
      assertEquals(
          returnedIds.size(),
          totalElements,
          "page content must agree with the distinct contract count");
    }

    private SearchPaginationInput buildProvidingFilterSearchInput() {
      Filters.Filter filter = new Filters.Filter();
      filter.setKey("injector_contract_providing");
      filter.setOperator(Filters.FilterOperator.not_empty);
      filter.setMode(Filters.FilterMode.and);
      filter.setValues(new ArrayList<>());

      Filters.FilterGroup filterGroup = new Filters.FilterGroup();
      filterGroup.setMode(Filters.FilterMode.and);
      filterGroup.setFilters(new ArrayList<>(List.of(filter)));

      SearchPaginationInput input = PaginationFixture.getDefault().build();
      input.setFilterGroup(filterGroup);
      return input;
    }

    private String searchWith(SearchPaginationInput input) throws Exception {
      return mvc.perform(
              post(THREAT_ARSENAL_URI + "/search")
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input)))
          .andExpect(status().isOk())
          .andReturn()
          .getResponse()
          .getContentAsString();
    }

    private SearchPaginationInput buildSearchInputForActionPlatformsEq(
        List<String> platforms, Filters.FilterMode mode) {
      Filters.Filter filter = new Filters.Filter();
      filter.setKey("action_platforms");
      filter.setOperator(Filters.FilterOperator.eq);
      filter.setMode(mode);
      filter.setValues(platforms);

      Filters.FilterGroup filterGroup = new Filters.FilterGroup();
      filterGroup.setMode(Filters.FilterMode.and);
      filterGroup.setFilters(new ArrayList<>(List.of(filter)));

      SearchPaginationInput input = PaginationFixture.getDefault().build();
      input.setFilterGroup(filterGroup);
      return input;
    }

    private SearchPaginationInput buildSearchInputForActionDomainsNotEqAnd(List<String> domainIds) {
      Filters.Filter filter = new Filters.Filter();
      filter.setKey("action_domains");
      filter.setOperator(Filters.FilterOperator.not_eq);
      filter.setMode(Filters.FilterMode.and);
      filter.setValues(domainIds);

      Filters.FilterGroup filterGroup = new Filters.FilterGroup();
      filterGroup.setMode(Filters.FilterMode.and);
      filterGroup.setFilters(new ArrayList<>(List.of(filter)));

      SearchPaginationInput input = PaginationFixture.getDefault().build();
      input.setFilterGroup(filterGroup);
      return input;
    }

    private SearchPaginationInput buildSearchInput(String filterType) {
      return switch (filterType) {
        case "injector-email-filter" ->
            PaginationFixture.simpleSearchWithAndOperator(
                "action_injectors", emailInjectorId, Filters.FilterOperator.contains);
        case "domain1-filter" ->
            PaginationFixture.simpleSearchWithAndOperator(
                "action_domains", domain1.get().getId(), Filters.FilterOperator.contains);
        case "action_tags" ->
            PaginationFixture.simpleSearchWithAndOperator(
                "action_tags", tag.get().getId(), Filters.FilterOperator.contains);
        default -> PaginationFixture.getDefault().build();
      };
    }

    @Test
    @DisplayName("Searching non-tabletop threat arsenal should exclude email injector contracts")
    void given_nonTabletopSearch_should_excludeEmailInjectorContracts() throws Exception {
      // Arrange
      SearchPaginationInput input = PaginationFixture.getDefault().build();

      // Act
      String response =
          mvc.perform(
                  post(THREAT_ARSENAL_URI + "/search/non-tabletop")
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input)))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert — email contracts (tabletop) must not be returned
      int totalElements = JsonPath.read(response, "$.totalElements");
      // We created 2 payload-based (non-tabletop) contracts + possibly pre-existing non-tabletop
      assertTrue(
          totalElements >= 2, "Expected at least 2 non-tabletop results but got " + totalElements);

      // Verify no email injector ID appears in the results
      List<List<String>> injectorIds = JsonPath.read(response, "$.content[*].action_injectors");
      for (List<String> ids : injectorIds) {
        assertFalse(
            ids.contains(emailInjectorId),
            "Non-tabletop search should not include email injector contracts");
      }
    }

    @Test
    @DisplayName("Searching non-tabletop threat arsenal should exclude all tabletop injector types")
    void given_nonTabletopSearch_should_excludeAllTabletopInjectorTypes() throws Exception {
      // Arrange — create contracts for each tabletop type (SMS, challenge, channel)
      Injector smsInjector =
          injectorRepository.save(
              InjectorFixture.createInjector(
                  UUID.randomUUID().toString(), "OVH SMS", "openaev_ovh_sms"));
      Injector challengeInjector =
          injectorRepository.save(
              InjectorFixture.createInjector(
                  UUID.randomUUID().toString(), "Challenge", "openaev_challenge"));
      Injector channelInjector =
          injectorRepository.save(
              InjectorFixture.createInjector(
                  UUID.randomUUID().toString(), "Channel", "openaev_channel"));

      injectorContractComposer
          .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
          .withInjector(smsInjector)
          .withDomain(domain1)
          .persist();
      injectorContractComposer
          .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
          .withInjector(challengeInjector)
          .withDomain(domain1)
          .persist();
      injectorContractComposer
          .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
          .withInjector(channelInjector)
          .withDomain(domain1)
          .persist();

      SearchPaginationInput input = PaginationFixture.getDefault().build();

      // Act
      String response =
          mvc.perform(
                  post(THREAT_ARSENAL_URI + "/search/non-tabletop")
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input)))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert — none of the tabletop injector IDs should appear
      List<List<String>> injectorIds = JsonPath.read(response, "$.content[*].action_injectors");
      List<String> tabletopInjectorIds =
          List.of(
              emailInjectorId,
              smsInjector.getId(),
              challengeInjector.getId(),
              channelInjector.getId());
      for (List<String> ids : injectorIds) {
        for (String tabletopId : tabletopInjectorIds) {
          assertFalse(
              ids.contains(tabletopId),
              "Non-tabletop search should not include tabletop injector " + tabletopId);
        }
      }
    }

    @Test
    @DisplayName(
        "Searching non-tabletop threat arsenal with domain filter should return only matching"
            + " non-tabletop contracts")
    void given_nonTabletopSearchWithDomainFilter_should_returnFilteredResults() throws Exception {
      // Arrange
      SearchPaginationInput input =
          PaginationFixture.simpleSearchWithAndOperator(
              "action_domains", domain2.get().getId(), Filters.FilterOperator.contains);

      // Act
      String response =
          mvc.perform(
                  post(THREAT_ARSENAL_URI + "/search/non-tabletop")
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input)))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert — only domain2 payload-based (non-tabletop) contract should be returned
      int totalElements = JsonPath.read(response, "$.totalElements");
      assertTrue(
          totalElements >= 1,
          "Expected at least 1 non-tabletop result for domain2 but got " + totalElements);

      // Verify no email injector ID appears in the results
      List<List<String>> injectorIds = JsonPath.read(response, "$.content[*].action_injectors");
      for (List<String> ids : injectorIds) {
        assertFalse(
            ids.contains(emailInjectorId),
            "Non-tabletop search with domain filter should not include email injector contracts");
      }
    }

    @Test
    @DisplayName(
        "Searching non-tabletop threat arsenal with tag filter should return only matching"
            + " non-tabletop contracts")
    void given_nonTabletopSearchWithTagFilter_should_returnFilteredResults() throws Exception {
      // Arrange
      SearchPaginationInput input =
          PaginationFixture.simpleSearchWithAndOperator(
              "action_tags", tag.get().getId(), Filters.FilterOperator.contains);

      // Act
      String response =
          mvc.perform(
                  post(THREAT_ARSENAL_URI + "/search/non-tabletop")
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input)))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert — tag1 is only on an email injector contract, so non-tabletop should return 0
      int totalElements = JsonPath.read(response, "$.totalElements");
      assertEquals(
          0, totalElements, "Tag filter for email-only tag should return 0 non-tabletop results");
    }
  }

  @Nested
  @DisplayName("Search Threat Arsenal Actions with different user access right")
  class SearchThreatArsenalActionsWithDifferentUsersAccessRight {
    private int preExistingContractsCount;
    private List<InjectorContract> injectorContractsCreated = new ArrayList<>();

    private InjectorContract createStaticInjectorContract() {
      InjectorContractComposer.Composer icComposer =
          injectorContractComposer
              .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
              .withDomain(domainComposer.forDomain(DomainFixture.getRandomDomain()).persist())
              .withInjector(injectorFixture.getWellKnownOaevImplantInjector());
      return icComposer.persist().get();
    }

    @BeforeEach
    void setUp() {
      injectorContractsCreated.clear();
      preExistingContractsCount = (int) injectorContractRepository.count();
      injectorContractsCreated.add(createStaticInjectorContract());
      injectorContractsCreated.add(createStaticInjectorContract());
      injectorContractsCreated.add(createStaticInjectorContract());
    }

    private static Stream<Arguments> userTestCases() {
      return Stream.of(
          Arguments.of(
              "User with no groups",
              UserTestHelper.UserType.NO_GROUPS,
              0, // number of granted threat Arsenal action
              false // shouldSeeAllContracts
              ),
          Arguments.of(
              "Admin user",
              UserTestHelper.UserType.ADMIN,
              0, // number of granted threat Arsenal action
              true // Admin sees all
              ),
          Arguments.of(
              "User with BYPASS capability",
              UserTestHelper.UserType.WITH_BYPASS,
              0, // number of granted threat Arsenal action
              true // BYPASS users should see all
              ),
          Arguments.of(
              "User with ACCESS_THREAT_ARSENALS capability",
              UserTestHelper.UserType.WITH_ACCESS_THREAT_ARSENALS,
              0, // number of granted threat Arsenal action
              true // ACCESS_THREAT_ARSENALS users should see all actions
              ),
          Arguments.of(
              "User with OBSERVER grant on threat arsenal",
              UserTestHelper.UserType.NO_GROUPS,
              2, // number of granted threat Arsenal action
              false // users should see granted actions only
              ));
    }

    @ParameterizedTest(name = "{index} - {0}")
    @MethodSource("userTestCases")
    @DisplayName("GET /threat-arsenals - Test access control for different user types")
    void given_user_should_searchThreatArsenal(
        String testCase,
        UserTestHelper.UserType userType,
        int grantedActionNumber,
        boolean shouldSeeAllContracts)
        throws Exception {

      List<String> grantedResourceIds = new ArrayList<>();
      for (int i = 0; i < grantedActionNumber; i++) {
        grantedResourceIds.add(injectorContractsCreated.get(i).getId());
      }
      // Create test user based on type
      User testUser = userTestHelper.createTestUser(userType, grantedResourceIds).persist().get();
      // injectors_contracts is tenant-active: a user with no tenant membership resolves no scope
      // and sees nothing regardless of RBAC. The static contracts below are created in the default
      // tenant.
      tenantHelper.attachUserToTenant(testUser.getId(), Tenant.DEFAULT_TENANT_UUID);
      Authentication auth = buildAuthenticationToken(testUser);

      String response =
          mvc.perform(
                  post(THREAT_ARSENAL_URI + "/search")
                      .with(authentication(auth))
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(PaginationFixture.getDefault().build())))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Verify the response based on user permissions
      int totalElements = JsonPath.read(response, "$.totalElements");
      if (shouldSeeAllContracts) {
        // Admin, BYPASS, ACCESS_THREAT_ARSENALS users see everything
        assertEquals(preExistingContractsCount + 3, totalElements);
      } else {
        // User with no groups only sees contracts granted
        assertEquals(grantedActionNumber, totalElements);
      }
    }
  }

  @Nested
  @WithMockUser(isAdmin = true)
  @DisplayName("Update Threat Arsenal Action")
  class UpdateThreatArsenalAction {

    @Test
    @DisplayName("Updating a command line action should update name, description, and domains")
    void given_validUpdateInput_should_updatePayloadAndInjectorContract() throws Exception {
      // Arrange
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      Domain newDomain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      ThreatArsenalActionCreateInput createInput =
          ThreatArsenalInputFixture.createDefaultCommandLineAction(List.of(domain.getId()));

      String createResponse =
          mvc.perform(
                  post(THREAT_ARSENAL_URI)
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(createInput)))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      String actionId = JsonPath.read(createResponse, "$.injector_contract_id");

      ThreatArsenalActionUpdateInput updateInput =
          new ThreatArsenalActionUpdateInput(
              "Updated name",
              new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Windows},
              "Updated description",
              "powershell",
              "echo updated",
              Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES,
              new BaseInjectExpectation.EXPECTATION_TYPE[] {},
              Collections.emptyMap(),
              null,
              null,
              null,
              null,
              null,
              null,
              null,
              Collections.emptyList(),
              Collections.emptyList(),
              null,
              null,
              List.of(newDomain.getId()),
              null);

      // Act
      String updateResponse =
          mvc.perform(
                  put(THREAT_ARSENAL_URI + "/" + actionId)
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(updateInput)))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      String payloadId = JsonPath.read(updateResponse, "$.action_payload.payload_id");
      Payload payload = payloadRepository.findById(payloadId).orElse(null);
      assertNotNull(payload);
      assertEquals("Updated name", payload.getName());
      assertEquals("Updated description", payload.getDescription());
      assertInstanceOf(Command.class, payload);
      assertEquals("echo updated", ((Command) payload).getContent());

      InjectorContract contract =
          injectorContractRepository.findInjectorContractByPayload(payload).orElse(null);
      assertNotNull(contract);
      assertEquals(1, contract.getDomains().size());
      assertEquals(newDomain.getId(), contract.getDomains().iterator().next().getId());
    }

    @Test
    @DisplayName("Updating a payload-based action without execution arch should return a clean 400")
    void given_missingExecutionArch_should_returnBadRequest() throws Exception {
      // A payload-based update requires action_execution_arch. A missing value is a caller
      // mistake, so the API must answer a clean 400 (with an actionable message the agent can
      // self-correct on), never a 500 / raw IllegalArgumentException.
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      ThreatArsenalActionCreateInput createInput =
          ThreatArsenalInputFixture.createDefaultCommandLineAction(List.of(domain.getId()));

      String createResponse =
          mvc.perform(
                  post(THREAT_ARSENAL_URI)
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(createInput)))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      String actionId = JsonPath.read(createResponse, "$.injector_contract_id");

      ThreatArsenalActionUpdateInput updateInput =
          new ThreatArsenalActionUpdateInput(
              "Updated name",
              new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Windows},
              "Updated description",
              "powershell",
              "echo updated",
              null, // action_execution_arch missing
              new BaseInjectExpectation.EXPECTATION_TYPE[] {},
              Collections.emptyMap(),
              null,
              null,
              null,
              null,
              null,
              null,
              null,
              Collections.emptyList(),
              Collections.emptyList(),
              null,
              null,
              List.of(domain.getId()),
              null);

      mvc.perform(
              put(THREAT_ARSENAL_URI + "/" + actionId)
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(updateInput)))
          .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("Updating a payload-based action without expectations should return a clean 400")
    void given_missingExpectations_should_returnBadRequest() throws Exception {
      // Same contract as the execution-arch case: a payload-based update requires
      // action_expectations, and a missing value must map to a clean 400 the agent can correct.
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      ThreatArsenalActionCreateInput createInput =
          ThreatArsenalInputFixture.createDefaultCommandLineAction(List.of(domain.getId()));

      String createResponse =
          mvc.perform(
                  post(THREAT_ARSENAL_URI)
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(createInput)))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      String actionId = JsonPath.read(createResponse, "$.injector_contract_id");

      ThreatArsenalActionUpdateInput updateInput =
          new ThreatArsenalActionUpdateInput(
              "Updated name",
              new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Windows},
              "Updated description",
              "powershell",
              "echo updated",
              Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES,
              null, // action_expectations missing
              Collections.emptyMap(),
              null,
              null,
              null,
              null,
              null,
              null,
              null,
              Collections.emptyList(),
              Collections.emptyList(),
              null,
              null,
              List.of(domain.getId()),
              null);

      mvc.perform(
              put(THREAT_ARSENAL_URI + "/" + actionId)
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(updateInput)))
          .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("Updating an action with omitted tag and attack pattern id lists should succeed")
    void given_nullTagAndAttackPatternIds_should_updatePayloadWithInjectorContract()
        throws Exception {
      // Regression test: same null id collection issue as creation - the action -> payload
      // update conversion copies the action DTO's nullable id lists onto the payload update
      // input, and the nulls used to reach findAllById ("Ids must not be null", HTTP 400).
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      ThreatArsenalActionCreateInput createInput =
          ThreatArsenalInputFixture.createDefaultCommandLineAction(List.of(domain.getId()));

      String createResponse =
          mvc.perform(
                  post(THREAT_ARSENAL_URI)
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(createInput)))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      String actionId = JsonPath.read(createResponse, "$.injector_contract_id");

      ThreatArsenalActionUpdateInput updateInput =
          new ThreatArsenalActionUpdateInput(
              "Updated without associations",
              new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Linux},
              null,
              "bash",
              "echo updated",
              Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES,
              new BaseInjectExpectation.EXPECTATION_TYPE[] {},
              Collections.emptyMap(),
              null,
              null,
              null,
              null,
              null,
              null,
              null,
              null, // action_tags omitted from the JSON payload
              null, // action_attack_patterns omitted from the JSON payload
              null,
              null,
              List.of(domain.getId()),
              null);

      mvc.perform(
              put(THREAT_ARSENAL_URI + "/" + actionId)
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(updateInput)))
          .andExpect(status().is2xxSuccessful());
    }

    @Test
    @DisplayName(
        "Updating a non-payload injector contract should only work with tags domains and TTP")
    void given_nonPayloadContract_should_onlyUpdateDomainTagAndTTP() throws Exception {
      // Arrange — create a non-payload injector contract via composer
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      Tag tag = tagComposer.forTag(TagFixture.getTagWithText("New tag")).persist().get();
      AttackPattern attackPattern =
          attackPatternComposer
              .forAttackPattern(AttackPatternFixture.createDefaultAttackPattern())
              .persist()
              .get();
      InjectorContract nonPayloadContract =
          injectorContractComposer
              .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
              .withInjector(injectorFixture.getWellKnownEmailInjector(false))
              .withDomain(domainComposer.forDomain(DomainFixture.getRandomDomain()))
              .persist()
              .get();

      ThreatArsenalActionUpdateInput updateInput =
          new ThreatArsenalActionUpdateInput(
              "Should fail",
              new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Linux},
              null,
              "bash",
              "echo fail",
              Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES,
              new BaseInjectExpectation.EXPECTATION_TYPE[] {},
              Collections.emptyMap(),
              null,
              null,
              null,
              null,
              null,
              null,
              null,
              List.of(tag.getId()),
              List.of(attackPattern.getId()),
              null,
              null,
              List.of(domain.getId()),
              null);

      // Act & Assert
      mvc.perform(
              put(THREAT_ARSENAL_URI + "/" + nonPayloadContract.getId())
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(updateInput)))
          .andExpect(status().is2xxSuccessful());

      // Assert
      InjectorContract injectorContractUpdated =
          injectorContractRepository.findById(nonPayloadContract.getId()).orElse(null);
      assertNotNull(injectorContractUpdated);
      assertEquals(
          nonPayloadContract.getLabels(),
          injectorContractUpdated.getLabels(),
          "Labels should remain unchanged for non-payload contracts");
      assertEquals(1, injectorContractUpdated.getDomains().size());
      assertEquals(domain.getId(), injectorContractUpdated.getDomains().iterator().next().getId());
      assertEquals(1, injectorContractUpdated.getAttackPatterns().size());
      assertEquals(
          attackPattern.getId(),
          injectorContractUpdated.getAttackPatterns().iterator().next().getId());
      assertEquals(1, injectorContractUpdated.getTags().size());
      assertEquals(tag.getId(), injectorContractUpdated.getTags().iterator().next().getId());
    }

    @Test
    @DisplayName("Updating an action with null arch should fail with BAD REQUEST")
    void given_nullArch_should_returnBadRequest() throws Exception {
      // Arrange
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      ThreatArsenalActionCreateInput createInput =
          ThreatArsenalInputFixture.createDefaultCommandLineAction(List.of(domain.getId()));

      String createResponse =
          mvc.perform(
                  post(THREAT_ARSENAL_URI)
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(createInput)))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      String actionId = JsonPath.read(createResponse, "$.injector_contract_id");

      ThreatArsenalActionUpdateInput updateInput =
          new ThreatArsenalActionUpdateInput(
              "Updated name",
              new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Linux},
              null,
              "bash",
              "echo hello",
              null,
              new BaseInjectExpectation.EXPECTATION_TYPE[] {},
              Collections.emptyMap(),
              null,
              null,
              null,
              null,
              null,
              null,
              null,
              Collections.emptyList(),
              Collections.emptyList(),
              null,
              null,
              List.of(domain.getId()),
              null);

      // Act & Assert
      mvc.perform(
              put(THREAT_ARSENAL_URI + "/" + actionId)
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(updateInput)))
          .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("Updating an action that keeps a name another payload also uses should succeed")
    void given_unchangedNameSharedWithAnotherPayload_should_updateAction() throws Exception {
      // Arrange
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      ThreatArsenalActionCreateInput createInput =
          ThreatArsenalInputFixture.createDefaultCommandLineAction(List.of(domain.getId()));
      String actionId = createAction(createInput);
      persistPayloadNamed(createInput.name());

      // Act & Assert
      mvc.perform(
              put(THREAT_ARSENAL_URI + "/" + actionId)
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(updateInputNamed(createInput.name(), domain))))
          .andExpect(status().is2xxSuccessful());
    }

    @Test
    @DisplayName("Renaming an action to the name of another payload should fail")
    void given_nameOfAnotherPayload_should_returnBadRequest() throws Exception {
      // Arrange
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      String actionId =
          createAction(
              ThreatArsenalInputFixture.createDefaultCommandLineAction(List.of(domain.getId())));
      String takenName = persistPayloadNamed("Name taken by another payload").getName();

      // Act & Assert
      mvc.perform(
              put(THREAT_ARSENAL_URI + "/" + actionId)
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(updateInputNamed(takenName, domain))))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.message").value(PayloadService.PAYLOAD_NAME_TAKEN));
    }

    private String createAction(ThreatArsenalActionCreateInput createInput) throws Exception {
      String response =
          mvc.perform(
                  post(THREAT_ARSENAL_URI)
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(createInput)))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();
      return JsonPath.read(response, "$.injector_contract_id");
    }

    // Saved without the name check, as a catalogue install does.
    private Payload persistPayloadNamed(String name) {
      Payload payload = PayloadFixture.createDefaultCommand();
      payload.setName(name);
      return payloadComposer.forPayload(payload).persist().get();
    }

    private ThreatArsenalActionUpdateInput updateInputNamed(String name, Domain domain) {
      return new ThreatArsenalActionUpdateInput(
          name,
          new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Linux},
          "This does something, maybe",
          "bash",
          "echo hello",
          Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES,
          new BaseInjectExpectation.EXPECTATION_TYPE[] {},
          Collections.emptyMap(),
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          Collections.emptyList(),
          Collections.emptyList(),
          null,
          null,
          List.of(domain.getId()),
          null);
    }
  }

  @Nested
  @WithMockUser(isAdmin = true)
  @DisplayName("Output element tags")
  class OutputElementTags {

    @Test
    @DisplayName(
        "Reading an action should return the tag and the finding flag of its output element")
    void given_outputElementWithTag_should_returnTagAndFindingFlag() throws Exception {
      // Arrange
      Tag tag = tagComposer.forTag(TagFixture.getTagWithText("Output tag")).persist().get();
      String actionId = createActionWithOutputElementTag(tag);

      // Act
      String response =
          mvc.perform(get(THREAT_ARSENAL_URI + "/" + actionId))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      String element = "$.action_output_parsers[0].output_parser_contract_output_elements[0]";
      List<String> tagIds = JsonPath.read(response, element + ".contract_output_element_tags");
      assertThat(tagIds).containsExactly(tag.getId());
      Boolean isFinding = JsonPath.read(response, element + ".contract_output_element_is_finding");
      assertTrue(isFinding);
    }

    @Test
    @DisplayName("Updating an existing output element should replace its tags")
    void given_existingParserAndElementIds_should_replaceElementTags() throws Exception {
      // Arrange
      Tag oldTag = tagComposer.forTag(TagFixture.getTagWithText("Old output tag")).persist().get();
      Tag newTag = tagComposer.forTag(TagFixture.getTagWithText("New output tag")).persist().get();
      String actionId = createActionWithOutputElementTag(oldTag);
      OutputParser parser = payloadOf(actionId).getOutputParsers().iterator().next();
      ContractOutputElement element = parser.getContractOutputElements().iterator().next();

      // Act
      updateOutputParser(actionId, outputParserInput(parser.getId(), element.getId(), newTag));

      // Assert
      assertThat(outputElementTagIds(actionId)).containsExactly(newTag.getId());
    }

    @Test
    @DisplayName("Updating with unknown parser and element ids should create them with their tags")
    void given_unknownParserAndElementIds_should_createElementWithTags() throws Exception {
      // Arrange
      Tag tag = tagComposer.forTag(TagFixture.getTagWithText("Unknown ids tag")).persist().get();
      String actionId = createActionWithOutputElementTag(tag);
      String unknownParserId = UUID.randomUUID().toString();
      String unknownElementId = UUID.randomUUID().toString();

      // Act
      updateOutputParser(actionId, outputParserInput(unknownParserId, unknownElementId, tag));

      // Assert
      assertThat(outputElementTagIds(actionId)).containsExactly(tag.getId());
    }

    @Test
    @DisplayName("Saving an output element with a tag of another tenant should not link that tag")
    void given_tagOfAnotherTenant_should_notLinkItToTheOutputElement() throws Exception {
      // Arrange
      String otherTenantId = tenantHelper.createTenant("output-element-tags-other").getId();
      Tag otherTenantTag = TagFixture.getTagWithText("Other tenant output tag");
      otherTenantTag.setTenant(new Tenant(otherTenantId));
      tagComposer.forTag(otherTenantTag).persist();

      // Act: the action is written in the caller's tenant, the tag belongs to another one.
      String actionId = createActionWithOutputElementTag(otherTenantTag);

      // Assert
      assertThat(outputElementTagIds(actionId)).isEmpty();
    }

    private String createActionWithOutputElementTag(Tag tag) throws Exception {
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      ThreatArsenalActionCreateInput input =
          ThreatArsenalInputFixture.createCommandLineActionWithOutputParser(
              List.of(domain.getId()));
      input.outputParsers().stream()
          .flatMap(parser -> parser.getContractOutputElements().stream())
          .forEach(element -> element.setTagIds(List.of(tag.getId())));
      String response =
          mvc.perform(
                  post(THREAT_ARSENAL_URI)
                      .header("X-Tenant-Ids", Tenant.DEFAULT_TENANT_UUID)
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input)))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();
      return JsonPath.read(response, "$.injector_contract_id");
    }

    private OutputParserInput outputParserInput(String parserId, String elementId, Tag tag) {
      ContractOutputElementInput element = createDefaultContractOutputElementInputIPV6();
      element.setId(elementId);
      element.setRegexGroups(Set.of(createDefaultRegexGroupInputIPV6()));
      element.setTagIds(List.of(tag.getId()));
      OutputParserInput parser = createDefaultOutputParseInput();
      parser.setId(parserId);
      parser.setContractOutputElements(Set.of(element));
      return parser;
    }

    private void updateOutputParser(String actionId, OutputParserInput parser) throws Exception {
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      ThreatArsenalActionUpdateInput input =
          new ThreatArsenalActionUpdateInput(
              "Command line payload",
              new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Linux},
              "This does something, maybe",
              "bash",
              "echo hello",
              Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES,
              new BaseInjectExpectation.EXPECTATION_TYPE[] {},
              Collections.emptyMap(),
              null,
              null,
              null,
              null,
              null,
              null,
              null,
              Collections.emptyList(),
              Collections.emptyList(),
              null,
              Set.of(parser),
              List.of(domain.getId()),
              null);
      mvc.perform(
              put(THREAT_ARSENAL_URI + "/" + actionId)
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input)))
          .andExpect(status().is2xxSuccessful());
    }

    private Payload payloadOf(String actionId) {
      return injectorContractRepository.findById(actionId).orElseThrow().getPayload();
    }

    private List<String> outputElementTagIds(String actionId) {
      return payloadOf(actionId).getOutputParsers().stream()
          .flatMap(parser -> parser.getContractOutputElements().stream())
          .flatMap(element -> element.getTags().stream())
          .map(Tag::getId)
          .toList();
    }
  }

  @Nested
  @WithMockUser(isAdmin = true)
  @DisplayName("Duplicate Threat Arsenal Action")
  class DuplicateThreatArsenalAction {

    @Test
    @DisplayName("Duplicating a command line action should create a new independent action")
    void given_existingPayloadAction_should_createDuplicate() throws Exception {
      // Arrange
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      ThreatArsenalActionCreateInput createInput =
          ThreatArsenalInputFixture.createDefaultCommandLineAction(List.of(domain.getId()));

      String createResponse =
          mvc.perform(
                  post(THREAT_ARSENAL_URI)
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(createInput)))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      String originalActionId = JsonPath.read(createResponse, "$.injector_contract_id");
      String originalPayloadId = JsonPath.read(createResponse, "$.action_payload.payload_id");

      // Flush and clear to force Hibernate to reload from DB with discriminator column set
      entityManager.flush();
      entityManager.clear();

      // Act
      String duplicateResponse =
          mvc.perform(
                  post(THREAT_ARSENAL_URI + "/" + originalActionId + "/duplicate")
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      String duplicateActionId = JsonPath.read(duplicateResponse, "$.injector_contract_id");
      String duplicatePayloadId = JsonPath.read(duplicateResponse, "$.action_payload.payload_id");

      assertNotEquals(originalActionId, duplicateActionId);
      assertNotEquals(originalPayloadId, duplicatePayloadId);

      Payload duplicatePayload = payloadRepository.findById(duplicatePayloadId).orElse(null);
      assertNotNull(duplicatePayload);
      assertEquals(createInput.name() + DUPLICATE_SUFFIX, duplicatePayload.getName());
      assertInstanceOf(Command.class, duplicatePayload);
      assertEquals(createInput.content(), ((Command) duplicatePayload).getContent());

      InjectorContract duplicateContract =
          injectorContractRepository.findInjectorContractByPayload(duplicatePayload).orElse(null);
      assertNotNull(duplicateContract);
      assertEquals(1, duplicateContract.getDomains().size());
      assertEquals(domain.getId(), duplicateContract.getDomains().iterator().next().getId());
    }

    @Test
    @DisplayName(
        "Duplicating a non-payload injector contract should fail with BAD REQUEST, not NOT FOUND")
    void given_nonPayloadContract_should_returnBadRequestExplainingReuse() throws Exception {
      // Arrange
      InjectorContract nonPayloadContract =
          injectorContractComposer
              .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
              .withInjector(injectorFixture.getWellKnownEmailInjector(false))
              .withDomain(domainComposer.forDomain(DomainFixture.getRandomDomain()))
              .persist()
              .get();

      // Act & Assert - 404 used to look like a missing id; agents then invented
      // weaker original Commands instead of reusing the native injector as-is.
      // BadRequestException renders as an ErrorMessage payload, so pin the
      // assertions on its "message" field rather than on the raw body.
      mvc.perform(
              post(THREAT_ARSENAL_URI + "/" + nonPayloadContract.getId() + "/duplicate")
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.message", containsString("native injector")))
          .andExpect(jsonPath("$.message", containsString("cannot be duplicated")))
          .andExpect(jsonPath("$.message", containsString("injector contract id")));
    }

    @Test
    @DisplayName("Updating the original action after duplication should not affect the duplicate")
    void given_duplicatedAction_should_beIndependentFromOriginal() throws Exception {
      // Arrange — create and duplicate
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      Domain newDomain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      ThreatArsenalActionCreateInput createInput =
          ThreatArsenalInputFixture.createDefaultCommandLineAction(List.of(domain.getId()));

      String createResponse =
          mvc.perform(
                  post(THREAT_ARSENAL_URI)
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(createInput)))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      String originalActionId = JsonPath.read(createResponse, "$.injector_contract_id");

      // Flush and clear to force Hibernate to reload from DB with discriminator column set
      entityManager.flush();
      entityManager.clear();

      String duplicateResponse =
          mvc.perform(
                  post(THREAT_ARSENAL_URI + "/" + originalActionId + "/duplicate")
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      String duplicatePayloadId = JsonPath.read(duplicateResponse, "$.action_payload.payload_id");

      // Flush and clear again before update to ensure clean state
      entityManager.flush();
      entityManager.clear();

      // Act — update the original
      ThreatArsenalActionUpdateInput updateInput =
          new ThreatArsenalActionUpdateInput(
              "Original updated",
              new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Windows},
              "New description",
              "powershell",
              "echo original-updated",
              Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES,
              new BaseInjectExpectation.EXPECTATION_TYPE[] {},
              Collections.emptyMap(),
              null,
              null,
              null,
              null,
              null,
              null,
              null,
              Collections.emptyList(),
              Collections.emptyList(),
              null,
              null,
              List.of(newDomain.getId()),
              null);

      mvc.perform(
              put(THREAT_ARSENAL_URI + "/" + originalActionId)
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(updateInput)))
          .andExpect(status().is2xxSuccessful());

      // Assert — duplicate is unchanged
      Payload duplicatePayload = payloadRepository.findById(duplicatePayloadId).orElse(null);
      assertNotNull(duplicatePayload);
      assertEquals(createInput.name() + DUPLICATE_SUFFIX, duplicatePayload.getName());
      assertEquals(createInput.content(), ((Command) duplicatePayload).getContent());
    }
  }

  @Nested
  @WithMockUser(isAdmin = true)
  @DisplayName("Delete Threat Arsenal Action")
  class DeleteThreatArsenalAction {
    @Test
    @DisplayName("Deleting a non-payload-based action should fail with BAD REQUEST")
    void given_nonPayloadContract_should_returnFailed() throws Exception {
      // Arrange
      Injector emailInjector = injectorFixture.getWellKnownEmailInjector(false);
      InjectorContract nonPayloadContract =
          injectorContractComposer
              .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
              .withInjector(emailInjector)
              .withDomain(domainComposer.forDomain(DomainFixture.getRandomDomain()))
              .persist()
              .get();

      // Act & Assert
      mvc.perform(
              delete(tenantUri(TENANT_THREAT_ARSENAL_URI + "/" + nonPayloadContract.getId()))
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON))
          .andExpect(status().isNotFound())
          .andExpect(
              content()
                  .string(
                      containsString("Only payload-based or orphaned actions can be deleted.")));
    }

    @Test
    @DisplayName("Payload-based deletion should complete successfully.")
    void given_existingPayloadAction_should_delete() throws Exception {
      // Arrange — create and delete
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      ThreatArsenalActionCreateInput createInput =
          ThreatArsenalInputFixture.createDefaultCommandLineAction(List.of(domain.getId()));

      String createResponse =
          mvc.perform(
                  post(tenantUri(TENANT_THREAT_ARSENAL_URI))
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(createInput)))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      String originalActionId = JsonPath.read(createResponse, "$.injector_contract_id");

      // Flush and clear to force Hibernate to reload from DB with discriminator column set
      entityManager.flush();
      entityManager.clear();

      mvc.perform(
              delete(tenantUri(TENANT_THREAT_ARSENAL_URI + "/" + originalActionId))
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON))
          .andExpect(status().is2xxSuccessful());
    }
  }

  @Nested
  @WithMockUser(isAdmin = true)
  @DisplayName("Get security platform used in action remediation")
  class GetSecurityPlatformForActionRemediation {

    @Test
    @DisplayName("Getting security platforms for a non-payload-based action should fail")
    void given_nonPayloadContract_should_returnFailed() throws Exception {
      // Arrange
      Injector emailInjector = injectorFixture.getWellKnownEmailInjector(false);
      InjectorContract nonPayloadContract =
          injectorContractComposer
              .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
              .withInjector(emailInjector)
              .withDomain(domainComposer.forDomain(DomainFixture.getRandomDomain()))
              .persist()
              .get();

      // Act & Assert
      mvc.perform(
              get(tenantUri(
                      TENANT_THREAT_ARSENAL_URI
                          + "/"
                          + nonPayloadContract.getId()
                          + "/security-platforms"))
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON))
          .andExpect(status().isNotFound())
          .andExpect(
              content()
                  .string(
                      containsString(
                          "Only payload-based threat arsenal items can provide security platforms"
                              + " for action remediation.")));
    }

    @Test
    @DisplayName(
        "Getting security platforms for a payload-based action should return the associated"
            + " security platforms")
    void given_payloadContract_should_returnSecurityPlatformsForActionRemediation()
        throws Exception {
      // Arrange
      Injector oaevImplantInjector = injectorFixture.getWellKnownOaevImplantInjector();
      InjectorContract payloadContract =
          injectorContractComposer
              .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
              .withInjector(oaevImplantInjector)
              .withDomain(domainComposer.forDomain(DomainFixture.getRandomDomain()))
              .withPayload(
                  payloadComposer
                      .forPayload(PayloadFixture.createDefaultCommand())
                      .withDetectionRemediation(
                          detectionRemediationComposer
                              .forDetectionRemediation(
                                  DetectionRemediationFixture.createDefaultDetectionRemediation())
                              .withSecurityPlatform(
                                  securityPlatformComposer.forSecurityPlatform(
                                      SecurityPlatformFixture.createDefault(
                                          "CrowdStrike Falcon", "EDR"))))
                      .withDetectionRemediation(
                          detectionRemediationComposer
                              .forDetectionRemediation(
                                  DetectionRemediationFixture.createDefaultDetectionRemediation())
                              .withSecurityPlatform(
                                  securityPlatformComposer.forSecurityPlatform(
                                      SecurityPlatformFixture.createDefault(
                                          "Microsoft Defender", "EDR")))))
              .persist()
              .get();

      String response =
          mvc.perform(
                  get(tenantUri(
                          TENANT_THREAT_ARSENAL_URI
                              + "/"
                              + payloadContract.getId()
                              + "/security-platforms"))
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON))
              .andExpect(status().is2xxSuccessful())
              .andExpect(jsonPath("$.length()").value(2))
              .andReturn()
              .getResponse()
              .getContentAsString();

      List<String> securityPlatformNames = JsonPath.read(response, "$[*].asset_name");
      assertThat(securityPlatformNames)
          .containsExactlyInAnyOrder("CrowdStrike Falcon", "Microsoft Defender");
    }
  }

  @Nested
  @WithMockUser(isAdmin = true)
  @DisplayName("Action remediation")
  class ActionRemediation {

    @BeforeEach
    void enableRemediation() {
      originalDevFeatures = openAEVConfig.getEnabledDevFeatures();
      enableDevFeatures(PreviewFeature.MITIGATION_REMEDIATION);
    }

    @AfterEach
    void restoreDevFeatures() {
      setDevFeatures(originalDevFeatures);
    }

    private String createActionWithRemediation() throws Exception {
      ThreatArsenalActionCreateInput input =
          ThreatArsenalInputFixture.createCommandLineActionWithRemediation(List.of());
      String response =
          mvc.perform(
                  post(THREAT_ARSENAL_URI)
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input)))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();
      return JsonPath.read(response, "$.injector_contract_id");
    }

    private Remediation savedRemediation(String actionId) {
      entityManager.flush();
      return remediationRepository
          .findByTenantIdAndInjectorContractId(Tenant.DEFAULT_TENANT_UUID, actionId)
          .orElse(null);
    }

    @Test
    @DisplayName("Creating an action with a remediation should save it as written by a human")
    void given_remediationInInput_should_saveItAsHumanWritten() throws Exception {
      // Arrange
      String actionId = createActionWithRemediation();

      // Act & Assert
      mvc.perform(get(tenantUri(TENANT_THREAT_ARSENAL_URI + "/" + actionId)))
          .andExpect(status().isOk())
          .andExpect(
              jsonPath("$.action_remediation.threat_arsenal_remediation_title")
                  .value(RemediationFixture.REMEDIATION_TITLE))
          .andExpect(
              jsonPath("$.action_remediation.threat_arsenal_remediation_author").value("HUMAN"));
    }

    @Test
    @DisplayName("A remediation without a patch should be saved with its reason")
    void given_noPatchRemediation_should_saveTheReason() throws Exception {
      // Arrange
      ThreatArsenalActionCreateInput input =
          ThreatArsenalInputFixture.createCommandLineActionWithRemediation(
              List.of(), RemediationFixture.createNoPatchRemediationInput());

      // Act
      String response =
          mvc.perform(
                  post(THREAT_ARSENAL_URI)
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input)))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      String actionId = JsonPath.read(response, "$.injector_contract_id");
      mvc.perform(get(tenantUri(TENANT_THREAT_ARSENAL_URI + "/" + actionId)))
          .andExpect(status().isOk())
          .andExpect(
              jsonPath("$.action_remediation.threat_arsenal_remediation_patch_status")
                  .value("NO_PATCH"))
          .andExpect(
              jsonPath("$.action_remediation.threat_arsenal_remediation_no_patch_reason")
                  .value(RemediationFixture.NO_PATCH_REASON));
    }

    static Stream<Arguments> inconsistentNoPatchReasons() {
      return Stream.of(
          Arguments.of(RemediationPatchStatus.NO_PATCH, null),
          Arguments.of(RemediationPatchStatus.NO_PATCH, "  "),
          Arguments.of(RemediationPatchStatus.PATCH, "A reason without a missing patch"),
          Arguments.of(null, "A reason without a missing patch"));
    }

    @ParameterizedTest
    @MethodSource("inconsistentNoPatchReasons")
    @DisplayName("A no-patch reason should be required without a patch, and refused with one")
    void given_inconsistentNoPatchReason_should_refuseTheRemediation(
        RemediationPatchStatus patchStatus, String noPatchReason) throws Exception {
      // Arrange
      ThreatArsenalActionCreateInput input =
          ThreatArsenalInputFixture.createCommandLineActionWithRemediation(
              List.of(), RemediationFixture.withPatchStatus(patchStatus, noPatchReason));

      // Act & Assert
      mvc.perform(
              post(THREAT_ARSENAL_URI)
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input)))
          .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("Writing a remediation without an Enterprise Edition license should be refused")
    void given_noEnterpriseLicense_should_refuseTheRemediation() throws Exception {
      // Arrange
      when(enterpriseEditionService.isEnterpriseLicenseInactive(any())).thenReturn(true);
      ThreatArsenalActionCreateInput input =
          ThreatArsenalInputFixture.createCommandLineActionWithRemediation(List.of());

      // Act & Assert
      mvc.perform(
              post(THREAT_ARSENAL_URI)
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input)))
          .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName(
        "Reading an action without an Enterprise Edition license should hide its remediation")
    void given_noEnterpriseLicense_should_notSendTheRemediation() throws Exception {
      // Arrange
      String actionId = createActionWithRemediation();
      when(enterpriseEditionService.isEnterpriseLicenseInactive(any())).thenReturn(true);

      // Act & Assert
      mvc.perform(get(tenantUri(TENANT_THREAT_ARSENAL_URI + "/" + actionId)))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.action_remediation").value(nullValue()));
      assertNotNull(savedRemediation(actionId));
    }

    @Test
    @DisplayName(
        "With the preview feature off, the remediation should be ignored and not deletable")
    void given_previewFeatureOff_should_ignoreTheRemediation() throws Exception {
      // Arrange
      setDevFeatures(originalDevFeatures);

      // Act
      String actionId = createActionWithRemediation();

      // Assert
      assertNull(savedRemediation(actionId));
      mvc.perform(
              delete(tenantUri(TENANT_THREAT_ARSENAL_URI + "/" + actionId + "/remediation"))
                  .with(csrf()))
          .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("Deleting the remediation of an action should remove it")
    void given_actionWithRemediation_should_deleteIt() throws Exception {
      // Arrange
      String actionId = createActionWithRemediation();

      // Act
      mvc.perform(
              delete(tenantUri(TENANT_THREAT_ARSENAL_URI + "/" + actionId + "/remediation"))
                  .with(csrf()))
          .andExpect(status().isNoContent());

      // Assert
      assertNull(savedRemediation(actionId));
    }

    @Test
    @DisplayName("Duplicating an action should copy its remediation with the same author")
    void given_aiRemediation_should_stayAiOnTheDuplicate() throws Exception {
      // Arrange
      String actionId =
          JsonPath.read(
              mvc.perform(
                      post(THREAT_ARSENAL_URI)
                          .with(csrf())
                          .contentType(MediaType.APPLICATION_JSON)
                          .content(
                              asJsonString(
                                  ThreatArsenalInputFixture.createDefaultCommandLineAction(
                                      List.of()))))
                  .andExpect(status().is2xxSuccessful())
                  .andReturn()
                  .getResponse()
                  .getContentAsString(),
              "$.injector_contract_id");
      InjectorContract action = injectorContractRepository.findById(actionId).orElseThrow();
      remediationRepository.save(RemediationFixture.createAiRemediation(action));
      entityManager.flush();
      entityManager.clear();

      // Act
      String duplicateResponse =
          mvc.perform(post(THREAT_ARSENAL_URI + "/" + actionId + "/duplicate").with(csrf()))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      String duplicateId = JsonPath.read(duplicateResponse, "$.injector_contract_id");
      assertEquals(GuidanceAuthor.AI, savedRemediation(duplicateId).getAuthor());
      assertFalse(savedRemediation(duplicateId).isOutdated());
      assertEquals(GuidanceAuthor.AI, savedRemediation(actionId).getAuthor());
    }

    static Stream<Arguments> invalidContents() {
      return Stream.of(
          Arguments.of(content(List.of(new GuidanceStep(" ", null, null, null, null)), List.of())),
          Arguments.of(content(Collections.singletonList(null), List.of())),
          Arguments.of(
              content(List.of(), List.of(new GuidanceReference("Click", "javascript:alert(1)")))),
          Arguments.of(content(List.of(), List.of(new GuidanceReference("Advisory", null)))),
          Arguments.of(
              new GuidanceContent(
                  null, List.of(), List.of(), List.of(" "), null, null, List.of())));
    }

    private static GuidanceContent content(
        List<GuidanceStep> steps, List<GuidanceReference> references) {
      return new GuidanceContent(null, steps, List.of(), List.of(), null, null, references);
    }

    @ParameterizedTest
    @MethodSource("invalidContents")
    @DisplayName("A step without a title, a blank prerequisite or a non-web link should be refused")
    void given_invalidContent_should_refuseTheRemediation(GuidanceContent content)
        throws Exception {
      // Arrange
      ThreatArsenalActionCreateInput input =
          ThreatArsenalInputFixture.createCommandLineActionWithRemediation(
              List.of(), RemediationFixture.withContent(content));

      // Act & Assert
      mvc.perform(
              post(THREAT_ARSENAL_URI)
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input)))
          .andExpect(status().isBadRequest());
    }

    // The action as created by createActionWithRemediation: saving it again makes no new version.
    private String saveSameAction(String actionId, ThreatArsenalRemediationInput remediation)
        throws Exception {
      ThreatArsenalActionUpdateInput input =
          new ThreatArsenalActionUpdateInput(
              "Command line payload",
              new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Linux},
              "This does something, maybe",
              "bash",
              "echo hello",
              Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES,
              new BaseInjectExpectation.EXPECTATION_TYPE[] {},
              Collections.emptyMap(),
              null,
              null,
              null,
              null,
              null,
              null,
              null,
              Collections.emptyList(),
              Collections.emptyList(),
              null,
              null,
              List.of(),
              remediation);
      String response =
          mvc.perform(
                  put(THREAT_ARSENAL_URI + "/" + actionId)
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input)))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();
      return JsonPath.read(response, "$.injector_contract_id");
    }

    private void markWrittenByAi(String actionId, boolean outdated) {
      Remediation remediation = savedRemediation(actionId);
      remediation.setAuthor(GuidanceAuthor.AI);
      remediation.setOutdated(outdated);
      remediationRepository.save(remediation);
      entityManager.flush();
      entityManager.clear();
    }

    @Test
    @DisplayName("Saving an outdated remediation unchanged should mark it reviewed, same author")
    void given_sameContent_should_keepTheAuthorAndClearOutdated() throws Exception {
      // Arrange
      String actionId = createActionWithRemediation();
      markWrittenByAi(actionId, true);

      // Act
      String savedId = saveSameAction(actionId, RemediationFixture.createDefaultRemediationInput());

      // Assert
      assertEquals(actionId, savedId, "the same content must not make a new version");
      Remediation saved = savedRemediation(actionId);
      assertEquals(GuidanceAuthor.AI, saved.getAuthor());
      assertFalse(saved.isOutdated(), "saving it unchanged means the user reviewed it");
    }

    @Test
    @DisplayName("Changing an AI remediation should make it the person's and up to date")
    void given_changedContent_should_becomeHumanAndUpToDate() throws Exception {
      // Arrange
      String actionId = createActionWithRemediation();
      markWrittenByAi(actionId, true);

      // Act
      saveSameAction(actionId, RemediationFixture.withTitle("Apply the vendor patch first"));

      // Assert
      Remediation saved = savedRemediation(actionId);
      assertEquals("Apply the vendor patch first", saved.getTitle());
      assertEquals(GuidanceAuthor.HUMAN, saved.getAuthor());
      assertFalse(saved.isOutdated());
    }

    @Test
    @DisplayName("A new version of an action should get its remediation marked as outdated")
    void given_humanRemediation_should_beOutdatedOnTheNewVersion() throws Exception {
      // Arrange: a content change of a local payload adds a version.
      enableDevFeatures(PreviewFeature.MITIGATION_REMEDIATION);
      String actionId = createActionWithRemediation();
      entityManager.flush();
      entityManager.clear();
      ThreatArsenalActionUpdateInput updateInput =
          new ThreatArsenalActionUpdateInput(
              "Command line payload",
              new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Linux},
              "This does something, maybe",
              "bash",
              "echo updated",
              Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES,
              new BaseInjectExpectation.EXPECTATION_TYPE[] {},
              Collections.emptyMap(),
              null,
              null,
              null,
              null,
              null,
              null,
              null,
              Collections.emptyList(),
              Collections.emptyList(),
              null,
              null,
              List.of(),
              null);

      // Act
      String updateResponse =
          mvc.perform(
                  put(THREAT_ARSENAL_URI + "/" + actionId)
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(updateInput)))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      String newVersionId = JsonPath.read(updateResponse, "$.injector_contract_id");
      assertNotEquals(actionId, newVersionId);
      Remediation copied = savedRemediation(newVersionId);
      Remediation original = savedRemediation(actionId);
      assertEquals(GuidanceAuthor.HUMAN, copied.getAuthor());
      assertTrue(copied.isOutdated());
      assertEquals(GuidanceAuthor.HUMAN, original.getAuthor());
      assertFalse(original.isOutdated());
    }

    @Test
    @DisplayName("Reading an atomic testing should send the remediation of its action")
    void given_injectOfActionWithRemediation_should_sendTheRemediation() throws Exception {
      // Arrange
      String actionId = createActionWithRemediation();
      InjectorContract action = injectorContractRepository.findById(actionId).orElseThrow();
      Inject inject =
          injectRepository.save(InjectFixture.createInject(action, "Inject with a remediation"));
      entityManager.flush();
      entityManager.clear();

      // Act & Assert
      mvc.perform(get(ATOMIC_TESTING_URI + "/" + inject.getId()))
          .andExpect(status().isOk())
          .andExpect(
              jsonPath("$.inject_remediation.threat_arsenal_remediation_title")
                  .value(RemediationFixture.REMEDIATION_TITLE));
    }
  }

  // Sets the preview features as the platform configuration would and clears the cache in front of
  // isFeatureEnabled, so the change is seen. A Mockito spy cannot do it: the cache answers before
  // it.
  private void setDevFeatures(String value) {
    openAEVConfig.setEnabledDevFeatures(value);
    Cache global = cacheManager.getCache("global");
    if (global != null) {
      global.clear();
    }
  }

  private void enableDevFeatures(PreviewFeature... features) {
    StringJoiner value = new StringJoiner(",");
    if (originalDevFeatures != null && !originalDevFeatures.isBlank()) {
      value.add(originalDevFeatures);
    }
    Arrays.stream(features).map(PreviewFeature::name).forEach(value::add);
    setDevFeatures(value.toString());
  }
}
