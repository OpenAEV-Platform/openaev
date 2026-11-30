package io.openaev.api.detection_remediation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.api.detection_remediation.dto.PayloadInput;
import io.openaev.authorisation.HttpClientFactory;
import io.openaev.collectors.utils.CollectorsUtils;
import io.openaev.database.model.*;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.rest.payload.form.DetectionRemediationInput;
import io.openaev.utils.fixtures.*;
import io.openaev.utils.fixtures.composers.*;
import io.openaev.utils.fixtures.files.AttackPatternFixture;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.annotation.Resource;
import jakarta.persistence.EntityManager;
import java.lang.reflect.Field;
import java.util.*;
import java.util.stream.Collectors;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.http.ClassicHttpRequest;
import org.apache.hc.core5.http.io.HttpClientResponseHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("Get detection and remediation rule using AI")
public class DetectionRemediationApiTest extends IntegrationTest {

  @MockitoBean private EnterpriseEditionService enterpriseEdition;
  @MockitoBean private CloseableHttpClient httpClient;
  @MockitoSpyBean private HttpClientFactory httpClientFactory;
  @Autowired private MockMvc mockMvc;
  @Autowired private InjectorFixture injectorFixture;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private PayloadComposer payloadComposer;
  @Autowired private DetectionRemediationComposer detectionRemediationComposer;
  @Autowired private DocumentComposer documentComposer;
  @Autowired private SecurityPlatformComposer securityPlatformComposer;
  @Autowired private AttackPatternComposer attackPatternComposer;
  @Autowired private DomainComposer domainComposer;
  @Autowired private EntityManager entityManager;
  @Resource protected ObjectMapper mapper;

  private SecurityPlatform crowdstrikePlatform;
  private SecurityPlatform splunkPlatform;

  @BeforeEach
  void setupSecurityPlatforms() {
    crowdstrikePlatform =
        securityPlatformComposer
            .forSecurityPlatform(SecurityPlatformFixture.createDefault("CrowdStrike Falcon", "EDR"))
            .persist()
            .get();
    splunkPlatform =
        securityPlatformComposer
            .forSecurityPlatform(
                SecurityPlatformFixture.createDefault("Splunk Enterprise Security", "SIEM"))
            .persist()
            .get();
  }

  // -- TEST API : POST api/detection-remediations/ai/rules/{securityPlatformId} --

  @Test
  @DisplayName("Generate AI rules detection remediation by payload , EE not available")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  public void getDetectionRemediationRuleByPayloadWithoutLicenceEE() {
    // -- PREPARE -
    Command payload =
        (Command) payloadComposer.forPayload(PayloadFixture.createDefaultCommand()).get();

    PayloadInput input = payloadComposer.forPayloadInput(payload, List.of(), List.of());

    doReturn(httpClient).when(httpClientFactory).httpClientCustom();
    when(enterpriseEdition.getEncodedCertificate()).thenCallRealMethod();

    // -- EXECUTE --
    assertThatThrownBy(
            () ->
                mockMvc.perform(
                    post(DetectionRemediationApi.DETECTION_REMEDIATION_URI
                            + "/rules/"
                            + crowdstrikePlatform.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(input))
                        .with(csrf())))
        .hasCauseInstanceOf(IllegalStateException.class)
        .hasMessage(
            "Request processing failed: java.lang.IllegalStateException: Enterprise Edition is not available");
  }

  @Test
  @DisplayName("Generate AI rules detection remediation by payload for unknown security platform")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  public void getDetectionRemediationRuleByPayloadForUnknownSecurityPlatform() throws Exception {
    // -- PREPARE -
    Command payload =
        (Command) payloadComposer.forPayload(PayloadFixture.createDefaultCommand()).get();

    PayloadInput input = payloadComposer.forPayloadInput(payload, List.of(), List.of());

    // -- EXECUTE --
    MockHttpServletResponse output =
        mockMvc
            .perform(
                post(DetectionRemediationApi.DETECTION_REMEDIATION_URI
                        + "/rules/security_platform_unknown")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(input))
                    .with(csrf()))
            .andReturn()
            .getResponse();

    // -- ASSERT --
    assertThat(output.getStatus()).isEqualTo(404);
    String response = JsonPath.read(output.getContentAsString(), "$.message");
    assertThat(response)
        .isEqualTo("Element not found: Security platform not found: security_platform_unknown");
  }

  @Test
  @DisplayName(
      "Generate AI rules detection remediation by payload for a security platform without AI vendor")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  public void getDetectionRemediationRuleByPayloadForUnsupportedSecurityPlatform()
      throws Exception {
    // -- PREPARE -
    Command payload =
        (Command) payloadComposer.forPayload(PayloadFixture.createDefaultCommand()).get();

    PayloadInput input = payloadComposer.forPayloadInput(payload, List.of(), List.of());

    // A platform whose name matches no AI rule vendor (neither crowdstrike nor splunk)
    SecurityPlatform unsupportedPlatform =
        securityPlatformComposer
            .forSecurityPlatform(SecurityPlatformFixture.createDefault("SentinelOne", "EDR"))
            .persist()
            .get();

    when(enterpriseEdition.getEncodedCertificate()).thenReturn("certificate");

    // -- EXECUTE / ASSERT --
    mockMvc
        .perform(
            post(DetectionRemediationApi.DETECTION_REMEDIATION_URI
                    + "/rules/"
                    + unsupportedPlatform.getId())
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(input))
                .with(csrf()))
        .andExpect(status().isNotImplemented());
  }

  @Test
  @DisplayName(
      "Generate AI rules detection remediation by payload with bad structured response webservice")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  public void getDetectionRemediationRuleByPayloadWithBadDetectionRemediationAIResponse()
      throws Exception {
    // -- PREPARE -
    Command payload =
        (Command) payloadComposer.forPayload(PayloadFixture.createDefaultCommand()).get();

    PayloadInput input = payloadComposer.forPayloadInput(payload, List.of(), List.of());

    // -- MOCKING EXTERNAL WEBSERVICE CALL --
    String detectionRemediationAIResponse = getBadDetectionRemediationAIResponse();
    doReturn(httpClient).when(httpClientFactory).httpClientCustom();
    when(httpClient.execute(
            Mockito.any(ClassicHttpRequest.class), Mockito.any(HttpClientResponseHandler.class)))
        .thenAnswer(inv -> detectionRemediationAIResponse);

    // -- EXECUTE --
    mockMvc
        .perform(
            post(DetectionRemediationApi.DETECTION_REMEDIATION_URI
                    + "/rules/"
                    + crowdstrikePlatform.getId())
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(input))
                .with(csrf()))
        .andExpect(status().isBadGateway());
  }

  @Test
  @DisplayName(
      "Generate AI rules detection remediation by payload with retry until service unavailable")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  public void
      getDetectionRemediationRuleByPayloadWithRetryDetectionRemediationAIResponseUnavailable()
          throws Exception {
    // -- PREPARE -
    Command payload =
        (Command) payloadComposer.forPayload(PayloadFixture.createDefaultCommand()).get();

    PayloadInput input = payloadComposer.forPayloadInput(payload, List.of(), List.of());

    // -- MOCKING EXTERNAL WEBSERVICE CALL --
    when(enterpriseEdition.getEncodedCertificate()).thenReturn("certificate");
    doReturn(httpClient).when(httpClientFactory).httpClientCustom();
    when(httpClient.execute(
            Mockito.any(ClassicHttpRequest.class), Mockito.any(HttpClientResponseHandler.class)))
        .thenAnswer(
            inv -> {
              Object[] args = inv.getArguments();
              Field f = args[1].getClass().getDeclaredField("arg$3");
              f.setAccessible(true);
              Integer retry = (Integer) f.get(args[1]);
              return switch (retry) {
                case 1, 2, 3 -> null;
                case null, default -> throw new IllegalStateException("Not expected retry");
              };
            });

    // -- EXECUTE --
    mockMvc
        .perform(
            post(DetectionRemediationApi.DETECTION_REMEDIATION_URI
                    + "/rules/"
                    + crowdstrikePlatform.getId())
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(input))
                .with(csrf()))
        .andExpect(status().isServiceUnavailable());
  }

  @Test
  @DisplayName(
      "Generate AI rules detection remediation by payload with retry until bad gateway (platform issue)")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  public void
      getDetectionRemediationRuleByPayloadWithRetryDetectionRemediationAIResponseBadGateway()
          throws Exception {
    // -- PREPARE -
    Command payload =
        (Command) payloadComposer.forPayload(PayloadFixture.createDefaultCommand()).get();
    PayloadInput input = payloadComposer.forPayloadInput(payload, List.of(), List.of());

    // -- MOCKING EXTERNAL WEBSERVICE CALL --
    String detectionRemediationAIBadResponse = getBadDetectionRemediationAIResponse();
    when(enterpriseEdition.getEncodedCertificate()).thenReturn("certificate");
    doReturn(httpClient).when(httpClientFactory).httpClientCustom();
    when(httpClient.execute(
            Mockito.any(ClassicHttpRequest.class), Mockito.any(HttpClientResponseHandler.class)))
        .thenAnswer(
            inv -> {
              Object[] args = inv.getArguments();
              Field f = args[1].getClass().getDeclaredField("arg$3");
              f.setAccessible(true);
              Integer retry = (Integer) f.get(args[1]);
              return switch (retry) {
                case 1, 2 -> null;
                case 3 -> detectionRemediationAIBadResponse;
                case null, default -> throw new IllegalStateException("Not expected retry");
              };
            });

    // -- EXECUTE --
    mockMvc
        .perform(
            post(DetectionRemediationApi.DETECTION_REMEDIATION_URI
                    + "/rules/"
                    + crowdstrikePlatform.getId())
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(input))
                .with(csrf()))
        .andExpect(status().isBadGateway());
  }

  @Test
  @DisplayName(
      "Generate AI rules detection remediation by payload with retry until service available")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  public void getDetectionRemediationRuleByPayloadWithRetryDetectionRemediationAIResponse()
      throws Exception {
    // -- PREPARE -
    Command payload =
        (Command) payloadComposer.forPayload(PayloadFixture.createDefaultCommand()).get();

    PayloadInput input = payloadComposer.forPayloadInput(payload, List.of(), List.of());

    // -- MOCKING EXTERNAL WEBSERVICE CALL --
    String detectionRemediationAIGoodResponse =
        getDetectionRemediationAIResponseByCollector(CollectorsUtils.CROWDSTRIKE);
    when(enterpriseEdition.getEncodedCertificate()).thenReturn("certificate");
    doReturn(httpClient).when(httpClientFactory).httpClientCustom();
    when(httpClient.execute(
            Mockito.any(ClassicHttpRequest.class), Mockito.any(HttpClientResponseHandler.class)))
        .thenAnswer(
            inv -> {
              Object[] args = inv.getArguments();
              Field f = args[1].getClass().getDeclaredField("arg$3");
              f.setAccessible(true);
              Integer retry = (Integer) f.get(args[1]);
              return switch (retry) {
                case 1, 2 -> null;
                case 3 -> detectionRemediationAIGoodResponse;
                case null, default -> throw new IllegalStateException("Not expected retry");
              };
            });

    // -- EXECUTE --
    mockMvc
        .perform(
            post(DetectionRemediationApi.DETECTION_REMEDIATION_URI
                    + "/rules/"
                    + crowdstrikePlatform.getId())
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(input))
                .with(csrf()))
        .andExpect(status().isOk());
  }

  @Test
  @DisplayName(
      "Generate AI rules detection remediation for CrowdStrike using a payload of type command with rules")
  public void getDetectionRemediationRuleBasedPayloadCommandCrowdStrikeWithRules() {
    // -- PREPARE -
    Command payload =
        (Command) payloadComposer.forPayload(PayloadFixture.createDefaultCommand()).get();

    PayloadInput input = payloadComposer.forPayloadInput(payload, List.of(), List.of());

    DetectionRemediationInput detectionRemediationInput = new DetectionRemediationInput();
    detectionRemediationInput.setValues("I have a rule");
    detectionRemediationInput.setAuthorRule(DetectionRemediation.AUTHOR_RULE.HUMAN);
    detectionRemediationInput.setSecurityPlatformId(crowdstrikePlatform.getId());
    input.setDetectionRemediations(List.of(detectionRemediationInput));

    when(enterpriseEdition.getEncodedCertificate()).thenReturn("certificate");

    // -- EXECUTE --
    assertThatThrownBy(
            () ->
                mockMvc.perform(
                    post(DetectionRemediationApi.DETECTION_REMEDIATION_URI
                            + "/rules/"
                            + crowdstrikePlatform.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(input))
                        .with(csrf())))
        .hasCauseInstanceOf(IllegalStateException.class)
        .hasMessage(
            "Request processing failed: java.lang.IllegalStateException: AI Webservice available only for empty content");
  }

  @Test
  @DisplayName(
      "Generate AI rules detection remediation  for CrowdStrike using a non‑persistent payload of type command without attack patterns and arguments")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  public void
      getDetectionRemediationRuleBasedOnPayloadCommandCrowdStrikeWithoutAttackPatternAndArguments()
          throws Exception {
    // -- PREPARE -
    Command payload =
        (Command) payloadComposer.forPayload(PayloadFixture.createDefaultCommand()).get();

    PayloadInput input = payloadComposer.forPayloadInput(payload, List.of(), List.of());
    when(enterpriseEdition.getEncodedCertificate()).thenReturn("certificate");

    // -- MOCKING EXTERNAL WEBSERVICE CALL --
    String detectionRemediationAIResponse =
        getDetectionRemediationAIResponseByCollector(CollectorsUtils.CROWDSTRIKE);
    doReturn(httpClient).when(httpClientFactory).httpClientCustom();
    when(httpClient.execute(
            Mockito.any(ClassicHttpRequest.class), Mockito.any(HttpClientResponseHandler.class)))
        .thenAnswer(inv -> detectionRemediationAIResponse);

    // -- EXECUTE --
    String output =
        mockMvc
            .perform(
                post(DetectionRemediationApi.DETECTION_REMEDIATION_URI
                        + "/rules/"
                        + crowdstrikePlatform.getId())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(input))
                    .with(csrf()))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // -- ASSERT --
    String rules = JsonPath.read(output, "$.rules");
    assertThat(rules).isNotBlank();
    assertThat(rules)
        .isEqualTo(
            """
                        <p>================================</p>
                        <p>Rule 1</p>
                        <p>Rule Type: Process Creation</p>
                        <p>Action to take: Monitor</p>
                        <p>Severity: Low</p>
                        <p>Rule name: PowerShell Directory Traversal Command Execution</p>
                        <p>Rule description: Monitors for the execution of the 'cd ..' directory traversal command via PowerShell, which may indicate reconnaissance or lateral movement activity.</p>
                        <p>Tactic & Technique: Custom Intelligence via Indicator of Attack</p>
                        <p>Detection Strategy: This rule detects the use of the 'cd ..' command executed by PowerShell, which is a common method for directory traversal and may be part of enumeration or lateral movement. By focusing on the process name and a simple command pattern, the rule is resilient to minor variations and easy to maintain, while minimizing false positives.</p>
                        <p>Field Configuration: </p>
                        <ul><li>Grandparent Image Filename: .*</li>
                        <li>Grandparent Command Line: .*</li>
                        <li>Parent Image Filename: .*</li>
                        <li>Parent Command Line: .*</li>
                        <li>Image Filename: .*powershell\\.exe</li>
                        <li>Command Line: .*cd\\s+\\.\\..*</li>
                        </ul>""");
  }

  @Test
  @DisplayName(
      "Generate AI rules detection remediation  for CrowdStrike using a non‑persistent payload of type command")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  public void getDetectionRemediationRuleBasedOnPayloadCommandCrowdStrike() throws Exception {
    // -- PREPARE -
    List<AttackPattern> attackPatterns = saveAndGetAttackPatterns();

    List<String> attackPatternsIds = attackPatterns.stream().map(AttackPattern::getId).toList();

    List<PayloadArgument> payloadArguments = getPayloadArguments();

    Set<Domain> domains =
        domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().getSet();

    Command payload =
        (Command)
            payloadComposer
                .forPayload(PayloadFixture.createDefaultCommandWithArguments(payloadArguments))
                .get();

    PayloadInput input =
        payloadComposer.forPayloadInput(
            payload, attackPatternsIds, domains.stream().map(Domain::getId).toList());
    when(enterpriseEdition.getEncodedCertificate()).thenReturn("certificate");

    // -- MOCKING EXTERNAL WEBSERVICE CALL --
    String detectionRemediationAIResponse =
        getDetectionRemediationAIResponseByCollector(CollectorsUtils.CROWDSTRIKE);
    doReturn(httpClient).when(httpClientFactory).httpClientCustom();
    when(httpClient.execute(
            Mockito.any(ClassicHttpRequest.class), Mockito.any(HttpClientResponseHandler.class)))
        .thenAnswer(inv -> detectionRemediationAIResponse);

    // -- EXECUTE --
    String output =
        mockMvc
            .perform(
                post(DetectionRemediationApi.DETECTION_REMEDIATION_URI
                        + "/rules/"
                        + crowdstrikePlatform.getId())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(input))
                    .with(csrf()))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // -- ASSERT --
    String rules = JsonPath.read(output, "$.rules");
    assertThat(rules).isNotBlank();
    assertThat(rules)
        .isEqualTo(
            """
                        <p>================================</p>
                        <p>Rule 1</p>
                        <p>Rule Type: Process Creation</p>
                        <p>Action to take: Monitor</p>
                        <p>Severity: Low</p>
                        <p>Rule name: PowerShell Directory Traversal Command Execution</p>
                        <p>Rule description: Monitors for the execution of the 'cd ..' directory traversal command via PowerShell, which may indicate reconnaissance or lateral movement activity.</p>
                        <p>Tactic & Technique: Custom Intelligence via Indicator of Attack</p>
                        <p>Detection Strategy: This rule detects the use of the 'cd ..' command executed by PowerShell, which is a common method for directory traversal and may be part of enumeration or lateral movement. By focusing on the process name and a simple command pattern, the rule is resilient to minor variations and easy to maintain, while minimizing false positives.</p>
                        <p>Field Configuration: </p>
                        <ul><li>Grandparent Image Filename: .*</li>
                        <li>Grandparent Command Line: .*</li>
                        <li>Parent Image Filename: .*</li>
                        <li>Parent Command Line: .*</li>
                        <li>Image Filename: .*powershell\\.exe</li>
                        <li>Command Line: .*cd\\s+\\.\\..*</li>
                        </ul>""");
  }

  @Test
  @DisplayName(
      "Generate AI rules detection remediation  for Splunk using a non‑persistent payload of type command")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  public void getDetectionRemediationRuleBasedOnPayloadCommandSplunk() throws Exception {
    // -- PREPARE -
    List<AttackPattern> attackPatterns = saveAndGetAttackPatterns();
    List<String> attackPatternsIds = attackPatterns.stream().map(AttackPattern::getId).toList();
    List<PayloadArgument> payloadArguments = getPayloadArguments();

    Set<Domain> domains =
        domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().getSet();
    List<String> domainIds = domains.stream().map(Domain::getId).toList();

    Command payload =
        (Command)
            payloadComposer
                .forPayload(PayloadFixture.createDefaultCommandWithArguments(payloadArguments))
                .get();

    PayloadInput input = payloadComposer.forPayloadInput(payload, attackPatternsIds, domainIds);
    when(enterpriseEdition.getEncodedCertificate()).thenReturn("certificate");

    // -- MOCKING EXTERNAL WEBSERVICE CALL --
    String detectionRemediationAIResponse =
        getDetectionRemediationAIResponseByCollector(CollectorsUtils.SPLUNK);
    doReturn(httpClient).when(httpClientFactory).httpClientCustom();
    when(httpClient.execute(
            Mockito.any(ClassicHttpRequest.class), Mockito.any(HttpClientResponseHandler.class)))
        .thenAnswer(inv -> detectionRemediationAIResponse);

    // -- EXECUTE --
    String output =
        mockMvc
            .perform(
                post(DetectionRemediationApi.DETECTION_REMEDIATION_URI
                        + "/rules/"
                        + splunkPlatform.getId())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(input))
                    .with(csrf()))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // -- ASSERT --
    String rules = JsonPath.read(output, "$.rules");
    assertThat(rules).isNotBlank();
    assertThat(rules)
        .isEqualTo(
            "index=windows EventCode=4688 CommandLine=\"*Invoke-WebRequest*\" CommandLine=\"*AnyDesk*\" | stats count by Computer, User, CommandLine | sort -count");
  }

  @Test
  @DisplayName(
      "Generate AI rules detection remediation  for CrowdStrike using a non‑persistent payload of type DnsResolution")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  public void getDetectionRemediationRuleBasedOnPayloadDnsResolutionCrowdStrike() throws Exception {
    // -- PREPARE -
    List<AttackPattern> attackPatterns = saveAndGetAttackPatterns();
    List<String> attackPatternsIds = attackPatterns.stream().map(AttackPattern::getId).toList();
    List<PayloadArgument> payloadArguments = getPayloadArguments();

    DnsResolution payload =
        (DnsResolution)
            payloadComposer
                .forPayload(
                    PayloadFixture.createDefaultDnsResolutionWithArguments(payloadArguments))
                .get();

    PayloadInput input = payloadComposer.forPayloadInput(payload, attackPatternsIds, List.of());
    when(enterpriseEdition.getEncodedCertificate()).thenReturn("certificate");

    // -- MOCKING EXTERNAL WEBSERVICE CALL --
    String detectionRemediationAIResponse =
        getDetectionRemediationAIResponseByCollector(CollectorsUtils.CROWDSTRIKE);
    doReturn(httpClient).when(httpClientFactory).httpClientCustom();
    when(httpClient.execute(
            Mockito.any(ClassicHttpRequest.class), Mockito.any(HttpClientResponseHandler.class)))
        .thenAnswer(inv -> detectionRemediationAIResponse);

    // -- EXECUTE --
    String output =
        mockMvc
            .perform(
                post(DetectionRemediationApi.DETECTION_REMEDIATION_URI
                        + "/rules/"
                        + crowdstrikePlatform.getId())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(input))
                    .with(csrf()))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // -- ASSERT --
    String rules = JsonPath.read(output, "$.rules");
    assertThat(rules).isNotBlank();
    assertThat(rules)
        .isEqualTo(
            """
                        <p>================================</p>
                        <p>Rule 1</p>
                        <p>Rule Type: Process Creation</p>
                        <p>Action to take: Monitor</p>
                        <p>Severity: Low</p>
                        <p>Rule name: PowerShell Directory Traversal Command Execution</p>
                        <p>Rule description: Monitors for the execution of the 'cd ..' directory traversal command via PowerShell, which may indicate reconnaissance or lateral movement activity.</p>
                        <p>Tactic & Technique: Custom Intelligence via Indicator of Attack</p>
                        <p>Detection Strategy: This rule detects the use of the 'cd ..' command executed by PowerShell, which is a common method for directory traversal and may be part of enumeration or lateral movement. By focusing on the process name and a simple command pattern, the rule is resilient to minor variations and easy to maintain, while minimizing false positives.</p>
                        <p>Field Configuration: </p>
                        <ul><li>Grandparent Image Filename: .*</li>
                        <li>Grandparent Command Line: .*</li>
                        <li>Parent Image Filename: .*</li>
                        <li>Parent Command Line: .*</li>
                        <li>Image Filename: .*powershell\\.exe</li>
                        <li>Command Line: .*cd\\s+\\.\\..*</li>
                        </ul>""");
  }

  @Test
  @DisplayName(
      "Generate AI rules detection remediation  for Splunk using a non‑persistent payload of type DnsResolution")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  public void getDetectionRemediationRuleBasedOnPayloadDnsResolutionSplunk() throws Exception {
    // -- PREPARE -
    List<AttackPattern> attackPatterns = saveAndGetAttackPatterns();

    List<String> attackPatternsIds = attackPatterns.stream().map(AttackPattern::getId).toList();

    List<PayloadArgument> payloadArguments = getPayloadArguments();

    Set<Domain> domains =
        domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().getSet();
    DnsResolution payload =
        (DnsResolution)
            payloadComposer
                .forPayload(
                    PayloadFixture.createDefaultDnsResolutionWithArguments(payloadArguments))
                .get();

    PayloadInput input =
        payloadComposer.forPayloadInput(
            payload, attackPatternsIds, domains.stream().map(Domain::getId).toList());
    when(enterpriseEdition.getEncodedCertificate()).thenReturn("certificate");

    // -- MOCKING EXTERNAL WEBSERVICE CALL --
    String detectionRemediationAIResponse =
        getDetectionRemediationAIResponseByCollector(CollectorsUtils.SPLUNK);
    doReturn(httpClient).when(httpClientFactory).httpClientCustom();
    when(httpClient.execute(
            Mockito.any(ClassicHttpRequest.class), Mockito.any(HttpClientResponseHandler.class)))
        .thenAnswer(inv -> detectionRemediationAIResponse);

    // -- EXECUTE --
    String output =
        mockMvc
            .perform(
                post(DetectionRemediationApi.DETECTION_REMEDIATION_URI
                        + "/rules/"
                        + splunkPlatform.getId())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(input))
                    .with(csrf()))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    // -- ASSERT --
    String rules = JsonPath.read(output, "$.rules");
    assertThat(rules).isNotBlank();
    assertThat(rules)
        .isEqualTo(
            "index=windows EventCode=4688 CommandLine=\"*Invoke-WebRequest*\" CommandLine=\"*AnyDesk*\" | stats count by Computer, User, CommandLine | sort -count");
  }

  @Test
  @DisplayName(
      "Generate AI rules detection remediation  for CrowdStrike using a non‑persistent payload of type FileDrop")
  public void getDetectionRemediationRuleBasedOnPayloadFileDropCrowdStrike() throws Exception {
    // -- PREPARE -
    List<AttackPattern> attackPatterns = saveAndGetAttackPatterns();
    List<String> attackPatternsIds = attackPatterns.stream().map(AttackPattern::getId).toList();
    List<PayloadArgument> payloadArguments = getPayloadArguments();

    FileDrop payload =
        (FileDrop)
            payloadComposer
                .forPayload(PayloadFixture.createDefaultFileDropWithArguments(payloadArguments))
                .withFileDrop(
                    documentComposer.forDocument(
                        DocumentFixture.getDocument(FileFixture.getPlainTextFileContent())))
                .get();

    PayloadInput input = payloadComposer.forPayloadInput(payload, attackPatternsIds, List.of());

    // -- EXECUTE --
    ResultActions output =
        mockMvc.perform(
            post(DetectionRemediationApi.DETECTION_REMEDIATION_URI
                    + "/rules/"
                    + crowdstrikePlatform.getId())
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(input))
                .with(csrf()));

    // -- ASSERT --
    output.andExpect(status().isNotImplemented());
  }

  @Test
  @DisplayName(
      "Generate AI rules detection remediation  for Splunk using a non‑persistent payload of type FileDrop")
  public void getDetectionRemediationRuleBasedOnPayloadFileDropSplunk() throws Exception {
    // -- PREPARE -
    List<AttackPattern> attackPatterns = saveAndGetAttackPatterns();
    List<String> attackPatternsIds = attackPatterns.stream().map(AttackPattern::getId).toList();
    List<PayloadArgument> payloadArguments = getPayloadArguments();

    FileDrop payload =
        (FileDrop)
            payloadComposer
                .forPayload(PayloadFixture.createDefaultFileDropWithArguments(payloadArguments))
                .withFileDrop(
                    documentComposer.forDocument(
                        DocumentFixture.getDocument(FileFixture.getPlainTextFileContent())))
                .get();

    PayloadInput input = payloadComposer.forPayloadInput(payload, attackPatternsIds, List.of());

    // -- EXECUTE --
    ResultActions output =
        mockMvc.perform(
            post(DetectionRemediationApi.DETECTION_REMEDIATION_URI
                    + "/rules/"
                    + splunkPlatform.getId())
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(input))
                .with(csrf()));

    // -- ASSERT --
    output.andExpect(status().isNotImplemented());
  }

  @Test
  @DisplayName(
      "Generate AI rules detection remediation  for CrowdStrike using a non‑persistent payload of type Executable")
  public void getDetectionRemediationRuleBasedOnPayloadExecutableCrowdStrike() throws Exception {
    // -- PREPARE -
    List<AttackPattern> attackPatterns = saveAndGetAttackPatterns();
    List<String> attackPatternsIds = attackPatterns.stream().map(AttackPattern::getId).toList();
    List<PayloadArgument> payloadArguments = getPayloadArguments();

    Executable payload =
        (Executable)
            payloadComposer
                .forPayload(PayloadFixture.createDefaultExecutableWithArguments(payloadArguments))
                .withExecutable(
                    documentComposer.forDocument(
                        DocumentFixture.getDocument(FileFixture.getPngGridFileContent())))
                .get();

    PayloadInput input = payloadComposer.forPayloadInput(payload, attackPatternsIds, List.of());

    // -- EXECUTE --
    ResultActions output =
        mockMvc.perform(
            post(DetectionRemediationApi.DETECTION_REMEDIATION_URI
                    + "/rules/"
                    + crowdstrikePlatform.getId())
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(input))
                .with(csrf()));

    // -- ASSERT --
    output.andExpect(status().isNotImplemented());
  }

  @Test
  @DisplayName(
      "Generate AI rules detection remediation  for Splunk using a non‑persistent payload of type Executable")
  public void getDetectionRemediationRuleBasedOnPayloadExecutableSplunk() throws Exception {
    // -- PREPARE -
    List<AttackPattern> attackPatterns = saveAndGetAttackPatterns();
    List<String> attackPatternsIds = attackPatterns.stream().map(AttackPattern::getId).toList();
    List<PayloadArgument> payloadArguments = getPayloadArguments();

    Executable payload =
        (Executable)
            payloadComposer
                .forPayload(PayloadFixture.createDefaultExecutableWithArguments(payloadArguments))
                .withExecutable(
                    documentComposer.forDocument(
                        DocumentFixture.getDocument(FileFixture.getPngGridFileContent())))
                .get();

    PayloadInput input = payloadComposer.forPayloadInput(payload, attackPatternsIds, List.of());

    // -- EXECUTE --
    ResultActions output =
        mockMvc.perform(
            post(DetectionRemediationApi.DETECTION_REMEDIATION_URI
                    + "/rules/"
                    + splunkPlatform.getId())
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(input))
                .with(csrf()));

    // -- ASSERT --
    output.andExpect(status().isNotImplemented());
  }

  // -- TEST API : POST
  // api/detection-remediations/ai/rules/inject/{injectId}/security-platform/{securityPlatformId}
  // --

  @Test
  @DisplayName("Generate AI rules detection remediation by inject id , EE not available")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  public void getDetectionRemediationRuleByInjectWithoutLicenceEE() throws JsonProcessingException {
    // -- PREPARE -
    Inject inject = getInjectCommandWithPlatformsAndArchitectureAndAttackPatternAndArguments();

    doReturn(httpClient).when(httpClientFactory).httpClientCustom();
    when(enterpriseEdition.getEncodedCertificate()).thenCallRealMethod();

    // -- EXECUTE ASSERT --
    assertThatThrownBy(
            () ->
                mockMvc.perform(
                    post(DetectionRemediationApi.DETECTION_REMEDIATION_URI
                            + "/rules/inject/"
                            + inject.getId()
                            + "/security-platform/"
                            + crowdstrikePlatform.getId())
                        .with(csrf())))
        .hasCauseInstanceOf(IllegalStateException.class)
        .hasMessage(
            "Request processing failed: java.lang.IllegalStateException: Enterprise Edition is not available");
  }

  @Test
  @DisplayName(
      "Generate AI rules detection remediation  by inject id for unknown security platform")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  public void getDetectionRemediationRuleByInjectUnknownSecurityPlatform() throws Exception {
    // -- PREPARE -
    Inject inject = getInjectCommandWithPlatformsAndArchitectureAndAttackPatternAndArguments();

    // -- EXECUTE --
    MockHttpServletResponse output =
        mockMvc
            .perform(
                post(DetectionRemediationApi.DETECTION_REMEDIATION_URI
                        + "/rules/inject/"
                        + inject.getId()
                        + "/security-platform/security_platform_unknown")
                    .with(csrf()))
            .andReturn()
            .getResponse();

    // -- ASSERT --
    assertThat(output.getStatus()).isEqualTo(404);
    String response = JsonPath.read(output.getContentAsString(), "$.message");
    assertThat(response)
        .isEqualTo("Element not found: Security platform not found: security_platform_unknown");
  }

  @Test
  @DisplayName(
      "Generate AI rules detection remediation for CrowdStrike using an inject of type command with detection remediation with content")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  public void
      getDetectionRemediationRuleBasedInjectCommandCrowdStrikeWithDetectionRemediationWithContent() {
    // -- PREPARE -
    clearEntityManager();
    Inject inject =
        getInjectCommandWithPlatformsAndArchitectureAndAttackPatternAndArgumentsAndDetectionRemediationWithContent(
            crowdstrikePlatform);

    when(enterpriseEdition.getEncodedCertificate()).thenReturn("certificate");

    // -- EXECUTE --
    assertThatThrownBy(
            () ->
                mockMvc.perform(
                    post(DetectionRemediationApi.DETECTION_REMEDIATION_URI
                            + "/rules/inject/"
                            + inject.getId()
                            + "/security-platform/"
                            + crowdstrikePlatform.getId())
                        .with(csrf())))
        .hasCauseInstanceOf(IllegalStateException.class)
        .hasMessage(
            "Request processing failed: java.lang.IllegalStateException: AI Webservice available only for empty content");
  }

  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  @DisplayName(
      "Generate AI rules detection remediation for CrowdStrike using an inject of type command with detection remediation without content")
  public void
      getDetectionRemediationRuleBasedInjectCommandCrowdStrikeWithDetectionRemediationWithoutContent()
          throws Exception {
    // -- PREPARE -
    clearEntityManager();
    Inject inject =
        getInjectCommandWithPlatformsAndArchitectureAndAttackPatternAndArgumentsAndDetectionRemediationWithoutContent(
            crowdstrikePlatform);

    when(enterpriseEdition.getEncodedCertificate()).thenReturn("certificate");

    // -- MOCKING EXTERNAL WEBSERVICE CALL --
    String detectionRemediationAIResponse =
        getDetectionRemediationAIResponseByCollector(CollectorsUtils.CROWDSTRIKE);
    doReturn(httpClient).when(httpClientFactory).httpClientCustom();
    when(httpClient.execute(
            Mockito.any(ClassicHttpRequest.class), Mockito.any(HttpClientResponseHandler.class)))
        .thenAnswer(inv -> detectionRemediationAIResponse);

    // -- EXECUTE --
    mockMvc
        .perform(
            post(DetectionRemediationApi.DETECTION_REMEDIATION_URI
                    + "/rules/inject/"
                    + inject.getId()
                    + "/security-platform/"
                    + crowdstrikePlatform.getId())
                .with(csrf()))
        .andExpect(status().isOk());
  }

  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  @DisplayName(
      "Generate AI rules detection remediation  for CrowdStrike using an inject id of type command")
  public void
      getDetectionRemediationRuleBasedOnInjectCommandCrowdStrikeWithoutDetectionRemediation()
          throws Exception {
    // -- PREPARE -
    Inject inject = getInjectCommandWithPlatformsAndArchitectureAndAttackPatternAndArguments();

    when(enterpriseEdition.getEncodedCertificate()).thenReturn("certificate");

    // -- MOCKING EXTERNAL WEBSERVICE CALL --
    String detectionRemediationAIResponse =
        getDetectionRemediationAIResponseByCollector(CollectorsUtils.CROWDSTRIKE);
    doReturn(httpClient).when(httpClientFactory).httpClientCustom();
    when(httpClient.execute(
            Mockito.any(ClassicHttpRequest.class), Mockito.any(HttpClientResponseHandler.class)))
        .thenAnswer(inv -> detectionRemediationAIResponse);

    // -- EXECUTE --
    String output =
        mockMvc
            .perform(
                post(DetectionRemediationApi.DETECTION_REMEDIATION_URI
                        + "/rules/inject/"
                        + inject.getId()
                        + "/security-platform/"
                        + crowdstrikePlatform.getId())
                    .with(csrf()))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // -- ASSERT --
    String securityPlatformId = JsonPath.read(output, "$.detection_remediation_security_platform");
    assertThat(securityPlatformId).isEqualTo(crowdstrikePlatform.getId());

    String idDetection = JsonPath.read(output, "$.detection_remediation_id");
    assertThat(idDetection).isNotBlank();

    String rules = JsonPath.read(output, "$.detection_remediation_values");
    assertThat(rules).isNotBlank();
    assertThat(rules)
        .isEqualTo(
            """
                        <p>================================</p>
                        <p>Rule 1</p>
                        <p>Rule Type: Process Creation</p>
                        <p>Action to take: Monitor</p>
                        <p>Severity: Low</p>
                        <p>Rule name: PowerShell Directory Traversal Command Execution</p>
                        <p>Rule description: Monitors for the execution of the 'cd ..' directory traversal command via PowerShell, which may indicate reconnaissance or lateral movement activity.</p>
                        <p>Tactic & Technique: Custom Intelligence via Indicator of Attack</p>
                        <p>Detection Strategy: This rule detects the use of the 'cd ..' command executed by PowerShell, which is a common method for directory traversal and may be part of enumeration or lateral movement. By focusing on the process name and a simple command pattern, the rule is resilient to minor variations and easy to maintain, while minimizing false positives.</p>
                        <p>Field Configuration: </p>
                        <ul><li>Grandparent Image Filename: .*</li>
                        <li>Grandparent Command Line: .*</li>
                        <li>Parent Image Filename: .*</li>
                        <li>Parent Command Line: .*</li>
                        <li>Image Filename: .*powershell\\.exe</li>
                        <li>Command Line: .*cd\\s+\\.\\..*</li>
                        </ul>""");
  }

  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  @DisplayName(
      "Generate AI rules detection remediation  for Splunk using an inject id of type command")
  public void getDetectionRemediationRuleBasedOnInjectCommandSplunkWithoutDetectionRemediation()
      throws Exception {
    // -- PREPARE -
    Inject inject = getInjectCommandWithPlatformsAndArchitectureAndAttackPatternAndArguments();

    when(enterpriseEdition.getEncodedCertificate()).thenReturn("certificate");

    // -- MOCKING EXTERNAL WEBSERVICE CALL --
    String detectionRemediationAIResponse =
        getDetectionRemediationAIResponseByCollector(CollectorsUtils.SPLUNK);
    doReturn(httpClient).when(httpClientFactory).httpClientCustom();
    when(httpClient.execute(
            Mockito.any(ClassicHttpRequest.class), Mockito.any(HttpClientResponseHandler.class)))
        .thenAnswer(inv -> detectionRemediationAIResponse);

    // -- EXECUTE --
    String output =
        mockMvc
            .perform(
                post(DetectionRemediationApi.DETECTION_REMEDIATION_URI
                        + "/rules/inject/"
                        + inject.getId()
                        + "/security-platform/"
                        + splunkPlatform.getId())
                    .with(csrf()))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // -- ASSERT --
    String securityPlatformId = JsonPath.read(output, "$.detection_remediation_security_platform");
    assertThat(securityPlatformId).isEqualTo(splunkPlatform.getId());

    String idDetection = JsonPath.read(output, "$.detection_remediation_id");
    assertThat(idDetection).isNotBlank();

    String rules = JsonPath.read(output, "$.detection_remediation_values");
    assertThat(rules).isNotBlank();
    assertThat(rules)
        .isEqualTo(
            "index=windows EventCode=4688 CommandLine=\"*Invoke-WebRequest*\" CommandLine=\"*AnyDesk*\" | stats count by Computer, User, CommandLine | sort -count");
  }

  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  @DisplayName(
      "Generate AI rules detection remediation  for CrowdStrike using an inject id of type DnsResolution")
  public void
      getDetectionRemediationRuleBasedOnInjectDnsResolutionCrowdStrikeWithoutDetectionRemediation()
          throws Exception {
    // -- PREPARE -
    Inject inject =
        getInjectDnsResolutionWithPlatformsAndArchitectureAndAttackPatternAndArguments();

    when(enterpriseEdition.getEncodedCertificate()).thenReturn("certificate");

    // -- MOCKING EXTERNAL WEBSERVICE CALL --
    String detectionRemediationAIResponse =
        getDetectionRemediationAIResponseByCollector(CollectorsUtils.CROWDSTRIKE);
    doReturn(httpClient).when(httpClientFactory).httpClientCustom();
    when(httpClient.execute(
            Mockito.any(ClassicHttpRequest.class), Mockito.any(HttpClientResponseHandler.class)))
        .thenAnswer(inv -> detectionRemediationAIResponse);

    // -- EXECUTE --
    String output =
        mockMvc
            .perform(
                post(DetectionRemediationApi.DETECTION_REMEDIATION_URI
                        + "/rules/inject/"
                        + inject.getId()
                        + "/security-platform/"
                        + crowdstrikePlatform.getId())
                    .with(csrf()))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // -- ASSERT --
    String securityPlatformId = JsonPath.read(output, "$.detection_remediation_security_platform");
    assertThat(securityPlatformId).isEqualTo(crowdstrikePlatform.getId());

    String idDetection = JsonPath.read(output, "$.detection_remediation_id");
    assertThat(idDetection).isNotBlank();

    String rules = JsonPath.read(output, "$.detection_remediation_values");
    assertThat(rules).isNotBlank();
    assertThat(rules)
        .isEqualTo(
            """
                        <p>================================</p>
                        <p>Rule 1</p>
                        <p>Rule Type: Process Creation</p>
                        <p>Action to take: Monitor</p>
                        <p>Severity: Low</p>
                        <p>Rule name: PowerShell Directory Traversal Command Execution</p>
                        <p>Rule description: Monitors for the execution of the 'cd ..' directory traversal command via PowerShell, which may indicate reconnaissance or lateral movement activity.</p>
                        <p>Tactic & Technique: Custom Intelligence via Indicator of Attack</p>
                        <p>Detection Strategy: This rule detects the use of the 'cd ..' command executed by PowerShell, which is a common method for directory traversal and may be part of enumeration or lateral movement. By focusing on the process name and a simple command pattern, the rule is resilient to minor variations and easy to maintain, while minimizing false positives.</p>
                        <p>Field Configuration: </p>
                        <ul><li>Grandparent Image Filename: .*</li>
                        <li>Grandparent Command Line: .*</li>
                        <li>Parent Image Filename: .*</li>
                        <li>Parent Command Line: .*</li>
                        <li>Image Filename: .*powershell\\.exe</li>
                        <li>Command Line: .*cd\\s+\\.\\..*</li>
                        </ul>""");
  }

  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  @DisplayName(
      "Generate AI rules detection remediation  for Splunk using an inject id of type DnsResolution")
  public void
      getDetectionRemediationRuleBasedOnInjectDnsResolutionSplunkWithoutDetectionRemediation()
          throws Exception {
    // -- PREPARE -
    Inject inject =
        getInjectDnsResolutionWithPlatformsAndArchitectureAndAttackPatternAndArguments();

    when(enterpriseEdition.getEncodedCertificate()).thenReturn("certificate");

    // -- MOCKING EXTERNAL WEBSERVICE CALL --
    String detectionRemediationAIResponse =
        getDetectionRemediationAIResponseByCollector(CollectorsUtils.SPLUNK);
    doReturn(httpClient).when(httpClientFactory).httpClientCustom();
    when(httpClient.execute(
            Mockito.any(ClassicHttpRequest.class), Mockito.any(HttpClientResponseHandler.class)))
        .thenAnswer(inv -> detectionRemediationAIResponse);

    // -- EXECUTE --
    String output =
        mockMvc
            .perform(
                post(DetectionRemediationApi.DETECTION_REMEDIATION_URI
                        + "/rules/inject/"
                        + inject.getId()
                        + "/security-platform/"
                        + splunkPlatform.getId())
                    .with(csrf()))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // -- ASSERT --
    String securityPlatformId = JsonPath.read(output, "$.detection_remediation_security_platform");
    assertThat(securityPlatformId).isEqualTo(splunkPlatform.getId());

    String idDetection = JsonPath.read(output, "$.detection_remediation_id");
    assertThat(idDetection).isNotBlank();

    String rules = JsonPath.read(output, "$.detection_remediation_values");
    assertThat(rules).isNotBlank();
    assertThat(rules)
        .isEqualTo(
            "index=windows EventCode=4688 CommandLine=\"*Invoke-WebRequest*\" CommandLine=\"*AnyDesk*\" | stats count by Computer, User, CommandLine | sort -count");
  }

  @Test
  @DisplayName(
      "Generate AI rules detection remediation  for CrowdStrike using an inject id of type FileDrop")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  public void
      getDetectionRemediationRuleBasedOnInjectFileDropCrowdStrikeWithoutDetectionRemediation()
          throws Exception {
    // -- PREPARE -
    Inject inject = getInjectFileDropWithPlatformsAndArchitectureAndAttackPatternAndArguments();

    when(enterpriseEdition.getEncodedCertificate()).thenReturn("certificate");

    // -- MOCKING EXTERNAL WEBSERVICE CALL --
    String detectionRemediationAIResponse =
        getDetectionRemediationAIResponseByCollector(CollectorsUtils.CROWDSTRIKE);
    doReturn(httpClient).when(httpClientFactory).httpClientCustom();
    when(httpClient.execute(
            Mockito.any(ClassicHttpRequest.class), Mockito.any(HttpClientResponseHandler.class)))
        .thenAnswer(inv -> detectionRemediationAIResponse);

    // -- EXECUTE --
    ResultActions output =
        mockMvc.perform(
            post(DetectionRemediationApi.DETECTION_REMEDIATION_URI
                    + "/rules/inject/"
                    + inject.getId()
                    + "/security-platform/"
                    + crowdstrikePlatform.getId())
                .with(csrf()));

    // -- ASSERT --
    output.andExpect(status().isNotImplemented());
  }

  @Test
  @DisplayName(
      "Generate AI rules detection remediation  for Splunk using an inject id of type FileDrop")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  public void getDetectionRemediationRuleBasedOnInjectFileDropSplunkWithoutDetectionRemediation()
      throws Exception {
    // -- PREPARE -
    Inject inject = getInjectFileDropWithPlatformsAndArchitectureAndAttackPatternAndArguments();

    when(enterpriseEdition.getEncodedCertificate()).thenReturn("certificate");

    // -- MOCKING EXTERNAL WEBSERVICE CALL --
    String detectionRemediationAIResponse =
        getDetectionRemediationAIResponseByCollector(CollectorsUtils.SPLUNK);
    doReturn(httpClient).when(httpClientFactory).httpClientCustom();
    when(httpClient.execute(
            Mockito.any(ClassicHttpRequest.class), Mockito.any(HttpClientResponseHandler.class)))
        .thenAnswer(inv -> detectionRemediationAIResponse);

    // -- EXECUTE --
    ResultActions output =
        mockMvc.perform(
            post(DetectionRemediationApi.DETECTION_REMEDIATION_URI
                    + "/rules/inject/"
                    + inject.getId()
                    + "/security-platform/"
                    + splunkPlatform.getId())
                .with(csrf()));

    // -- ASSERT --
    output.andExpect(status().isNotImplemented());
  }

  @Test
  @DisplayName(
      "Generate AI rules detection remediation  for CrowdStrike using an inject id of type Executable")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  public void
      getDetectionRemediationRuleBasedOnInjectExecutableCrowdStrikeWithoutDetectionRemediation()
          throws Exception {
    // -- PREPARE -
    Inject inject = getInjectExecutableWithPlatformsAndArchitectureAndAttackPatternAndArguments();

    when(enterpriseEdition.getEncodedCertificate()).thenReturn("certificate");

    // -- MOCKING EXTERNAL WEBSERVICE CALL --
    String detectionRemediationAIResponse =
        getDetectionRemediationAIResponseByCollector(CollectorsUtils.CROWDSTRIKE);
    doReturn(httpClient).when(httpClientFactory).httpClientCustom();
    when(httpClient.execute(
            Mockito.any(ClassicHttpRequest.class), Mockito.any(HttpClientResponseHandler.class)))
        .thenAnswer(inv -> detectionRemediationAIResponse);

    // -- EXECUTE --
    ResultActions output =
        mockMvc.perform(
            post(DetectionRemediationApi.DETECTION_REMEDIATION_URI
                    + "/rules/inject/"
                    + inject.getId()
                    + "/security-platform/"
                    + crowdstrikePlatform.getId())
                .with(csrf()));

    // -- ASSERT --
    output.andExpect(status().isNotImplemented());
  }

  @Test
  @DisplayName(
      "Generate AI rules detection remediation  for Splunk using an inject id of type Executable")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  public void getDetectionRemediationRuleBasedOnInjectExecutableSplunkWithoutDetectionRemediation()
      throws Exception {
    // -- PREPARE -
    Inject inject = getInjectExecutableWithPlatformsAndArchitectureAndAttackPatternAndArguments();

    when(enterpriseEdition.getEncodedCertificate()).thenReturn("certificate");

    // -- MOCKING EXTERNAL WEBSERVICE CALL --
    String detectionRemediationAIResponse =
        getDetectionRemediationAIResponseByCollector(CollectorsUtils.SPLUNK);
    doReturn(httpClient).when(httpClientFactory).httpClientCustom();
    when(httpClient.execute(
            Mockito.any(ClassicHttpRequest.class), Mockito.any(HttpClientResponseHandler.class)))
        .thenAnswer(inv -> detectionRemediationAIResponse);

    // -- EXECUTE --
    ResultActions output =
        mockMvc.perform(
            post(DetectionRemediationApi.DETECTION_REMEDIATION_URI
                    + "/rules/inject/"
                    + inject.getId()
                    + "/security-platform/"
                    + splunkPlatform.getId())
                .with(csrf()));

    // -- ASSERT --
    output.andExpect(status().isNotImplemented());
  }

  // -- HELPER --
  private Inject getInjectCommandWithPlatformsAndArchitectureAndAttackPatternAndArguments()
      throws JsonProcessingException {
    List<AttackPattern> attackPatterns = saveAndGetAttackPatterns();

    List<PayloadArgument> payloadArguments = getPayloadArguments();

    Command payloadCommand =
        (Command)
            payloadComposer
                .forPayload(PayloadFixture.createDefaultCommandWithArguments(payloadArguments))
                .persist()
                .get();

    InjectorContractComposer.Composer contractComposer =
        injectorContractComposer
            .forInjectorContract(
                InjectorContractFixture.createPayloadInjectorContract(
                    injectorFixture.getWellKnownOaevImplantInjector(),
                    payloadCommand,
                    new HashSet<>()))
            .withDomain(domainComposer.forDomain(DomainFixture.getRandomDomain()).persist());

    for (AttackPattern attackPattern : attackPatterns) {
      contractComposer.withAttackPattern(attackPatternComposer.forAttackPattern(attackPattern));
    }

    Map<String, Object> payloadArgumentMap =
        payloadArguments.stream()
            .collect(Collectors.toMap(PayloadArgument::getKey, PayloadArgument::getDefaultValue));

    return injectComposer
        .forInject(
            InjectFixture.createInjectWithPayloadArg(
                contractComposer.persist().get(), payloadArgumentMap))
        .persist()
        .get();
  }

  private Inject
      getInjectCommandWithPlatformsAndArchitectureAndAttackPatternAndArgumentsAndDetectionRemediationWithContent(
          SecurityPlatform securityPlatform) {
    List<AttackPattern> attackPatterns = saveAndGetAttackPatterns();

    List<PayloadArgument> payloadArguments = getPayloadArguments();

    DetectionRemediation detectionRemediation = new DetectionRemediation();
    detectionRemediation.setValues("I have a rule");
    detectionRemediation.setAuthorRule(DetectionRemediation.AUTHOR_RULE.HUMAN);
    detectionRemediation.setSecurityPlatform(securityPlatform);

    Command payload = (Command) PayloadFixture.createDefaultCommandWithArguments(payloadArguments);

    InjectorContractComposer.Composer contractComposer =
        injectorContractComposer
            .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
            .withDomain(domainComposer.forDomain(DomainFixture.getRandomDomain()).persist())
            .withPayload(
                payloadComposer
                    .forPayload(payload)
                    .withDetectionRemediation(
                        detectionRemediationComposer.forDetectionRemediation(
                            detectionRemediation)));

    for (AttackPattern attackPattern : attackPatterns) {
      contractComposer.withAttackPattern(attackPatternComposer.forAttackPattern(attackPattern));
    }

    return injectComposer
        .forInject(InjectFixture.getDefaultInject())
        .withInjectorContract(contractComposer)
        .persist()
        .get();
  }

  private Inject
      getInjectCommandWithPlatformsAndArchitectureAndAttackPatternAndArgumentsAndDetectionRemediationWithoutContent(
          SecurityPlatform securityPlatform) {
    List<AttackPattern> attackPatterns = saveAndGetAttackPatterns();

    List<PayloadArgument> payloadArguments = getPayloadArguments();

    DetectionRemediation detectionRemediation = new DetectionRemediation();
    detectionRemediation.setValues("");
    detectionRemediation.setAuthorRule(DetectionRemediation.AUTHOR_RULE.HUMAN);
    detectionRemediation.setSecurityPlatform(securityPlatform);

    Command payload = (Command) PayloadFixture.createDefaultCommandWithArguments(payloadArguments);

    InjectorContractComposer.Composer contractComposer =
        injectorContractComposer
            .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
            .withDomain(domainComposer.forDomain(DomainFixture.getRandomDomain()).persist())
            .withPayload(
                payloadComposer
                    .forPayload(payload)
                    .withDetectionRemediation(
                        detectionRemediationComposer.forDetectionRemediation(
                            detectionRemediation)));

    for (AttackPattern attackPattern : attackPatterns) {
      contractComposer.withAttackPattern(attackPatternComposer.forAttackPattern(attackPattern));
    }

    return injectComposer
        .forInject(InjectFixture.getDefaultInject())
        .withInjectorContract(contractComposer)
        .persist()
        .get();
  }

  private Inject getInjectDnsResolutionWithPlatformsAndArchitectureAndAttackPatternAndArguments()
      throws JsonProcessingException {
    List<AttackPattern> attackPatterns = saveAndGetAttackPatterns();

    List<PayloadArgument> payloadArguments = getPayloadArguments();

    DnsResolution payload =
        (DnsResolution)
            payloadComposer
                .forPayload(
                    PayloadFixture.createDefaultDnsResolutionWithArguments(payloadArguments))
                .persist()
                .get();

    InjectorContract injectorContract =
        injectorContractComposer
            .forInjectorContract(
                InjectorContractFixture.createPayloadInjectorContract(
                    injectorFixture.getWellKnownOaevImplantInjector(), payload, new HashSet<>()))
            .withAttackPattern(attackPatternComposer.forAttackPattern(attackPatterns.get(0)))
            .withDomain(domainComposer.forDomain(DomainFixture.getRandomDomain()).persist())
            .persist()
            .get();

    Map<String, Object> payloadArgumentMap =
        payloadArguments.stream()
            .collect(Collectors.toMap(PayloadArgument::getKey, PayloadArgument::getDefaultValue));

    return injectComposer
        .forInject(InjectFixture.createInjectWithPayloadArg(injectorContract, payloadArgumentMap))
        .persist()
        .get();
  }

  private Inject getInjectFileDropWithPlatformsAndArchitectureAndAttackPatternAndArguments()
      throws JsonProcessingException {
    List<PayloadArgument> payloadArguments = getPayloadArguments();

    FileDrop payload =
        (FileDrop)
            payloadComposer
                .forPayload(PayloadFixture.createDefaultFileDropWithArguments(payloadArguments))
                .withFileDrop(
                    documentComposer.forDocument(
                        DocumentFixture.getDocument(FileFixture.getPlainTextFileContent())))
                .persist()
                .get();

    InjectorContract injectorContract =
        injectorContractComposer
            .forInjectorContract(
                InjectorContractFixture.createPayloadInjectorContract(
                    injectorFixture.getWellKnownOaevImplantInjector(), payload, new HashSet<>()))
            .withDomain(domainComposer.forDomain(DomainFixture.getRandomDomain()).persist())
            .persist()
            .get();

    Map<String, Object> payloadArgumentMap =
        payloadArguments.stream()
            .collect(Collectors.toMap(PayloadArgument::getKey, PayloadArgument::getDefaultValue));

    return injectComposer
        .forInject(InjectFixture.createInjectWithPayloadArg(injectorContract, payloadArgumentMap))
        .persist()
        .get();
  }

  private Inject getInjectExecutableWithPlatformsAndArchitectureAndAttackPatternAndArguments()
      throws JsonProcessingException {
    List<PayloadArgument> payloadArguments = getPayloadArguments();
    Executable payload =
        (Executable)
            payloadComposer
                .forPayload(PayloadFixture.createDefaultExecutableWithArguments(payloadArguments))
                .withExecutable(
                    documentComposer.forDocument(
                        DocumentFixture.getDocument(FileFixture.getPngGridFileContent())))
                .persist()
                .get();

    InjectorContract injectorContract =
        injectorContractComposer
            .forInjectorContract(
                InjectorContractFixture.createPayloadInjectorContract(
                    injectorFixture.getWellKnownOaevImplantInjector(), payload, new HashSet<>()))
            .withDomain(domainComposer.forDomain(DomainFixture.getRandomDomain()).persist())
            .persist()
            .get();

    Map<String, Object> payloadArgumentMap =
        payloadArguments.stream()
            .collect(Collectors.toMap(PayloadArgument::getKey, PayloadArgument::getDefaultValue));
    return injectComposer
        .forInject(InjectFixture.createInjectWithPayloadArg(injectorContract, payloadArgumentMap))
        .persist()
        .get();
  }

  private List<PayloadArgument> getPayloadArguments() {
    PayloadArgument payloadArgumentText =
        PayloadFixture.createPayloadArgument("guest_user", PrimitiveType.Text, "guest", null);
    return new ArrayList<>(List.of(payloadArgumentText));
  }

  // Has to be Saved
  private List<AttackPattern> saveAndGetAttackPatterns() {
    AttackPattern attackPattern1 =
        attackPatternComposer
            .forAttackPattern(AttackPatternFixture.createDefaultAttackPattern())
            .persist()
            .get();
    AttackPattern attackPattern2 =
        attackPatternComposer
            .forAttackPattern(AttackPatternFixture.createDefaultAttackPattern())
            .persist()
            .get();
    AttackPattern attackPattern3 =
        attackPatternComposer
            .forAttackPattern(AttackPatternFixture.createDefaultAttackPattern())
            .persist()
            .get();
    return new ArrayList<>(Arrays.asList(attackPattern1, attackPattern2, attackPattern3));
  }

  private String getBadDetectionRemediationAIResponse() {
    return """
              <html>
              <head><title>Service Temporarily Unavailable</title></head>
              <body style="background-color: #070d19; font-family: 'IBM Plex Sans', Arial, Helvetica, sans-serif; font-size: 16px;">
              <div style="margin: 0 auto; width: 30%; margin-top: 300px; font-size: huge; color: #FFFFFF"><img
                      style="margin-bottom: 10px; width: 150px;" src="https://filigran.io/app/themes/filigran/src/images/logo.svg"/>
                  <p style="line-height: 32px;">The server encountered a temporary error and could not complete your request.<br/>Please
                      try again in a few minutes.</p>
                  <p style="margin-top: 10px; font-size: 14px;"><a href="https://status.filigran.io" style="color: #0fbcff">Infrastructure
                      Status</a> - <a href="https://support.filigran.io" style="color: #0fbcff">Technical Support</a></div>
              <span style="position: absolute; right: 20px; bottom: 20px; font-size: 12px; color: #616161">HTTP 503 Service Unavailable</span></p>
              </body>
              </html>
              """;
  }

  private String getDetectionRemediationAIResponseByCollector(String collectorType) {
    switch (collectorType) {
      case CollectorsUtils.CROWDSTRIKE -> {
        return """
                                               {
                                                 "success": true,
                                                 "rules": [
                                                   {
                                                     "rule_type": "Process Creation",
                                                     "action_to_take": "Monitor",
                                                     "severity": "Low",
                                                     "rule_name": "PowerShell Directory Traversal Command Execution",
                                                     "rule_description": "Monitors for the execution of the 'cd ..' directory traversal command via PowerShell, which may indicate reconnaissance or lateral movement activity.",
                                                     "tactic_technique": "Custom Intelligence via Indicator of Attack",
                                                     "field_configuration": {
                                                       "grandparent_image_filename": ".*",
                                                       "grandparent_command_line": ".*",
                                                       "parent_image_filename": ".*",
                                                       "parent_command_line": ".*",
                                                       "image_filename": ".*powershell\\\\.exe",
                                                       "command_line": ".*cd\\\\s+\\\\.\\\\..*",
                                                       "file_path": null,
                                                       "remote_ip_address": null,
                                                       "remote_port": null,
                                                       "connection_type": null,
                                                       "domain_name": null
                                                     },
                                                     "detection_strategy": "This rule detects the use of the 'cd ..' command executed by PowerShell, which is a common method for directory traversal and may be part of enumeration or lateral movement. By focusing on the process name and a simple command pattern, the rule is resilient to minor variations and easy to maintain, while minimizing false positives."
                                                   }
                                                 ],
                                                 "total_rules": 1,
                                                 "message": "Rules generated successfully"
                                               }
                        """;
      }
      case CollectorsUtils.SPLUNK -> {
        return """
                        {
                          "success": true,
                          "spl_query": "index=windows EventCode=4688 CommandLine=\\"*Invoke-WebRequest*\\" CommandLine=\\"*AnyDesk*\\" | stats count by Computer, User, CommandLine | sort -count",
                          "message": "SPL query generated successfully"
                        }
                        """;
      }
      default ->
          throw new IllegalStateException("Collector :\"" + collectorType + "\" unsupported");
    }
  }

  private void clearEntityManager() {
    entityManager.flush();
    entityManager.clear();
  }
}
