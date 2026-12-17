package io.openaev.api.mitigation;

import static io.openaev.api.mitigation.ActionMitigationApi.ACTION_MITIGATIONS_URL;
import static io.openaev.api.mitigation.InjectMitigationApi.INJECT_MITIGATIONS_URL;
import static io.openaev.api.mitigation.MitigationApi.TENANT_MITIGATION_URI;
import static io.openaev.database.model.MitigationControlType.DETECTION;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static io.openaev.utils.fixtures.MarkingDefinitionFixture.createMarkingDefinition;
import static io.openaev.utils.fixtures.MitigationInputFixture.createMitigationWriteInput;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.api.mitigation.dto.MitigationInput;
import io.openaev.config.OpenAEVConfig;
import io.openaev.database.model.ActionMitigation;
import io.openaev.database.model.AttackPattern;
import io.openaev.database.model.Capability;
import io.openaev.database.model.CollectorMitigation;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectMitigation;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.MarkingDefinition;
import io.openaev.database.model.Mitigation;
import io.openaev.database.model.MitigationControlType;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.guidance.GuidanceAuthor;
import io.openaev.database.repository.CollectorMitigationRepository;
import io.openaev.database.repository.MitigationRepository;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.utils.fixtures.DomainFixture;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.composers.AttackPatternComposer;
import io.openaev.utils.fixtures.composers.DomainComposer;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.InjectorContractComposer;
import io.openaev.utils.fixtures.composers.MarkingDefinitionComposer;
import io.openaev.utils.fixtures.files.AttackPatternFixture;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.RowTenantScope;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.StringJoiner;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/**
 * The mitigations a person writes on an action (a Threat Arsenal template) or on an inject, and the
 * list a user reads for each.
 *
 * <p>Every test starts with an action that uses one attack pattern, a collector mitigation on that
 * attack pattern, an inject of the action, and an endpoint. Rows written by a test are read back
 * through the repository after a flush and a clear, so the assertion sees the database, not the
 * session.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@DisplayName("Action and inject mitigations")
class ActionAndInjectMitigationApiTest extends IntegrationTest {

  private static final String TENANT = Tenant.DEFAULT_TENANT_UUID;

  @Autowired private MockMvc mvc;
  @Autowired private MitigationRepository mitigationRepository;
  @Autowired private CollectorMitigationRepository collectorMitigationRepository;
  @Autowired private RowTenantScope rowTenantScope;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private AttackPatternComposer attackPatternComposer;
  @Autowired private DomainComposer domainComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private MarkingDefinitionComposer markingDefinitionComposer;
  @Autowired private DataSource dataSource;
  @Autowired private OpenAEVConfig openAEVConfig;
  @Autowired private CacheManager cacheManager;
  @MockitoBean private EnterpriseEditionService enterpriseEditionService;

  private String originalDevFeatures;
  private InjectorContract action;
  private Inject inject;
  private Endpoint endpoint;
  private CollectorMitigation collectorMitigation;

  @BeforeEach
  void setUp() {
    injectorContractComposer.reset();
    attackPatternComposer.reset();
    domainComposer.reset();
    injectComposer.reset();
    endpointComposer.reset();
    markingDefinitionComposer.reset();

    originalDevFeatures = openAEVConfig.getEnabledDevFeatures();
    enableDevFeatures(PreviewFeature.MITIGATION_REMEDIATION);

    AttackPattern attackPattern =
        attackPatternComposer
            .forAttackPattern(AttackPatternFixture.createDefaultAttackPattern())
            .persist()
            .get();
    InjectorContractComposer.Composer actionComposer =
        injectorContractComposer
            .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
            .withDomain(domainComposer.forDomain(DomainFixture.getRandomDomain()).persist())
            .withAttackPattern(attackPatternComposer.forAttackPattern(attackPattern));
    inject =
        injectComposer
            .forInject(InjectFixture.getDefaultInject())
            .withInjectorContract(actionComposer)
            .persist()
            .get();
    action = actionComposer.get();
    endpoint = endpointComposer.forEndpoint(EndpointFixture.createEndpoint()).persist().get();

    collectorMitigation = new CollectorMitigation();
    collectorMitigation.setName("collector-mitigation-" + UUID.randomUUID());
    collectorMitigation.setExternalId("M-" + UUID.randomUUID().toString().substring(0, 8));
    collectorMitigation.setAttackPatterns(new ArrayList<>(List.of(attackPattern)));
    collectorMitigation.setTenant(new Tenant(TENANT));
    rowTenantScope.write(TENANT, () -> collectorMitigationRepository.save(collectorMitigation));
  }

  @AfterEach
  void restoreDevFeatures() {
    setDevFeatures(originalDevFeatures);
  }

  @Nested
  @WithMockUser(isAdmin = true)
  @DisplayName("On an action")
  class OnAction {

    @Test
    @DisplayName("given a new mitigation, should store it as written by a person")
    void given_newMitigation_should_storeItAsHuman() throws Exception {
      // Arrange
      MitigationInput input = createMitigationWriteInput("Watch process creation", null);

      // Act
      String response =
          write(post(actionMitigationsUri()), input)
              .andExpect(status().isCreated())
              .andExpect(jsonPath("$.mitigation_type").value(ActionMitigation.TYPE))
              .andExpect(jsonPath("$.mitigation_author").value(GuidanceAuthor.HUMAN.name()))
              .andExpect(jsonPath("$.mitigation_outdated").value(false))
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      ActionMitigation stored =
          (ActionMitigation) readBack(JsonPath.read(response, "$.mitigation_id"));
      assertThat(stored.getInjectorContract().getId()).isEqualTo(action.getId());
      assertThat(stored.getControlType()).isEqualTo(MitigationControlType.DETECTION);
      assertThat(stored.getContent().steps()).hasSize(1);
      assertThat(stored.getContent().references()).hasSize(1);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"asset", "external id", "attack patterns", "no control type"})
    @DisplayName("given a field an action template does not take, should refuse it")
    void given_fieldOfAnotherKind_should_refuse(String field) throws Exception {
      // Arrange
      MitigationInput valid = createMitigationWriteInput("Refused", null);
      MitigationInput input =
          switch (field) {
            case "asset" -> variant(valid, endpoint.getId(), null, List.of(), DETECTION);
            case "external id" -> variant(valid, null, "M1036", List.of(), DETECTION);
            case "attack patterns" -> variant(valid, null, null, List.of("any-id"), DETECTION);
            default -> variant(valid, null, null, List.of(), null);
          };

      // Act & Assert
      write(post(actionMitigationsUri()), input).andExpect(status().isBadRequest());
      assertThat(mitigationRepository.findActionMitigations(TENANT, action.getId())).isEmpty();
    }

    @Test
    @DisplayName("given an existing mitigation, should list it before the collector ones")
    void given_existingMitigation_should_listItFirst() throws Exception {
      // Arrange
      ActionMitigation written = createActionMitigation("Template");
      String attackPatternId = collectorMitigation.getAttackPatterns().getFirst().getId();

      // Act & Assert
      mvc.perform(get(actionMitigationsUri()))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$[0].mitigation_id").value(written.getId()))
          .andExpect(jsonPath("$[1].mitigation_id").value(collectorMitigation.getId()))
          .andExpect(jsonPath("$[1].mitigation_type").value(CollectorMitigation.TYPE))
          .andExpect(jsonPath("$[1].mitigation_author").value(GuidanceAuthor.COLLECTOR.name()))
          .andExpect(jsonPath("$[1].mitigation_attack_patterns[0]").value(attackPatternId));
    }

    @Test
    @DisplayName("given an update, should change the text and keep the parent")
    void given_update_should_changeTheText() throws Exception {
      // Arrange
      ActionMitigation written = createActionMitigation("Before");
      MitigationInput input = createMitigationWriteInput("After", null);

      // Act
      write(put(actionMitigationsUri() + "/" + written.getId()), input).andExpect(status().isOk());

      // Assert
      ActionMitigation stored = (ActionMitigation) readBack(written.getId());
      assertThat(stored.getName()).isEqualTo("After");
      assertThat(stored.getInjectorContract().getId()).isEqualTo(action.getId());
    }

    @Test
    @DisplayName("given a delete, should remove the mitigation")
    void given_delete_should_removeIt() throws Exception {
      // Arrange
      ActionMitigation written = createActionMitigation("To delete");

      // Act
      mvc.perform(delete(actionMitigationsUri() + "/" + written.getId()).with(csrf()))
          .andExpect(status().isNoContent());

      // Assert
      entityManager.flush();
      entityManager.clear();
      assertThat(mitigationRepository.findById(written.getId())).isEmpty();
    }

    @Test
    @DisplayName("given the id of a collector mitigation, should not find it on the action")
    void given_collectorMitigationId_should_notFound() throws Exception {
      // Act & Assert
      mvc.perform(delete(actionMitigationsUri() + "/" + collectorMitigation.getId()).with(csrf()))
          .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("given the preview feature off, should answer not found")
    void given_previewFeatureOff_should_notFound() throws Exception {
      // Arrange
      setDevFeatures(originalDevFeatures);

      // Act & Assert
      mvc.perform(get(actionMitigationsUri())).andExpect(status().isNotFound());
      write(post(actionMitigationsUri()), createMitigationWriteInput("Off", null))
          .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("given no Enterprise Edition license, should refuse the write")
    void given_noEnterpriseLicense_should_refuse() throws Exception {
      // Arrange
      when(enterpriseEditionService.isEnterpriseLicenseInactive(any())).thenReturn(true);

      // Act & Assert
      write(post(actionMitigationsUri()), createMitigationWriteInput("No license", null))
          .andExpect(status().isForbidden());
    }
  }

  @Nested
  @WithMockUser(isAdmin = true)
  @DisplayName("On an inject")
  class OnInject {

    @Test
    @DisplayName("given a mitigation about an asset, should store it with the asset")
    void given_asset_should_storeIt() throws Exception {
      // Arrange
      MitigationInput input = createMitigationWriteInput("On the host", endpoint.getId());

      // Act
      String response =
          write(post(injectMitigationsUri()), input)
              .andExpect(status().isCreated())
              .andExpect(jsonPath("$.mitigation_type").value(InjectMitigation.TYPE))
              .andExpect(jsonPath("$.mitigation_asset_id").value(endpoint.getId()))
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      InjectMitigation stored =
          (InjectMitigation) readBack(JsonPath.read(response, "$.mitigation_id"));
      assertThat(stored.getInject().getId()).isEqualTo(inject.getId());
      assertThat(stored.getAsset().getId()).isEqualTo(endpoint.getId());
      assertThat(stored.getAuthor()).isEqualTo(GuidanceAuthor.HUMAN);
    }

    @Test
    @DisplayName("given an unknown asset, should answer not found and store nothing")
    void given_unknownAsset_should_notFound() throws Exception {
      // Arrange
      MitigationInput input =
          createMitigationWriteInput("Unknown host", UUID.randomUUID().toString());

      // Act & Assert
      write(post(injectMitigationsUri()), input).andExpect(status().isNotFound());
      assertThat(mitigationRepository.findInjectMitigations(TENANT, inject.getId())).isEmpty();
    }

    @Test
    @DisplayName(
        "given every kind, should list the inject's, then the action's, then the collector's")
    void given_everyKind_should_listInOrder() throws Exception {
      // Arrange
      ActionMitigation template = createActionMitigation("Template");
      InjectMitigation own = createInjectMitigation("Own", null);

      // Act & Assert
      mvc.perform(get(injectMitigationsUri()))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$[0].mitigation_id").value(own.getId()))
          .andExpect(jsonPath("$[1].mitigation_id").value(template.getId()))
          .andExpect(jsonPath("$[2].mitigation_id").value(collectorMitigation.getId()));
    }

    @Test
    @DisplayName("given the id of an action mitigation, should not update it through the inject")
    void given_actionMitigationId_should_notFound() throws Exception {
      // Arrange
      ActionMitigation template = createActionMitigation("Template");

      // Act & Assert
      write(
              put(injectMitigationsUri() + "/" + template.getId()),
              createMitigationWriteInput("Hijack", null))
          .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("given a delete, should remove the mitigation")
    void given_delete_should_removeIt() throws Exception {
      // Arrange
      InjectMitigation own = createInjectMitigation("To delete", null);

      // Act
      mvc.perform(delete(injectMitigationsUri() + "/" + own.getId()).with(csrf()))
          .andExpect(status().isNoContent());

      // Assert
      entityManager.flush();
      entityManager.clear();
      assertThat(mitigationRepository.findById(own.getId())).isEmpty();
    }

    @Test
    @DisplayName("given the preview feature off, should answer not found")
    void given_previewFeatureOff_should_notFound() throws Exception {
      // Arrange
      setDevFeatures(originalDevFeatures);

      // Act & Assert
      mvc.perform(get(injectMitigationsUri())).andExpect(status().isNotFound());
    }
  }

  @Nested
  @WithMockUser(withCapabilities = {Capability.ACCESS_ASSESSMENT})
  @DisplayName("Marking")
  class Marking {

    @Test
    @DisplayName(
        "given a mitigation about an asset the reader is not cleared for, should hide only it")
    void given_markedAsset_should_hideItsMitigation() throws Exception {
      // Arrange
      InjectMitigation onMarkedHost = createInjectMitigation("On a marked host", endpoint);
      InjectMitigation withoutHost = createInjectMitigation("No host", null);
      MarkingDefinition red =
          markingDefinitionComposer
              .forMarkingDefinition(
                  createMarkingDefinition(
                      MarkingDefinition.TYPE_TLP, "mitigation-" + UUID.randomUUID(), 70, "#c62828"))
              .withTenantId(TENANT)
              .persist()
              .get();
      entityManager.flush();
      new JdbcTemplate(dataSource)
          .update(
              "UPDATE assets SET marking_ids = ? WHERE asset_id = ?",
              (Object) new String[] {red.getId()},
              endpoint.getId());
      entityManager.clear();

      // Act
      String response =
          mvc.perform(get(injectMitigationsUri()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      List<String> ids = JsonPath.read(response, "$[*].mitigation_id");
      assertThat(ids)
          .contains(withoutHost.getId(), collectorMitigation.getId())
          .doesNotContain(onMarkedHost.getId());
    }
  }

  @Nested
  @WithMockUser(isAdmin = true)
  @DisplayName("The legacy mitigation API")
  class LegacyApi {

    @Test
    @DisplayName("given the id of an action mitigation, should not delete it")
    void given_actionMitigationId_should_notDelete() throws Exception {
      // Arrange
      ActionMitigation template = createActionMitigation("Template");

      // Act
      mvc.perform(delete(tenantUri(TENANT_MITIGATION_URI) + "/" + template.getId()).with(csrf()))
          .andExpect(status().isNotFound());

      // Assert
      assertThat(readBack(template.getId())).isInstanceOf(ActionMitigation.class);
    }
  }

  private String actionMitigationsUri() {
    return tenantUri(ACTION_MITIGATIONS_URL).replace("{actionId}", action.getId());
  }

  private String injectMitigationsUri() {
    return tenantUri(INJECT_MITIGATIONS_URL).replace("{injectId}", inject.getId());
  }

  // The same input with the fields that tell one kind of mitigation from another replaced.
  private static MitigationInput variant(
      MitigationInput input,
      String assetId,
      String externalId,
      List<String> attackPatternIds,
      MitigationControlType controlType) {
    return new MitigationInput(
        input.name(),
        input.description(),
        controlType,
        input.securityPlatformId(),
        input.platform(),
        input.architecture(),
        input.privilege(),
        input.osVersion(),
        input.content(),
        input.details(),
        assetId,
        externalId,
        input.source(),
        attackPatternIds);
  }

  private ResultActions write(MockHttpServletRequestBuilder request, MitigationInput input)
      throws Exception {
    return mvc.perform(
        request.with(csrf()).contentType(MediaType.APPLICATION_JSON).content(asJsonString(input)));
  }

  private ActionMitigation createActionMitigation(String name) {
    ActionMitigation mitigation = new ActionMitigation();
    fill(mitigation, name);
    mitigation.setInjectorContract(action);
    rowTenantScope.write(TENANT, () -> mitigationRepository.save(mitigation));
    return mitigation;
  }

  private InjectMitigation createInjectMitigation(String name, Endpoint asset) {
    InjectMitigation mitigation = new InjectMitigation();
    fill(mitigation, name);
    mitigation.setInject(inject);
    mitigation.setAsset(asset);
    rowTenantScope.write(TENANT, () -> mitigationRepository.save(mitigation));
    return mitigation;
  }

  private void fill(Mitigation mitigation, String name) {
    mitigation.setName(name);
    mitigation.setControlType(MitigationControlType.DETECTION);
    mitigation.setAuthor(GuidanceAuthor.HUMAN);
    mitigation.setTenant(new Tenant(TENANT));
  }

  private Mitigation readBack(String mitigationId) {
    entityManager.flush();
    entityManager.clear();
    return mitigationRepository.findById(mitigationId).orElseThrow();
  }

  // Sets the preview features as the platform configuration would and clears the cache in front of
  // isFeatureEnabled, so the change is seen.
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
