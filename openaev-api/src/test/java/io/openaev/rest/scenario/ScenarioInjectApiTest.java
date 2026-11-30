package io.openaev.rest.scenario;

import static io.openaev.injectors.email.EmailContract.EMAIL_DEFAULT;
import static io.openaev.rest.scenario.ScenarioApi.SCENARIO_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.context.TenantContext;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.database.repository.AssetRepository;
import io.openaev.database.repository.AttackPatternRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.injectors.manual.ManualContract;
import io.openaev.integration.impl.injectors.email.EmailInjectorIntegrationFactory;
import io.openaev.integration.impl.injectors.manual.ManualInjectorIntegrationFactory;
import io.openaev.rest.inject.form.InjectAssistantInput;
import io.openaev.rest.inject.form.InjectInput;
import io.openaev.rest.inject.service.InjectAssistantService;
import io.openaev.service.AssetGroupService;
import io.openaev.service.EndpointService;
import io.openaev.service.scenario.ScenarioService;
import io.openaev.service.vulnerability.InstalledVersionCheckScripts;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.*;
import io.openaev.utils.fixtures.composers.*;
import io.openaev.utils.fixtures.composers.AttackPatternComposer;
import io.openaev.utils.fixtures.composers.InjectorContractComposer;
import io.openaev.utils.fixtures.composers.PayloadComposer;
import io.openaev.utils.fixtures.files.AttackPatternFixture;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.persistence.EntityManager;
import jakarta.servlet.ServletException;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;
import org.json.JSONArray;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@TestInstance(PER_CLASS)
class ScenarioInjectApiTest extends IntegrationTest {

  static String SCENARIO_INJECT_ID;
  static Scenario SCENARIO;
  static AttackPattern ATTACKPATTERN;
  static Endpoint LINUX_X86_64;
  static Endpoint WINDOWS_X86_64;
  static Endpoint WINDOWS_ARM64;
  static AssetGroup ALL_ASSETGROUP;
  static AssetGroup ALL_WINDOWS;

  @Autowired private BuiltinConnectorRegistration builtinConnectorRegistration;
  @Autowired private InjectorFixture injectorFixture;

  @Autowired private MockMvc mvc;
  @Autowired private AttackPatternComposer attackPatternComposer;
  @Autowired private VulnerabilityComposer vulnerabilityComposer;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private PayloadComposer payloadComposer;
  @Autowired private DomainComposer domainComposer;

  @Autowired private AttackPatternRepository attackPatternRepository;
  @Autowired private AssetRepository assetRepository;
  @Autowired private EntityManager entityManager;
  @Autowired private InjectRepository injectRepository;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private InjectAssistantService injectAssistantService;
  @Autowired private AssetGroupService assetGroupService;
  @Autowired private EndpointService endpointService;
  @Autowired private ScenarioService scenarioService;
  @Autowired private InjectComposer injectComposer;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private TeamComposer teamComposer;
  @Autowired private TagComposer tagComposer;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private AssetGroupComposer assetGroupComposer;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private EmailInjectorIntegrationFactory emailInjectorIntegrationFactory;
  @Autowired private ManualInjectorIntegrationFactory manualInjectorIntegrationFactory;

  List<InjectorContractComposer.Composer> injectorContractWrapperComposers = new ArrayList<>();

  @BeforeAll
  void beforeAll() throws Exception {
    builtinConnectorRegistration.register(
        emailInjectorIntegrationFactory, TenantContext.getCurrentTenant());
    builtinConnectorRegistration.register(
        manualInjectorIntegrationFactory, TenantContext.getCurrentTenant());
    Scenario scenario = new Scenario();
    scenario.setName("Scenario name");
    scenario.setReplyTos(List.of("test@test.com"));
    // @BeforeAll runs before the per-test mock-user listener sets an ambient tenant, so this
    // class-wide fixture names the default tenant explicitly rather than relying on it.
    scenario.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    SCENARIO = scenarioService.createScenario(scenario);

    AttackPattern attackPattern = AttackPatternFixture.createDefaultAttackPattern();
    attackPattern.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    ATTACKPATTERN = attackPatternRepository.save(attackPattern);
    LINUX_X86_64 =
        endpointService.createEndpoint(
            EndpointFixture.createDefaultLinuxEndpointWithArch(Endpoint.PLATFORM_ARCH.x86_64),
            Tenant.DEFAULT_TENANT_UUID);
    WINDOWS_X86_64 =
        endpointService.createEndpoint(
            EndpointFixture.createDefaultWindowsEndpointWithArch(Endpoint.PLATFORM_ARCH.x86_64),
            Tenant.DEFAULT_TENANT_UUID);
    WINDOWS_ARM64 =
        endpointService.createEndpoint(
            EndpointFixture.createDefaultWindowsEndpointWithArch(Endpoint.PLATFORM_ARCH.arm64),
            Tenant.DEFAULT_TENANT_UUID);
    ALL_ASSETGROUP =
        assetGroupService.createAssetGroup(
            AssetGroupFixture.createAssetGroupWithAssets(
                "all", List.of(LINUX_X86_64, WINDOWS_ARM64, WINDOWS_X86_64)),
            Tenant.DEFAULT_TENANT_UUID);
    ALL_WINDOWS =
        assetGroupService.createAssetGroup(
            AssetGroupFixture.createAssetGroupWithAssets(
                "all", List.of(WINDOWS_ARM64, WINDOWS_X86_64)),
            Tenant.DEFAULT_TENANT_UUID);
  }

  /** Reads in the default tenant, where this class's fixtures live: injects is an active table. */
  private <T> T inDefaultTenant(Supplier<T> read) {
    return tenantTx.execute(TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID), read);
  }

  @AfterAll
  void afterAll() {
    attackPatternRepository.delete(ATTACKPATTERN);
  }

  @DisplayName("Add an inject for scenario")
  @Test
  @Order(1)
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void addInjectForScenarioTest() throws Exception {
    // -- PREPARE --
    InjectInput input = new InjectInput();
    input.setTitle("Test inject");
    input.setInjectorContract(EMAIL_DEFAULT);
    input.setDependsDuration(0L);

    // -- EXECUTE --
    String response =
        mvc.perform(
                post(SCENARIO_URI + "/" + SCENARIO.getId() + "/injects")
                    .content(asJsonString(input))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // -- ASSERT --
    assertNotNull(response);
    SCENARIO_INJECT_ID = JsonPath.read(response, "$.inject_id");
    response =
        mvc.perform(
                get(SCENARIO_URI + "/" + SCENARIO.getId() + "/injects")
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertEquals(SCENARIO_INJECT_ID, JsonPath.read(response, "$[0].inject_id"));
  }

  @DisplayName("Retrieve injects for scenario")
  @Test
  @Order(2)
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void retrieveInjectsForScenarioTest() throws Exception {
    // -- EXECUTE --
    String response =
        mvc.perform(
                get(SCENARIO_URI + "/" + SCENARIO.getId() + "/injects")
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // -- ASSERT --
    assertNotNull(response);
    assertEquals(SCENARIO_INJECT_ID, JsonPath.read(response, "$[0].inject_id"));
  }

  @DisplayName("Retrieve inject for scenario")
  @Test
  @Order(3)
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void retrieveInjectForScenarioTest() throws Exception {
    // -- EXECUTE --
    String response =
        mvc.perform(
                get(SCENARIO_URI + "/" + SCENARIO.getId() + "/injects/" + SCENARIO_INJECT_ID)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // -- ASSERT --
    assertNotNull(response);
    assertEquals(SCENARIO_INJECT_ID, JsonPath.read(response, "$.inject_id"));
  }

  @DisplayName("Update inject for scenario")
  @Test
  @Order(4)
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void updateInjectForScenarioTest() throws Exception {
    // -- PREPARE --
    Inject inject =
        inDefaultTenant(() -> injectRepository.findById(SCENARIO_INJECT_ID).orElseThrow());
    InjectInput input = new InjectInput();
    String injectTitle = "A new title";
    input.setTitle(injectTitle);
    input.setInjectorContract(
        inject.getInjectorContract().map(InjectorContract::getId).orElse(null));
    input.setDependsDuration(inject.getDependsDuration());

    // -- EXECUTE --
    String response =
        mvc.perform(
                put(SCENARIO_URI + "/" + SCENARIO.getId() + "/injects/" + SCENARIO_INJECT_ID)
                    .content(asJsonString(input))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // -- ASSERT --
    assertNotNull(response);
    assertEquals(injectTitle, JsonPath.read(response, "$.inject_title"));
    assertTrue(
        Instant.parse(JsonPath.read(response, "$.inject_updated_at"))
            .isAfter(inject.getUpdatedAt()),
        "the page follows the inject changes by this date");
  }

  @DisplayName("Delete inject for scenario")
  @Test
  @Order(5)
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void deleteInjectForScenarioTest() throws Exception {
    // -- EXECUTE 1 ASSERT --
    mvc.perform(
            delete(SCENARIO_URI + "/" + SCENARIO.getId() + "/injects/" + SCENARIO_INJECT_ID)
                .with(csrf()))
        .andExpect(status().is2xxSuccessful());

    assertFalse(inDefaultTenant(() -> injectRepository.existsById(SCENARIO_INJECT_ID)));
  }

  @Nested
  @DisplayName("Update inject assets for scenario")
  @WithMockUser(isAdmin = true)
  class UpdateInjectAssetsForScenario {

    // A delete on injects_assets fires a trigger touching asset_updated_at: an asset whose
    // updated_at is unchanged proves its injects_assets row was not deleted and re-inserted.
    // The pending statements are flushed so the trigger runs, and the asset is refreshed to read
    // the database value rather than the one cached in the persistence context.
    private Instant assetUpdatedAt(Endpoint endpoint) {
      entityManager.flush();
      Asset asset = assetRepository.findById(endpoint.getId()).orElseThrow();
      entityManager.refresh(asset);
      return asset.getUpdatedAt();
    }

    private String updateInjectAssets(Scenario scenario, Inject inject, List<String> assetIds)
        throws Exception {
      InjectInput input = new InjectInput();
      input.setTitle(inject.getTitle());
      input.setDependsDuration(inject.getDependsDuration());
      input.setAssets(assetIds);
      return mvc.perform(
              put(SCENARIO_URI + "/" + scenario.getId() + "/injects/" + inject.getId())
                  .content(asJsonString(input))
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful())
          .andReturn()
          .getResponse()
          .getContentAsString();
    }

    @DisplayName("Given unchanged assets, should not rewrite the inject assets")
    @Test
    @Transactional
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    void given_unchangedAssets_should_notRewriteInjectAssets() throws Exception {
      // -- PREPARE --
      EndpointComposer.Composer endpointWrapper =
          endpointComposer.forEndpoint(EndpointFixture.createEndpoint());
      InjectComposer.Composer injectWrapper =
          injectComposer.forInject(InjectFixture.getDefaultInject()).withEndpoint(endpointWrapper);
      ScenarioComposer.Composer scenarioWrapper =
          scenarioComposer
              .forScenario(ScenarioFixture.createDefaultCrisisScenario())
              .withInject(injectWrapper)
              .persist();
      Instant updatedAtBefore = assetUpdatedAt(endpointWrapper.get());

      // -- EXECUTE --
      String response =
          updateInjectAssets(
              scenarioWrapper.get(), injectWrapper.get(), List.of(endpointWrapper.get().getId()));

      // -- ASSERT --
      assertEquals(
          List.of(endpointWrapper.get().getId()), JsonPath.read(response, "$.inject_assets"));
      assertEquals(updatedAtBefore, assetUpdatedAt(endpointWrapper.get()));

      // -- CLEAN --
      scenarioWrapper.delete();
    }

    @DisplayName("Given changed assets, should replace the inject assets")
    @Test
    @Transactional
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    void given_changedAssets_should_replaceInjectAssets() throws Exception {
      // -- PREPARE --
      EndpointComposer.Composer removedEndpointWrapper =
          endpointComposer.forEndpoint(EndpointFixture.createEndpoint());
      EndpointComposer.Composer addedEndpointWrapper =
          endpointComposer.forEndpoint(EndpointFixture.createEndpoint()).persist();
      InjectComposer.Composer injectWrapper =
          injectComposer
              .forInject(InjectFixture.getDefaultInject())
              .withEndpoint(removedEndpointWrapper);
      ScenarioComposer.Composer scenarioWrapper =
          scenarioComposer
              .forScenario(ScenarioFixture.createDefaultCrisisScenario())
              .withInject(injectWrapper)
              .persist();
      Instant removedUpdatedAtBefore = assetUpdatedAt(removedEndpointWrapper.get());

      // -- EXECUTE --
      String response =
          updateInjectAssets(
              scenarioWrapper.get(),
              injectWrapper.get(),
              List.of(addedEndpointWrapper.get().getId()));

      // -- ASSERT --
      assertEquals(
          List.of(addedEndpointWrapper.get().getId()), JsonPath.read(response, "$.inject_assets"));
      assertNotEquals(removedUpdatedAtBefore, assetUpdatedAt(removedEndpointWrapper.get()));

      // -- CLEAN --
      scenarioWrapper.delete();
      addedEndpointWrapper.delete();
    }
  }

  @Nested
  @DisplayName("Inject assistant for scenario")
  @WithMockUser(isAdmin = true)
  @Transactional
  class ScenarioInjectsAssistant {

    private InjectorContract buildInjectorContract(
        AttackPattern attackPattern,
        Endpoint.PLATFORM_TYPE[] platforms,
        Payload.PAYLOAD_EXECUTION_ARCH architecture) {
      InjectorContractComposer.Composer newInjectorContractComposer =
          injectorContractComposer
              .forInjectorContract(
                  InjectorContractFixture.createInjectorContractWithPlatforms(platforms))
              .withDomain(domainComposer.forDomain(DomainFixture.getRandomDomain()).persist())
              .withInjector(injectorFixture.getWellKnownOaevImplantInjector())
              .withAttackPattern(attackPatternComposer.forAttackPattern(attackPattern))
              .withPayload(
                  payloadComposer.forPayload(
                      PayloadFixture.createDefaultCommandWithPlatformsAndArchitecture(
                          platforms, architecture)))
              .persist();
      injectorContractWrapperComposers.add(newInjectorContractComposer);
      return newInjectorContractComposer.get();
    }

    @DisplayName(
        "Given a scenario in another tenant with no ambient tenant set, should create a technical"
            + " inject rather than a manual placeholder")
    @Test
    void
        given_noAmbientTenantAndScenarioInAnotherTenant_should_selectTechnicalContractInThatTenant()
            throws Exception {
      // Arrange: tenant B, with its own attack pattern, well-known injector and technical
      // contract - none of it reachable through the caller's ambient (default) tenant. Calls
      // InjectAssistantService directly rather than through the assistant HTTP endpoint: scenarios
      // is still on v1 isolation (@Filter + TenantBaseListener), so a scenario outside the ambient
      // tenant cannot be read back on the non-prefixed route at all yet (an unrelated, known gap,
      // closed only when scenarios activates on v2) - calling the service directly reproduces the
      // one thing this fix changes, the candidate-contract tenant, without that unrelated gap.
      Tenant tenantB = tenantHelper.createTenantWithCurrentUser("inject-assistant-header-b");
      builtinConnectorRegistration.register(manualInjectorIntegrationFactory, tenantB.getId());

      AttackPattern attackPatternB = AttackPatternFixture.createDefaultAttackPattern();
      attackPatternB.setTenant(new Tenant(tenantB.getId()));
      attackPatternB = attackPatternRepository.save(attackPatternB);

      Scenario scenarioB = new Scenario();
      scenarioB.setName("Header route scenario B");
      scenarioB.setTenant(new Tenant(tenantB.getId()));
      scenarioB = scenarioService.createScenario(scenarioB);

      // The "all platform/arch combinations" search (buildInjectsForAllPlatformAndArchCombinations)
      // requires every PLATFORM_TYPE, not just the three common ones: it is reached unconditionally
      // first, even for an attack pattern with no assets or asset groups (both empty below).
      Endpoint.PLATFORM_TYPE[] allPlatforms = Endpoint.PLATFORM_TYPE.values();

      Payload payloadB =
          PayloadFixture.createDefaultCommandWithPlatformsAndArchitecture(
              allPlatforms, Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES);
      payloadB.setTenant(new Tenant(tenantB.getId()));

      InjectorContract technicalContract =
          InjectorContractFixture.createInjectorContractWithPlatforms(allPlatforms);
      technicalContract.setTenant(new Tenant(tenantB.getId()));

      String previousTenant = TenantContext.getCurrentTenant();
      TenantContext.setCurrentTenant(tenantB.getId());
      Injector injectorB;
      try {
        injectorB = injectorFixture.getWellKnownOaevImplantInjector();
      } finally {
        TenantContext.setCurrentTenant(previousTenant);
      }

      InjectorContractComposer.Composer contractComposer =
          injectorContractComposer
              .forInjectorContract(technicalContract)
              .withDomain(domainComposer.forDomain(DomainFixture.getRandomDomain()).persist())
              .withInjector(injectorB)
              .withAttackPattern(attackPatternComposer.forAttackPattern(attackPatternB))
              .withPayload(payloadComposer.forPayload(payloadB))
              .persist();
      injectorContractWrapperComposers.add(contractComposer);

      InjectAssistantInput input = new InjectAssistantInput();
      input.setAssetGroupIds(List.of());
      input.setAssetIds(List.of());
      input.setAttackPatternIds(List.of(attackPatternB.getId()));
      input.setInjectByTTPNumber(1);

      // Act: no ambient tenant set, exactly as on the non-prefixed route (TenantInterceptor only
      // sets TenantContext on the tenant-prefixed path).
      TenantContext.clearCurrentTenant();
      List<Inject> generated;
      try {
        generated = injectAssistantService.generateInjectsForScenario(scenarioB, input);
      } finally {
        TenantContext.setCurrentTenant(previousTenant);
      }

      // Assert: the technical contract in tenant B was selected, not the manual placeholder.
      assertEquals(1, generated.size());
      assertEquals(
          technicalContract.getId(),
          generated.getFirst().getInjectorContract().orElseThrow().getId());
    }

    @DisplayName(
        "Given a scenario in another tenant with no ambient tenant set, should create the injects"
            + " of a vulnerability from that tenant's contract")
    @Test
    void
        given_noAmbientTenantAndScenarioInAnotherTenant_should_selectVulnerabilityContractInThatTenant()
            throws Exception {
      // Arrange: tenant B holds the vulnerability and the contract linked to it, nothing of it in
      // the default tenant the ambient tenant falls back to. The service is called directly for the
      // reason given by the sibling test above.
      Tenant tenantB = tenantHelper.createTenantWithCurrentUser("inject-assistant-vuln-b");
      builtinConnectorRegistration.register(manualInjectorIntegrationFactory, tenantB.getId());

      Vulnerability vulnerabilityB = new Vulnerability();
      vulnerabilityB.setExternalId(VulnerabilityFixture.getRandomExternalVulnerabilityId());
      vulnerabilityB.setCvssV31(VulnerabilityFixture.VULNERABILITY_CVSS_V31);
      vulnerabilityB.setTenant(new Tenant(tenantB.getId()));

      Scenario scenarioB = new Scenario();
      scenarioB.setName("Header route vulnerability scenario B");
      scenarioB.setTenant(new Tenant(tenantB.getId()));
      scenarioB = scenarioService.createScenario(scenarioB);

      InjectorContract technicalContract = InjectorContractFixture.createDefaultInjectorContract();
      technicalContract.setTenant(new Tenant(tenantB.getId()));

      String previousTenant = TenantContext.getCurrentTenant();
      TenantContext.setCurrentTenant(tenantB.getId());
      Injector injectorB;
      try {
        injectorB = injectorFixture.getWellKnownOaevImplantInjector();
      } finally {
        TenantContext.setCurrentTenant(previousTenant);
      }

      InjectorContractComposer.Composer contractComposer =
          injectorContractComposer
              .forInjectorContract(technicalContract)
              .withDomain(domainComposer.forDomain(DomainFixture.getRandomDomain()).persist())
              .withInjector(injectorB)
              .withVulnerability(vulnerabilityComposer.forVulnerability(vulnerabilityB))
              .persist();
      injectorContractWrapperComposers.add(contractComposer);

      // The contract a placeholder inject would carry: a different row, so the two outcomes differ.
      InjectorContract placeholderContract =
          InjectorContractFixture.createDefaultInjectorContract();
      placeholderContract.setTenant(new Tenant(tenantB.getId()));
      injectorContractWrapperComposers.add(
          injectorContractComposer
              .forInjectorContract(placeholderContract)
              .withDomain(domainComposer.forDomain(DomainFixture.getRandomDomain()).persist())
              .withInjector(injectorB)
              .persist());

      // Act: no ambient tenant set, as on the non-prefixed route.
      TenantContext.clearCurrentTenant();
      List<Inject> generated;
      try {
        generated =
            injectAssistantService.generateInjectsWithTargetsByVulnerabilities(
                scenarioB, Set.of(vulnerabilityB), Map.of(), 1, placeholderContract);
      } finally {
        TenantContext.setCurrentTenant(previousTenant);
      }

      // Assert: the contract of tenant B linked to the vulnerability was selected, not the
      // placeholder.
      assertEquals(1, generated.size());
      assertEquals(
          technicalContract.getId(),
          generated.getFirst().getInjectorContract().orElseThrow().getId());
    }

    private Tenant tenantWithPayloadInjector(String name) throws Exception {
      Tenant tenant = tenantHelper.createTenantWithCurrentUser(name);
      builtinConnectorRegistration.register(manualInjectorIntegrationFactory, tenant.getId());
      String previousTenant = TenantContext.getCurrentTenant();
      TenantContext.setCurrentTenant(tenant.getId());
      try {
        injectorFixture.getWellKnownOaevImplantInjector();
      } finally {
        TenantContext.setCurrentTenant(previousTenant);
      }
      return tenant;
    }

    private List<Inject> generateForUnlinkedVulnerability(
        Tenant tenant, List<VulnerabilityAffectedProduct> products) {
      Vulnerability vulnerability = new Vulnerability();
      vulnerability.setExternalId(VulnerabilityFixture.getRandomExternalVulnerabilityId());
      vulnerability.setCvssV31(VulnerabilityFixture.VULNERABILITY_CVSS_V31);
      vulnerability.setTenant(new Tenant(tenant.getId()));
      vulnerability.setAffectedProducts(new ArrayList<>(products));

      Scenario scenario = new Scenario();
      scenario.setName("Installed version check scenario");
      scenario.setTenant(new Tenant(tenant.getId()));
      scenario = scenarioService.createScenario(scenario);

      // The placeholder is linked to the injector of the same tenant: the default fixture's
      // injector lives in the default tenant, and the link row must carry the contract's tenant.
      String previousTenant = TenantContext.getCurrentTenant();
      TenantContext.setCurrentTenant(tenant.getId());
      Injector injector;
      try {
        injector = injectorFixture.getWellKnownOaevImplantInjector();
      } finally {
        TenantContext.setCurrentTenant(previousTenant);
      }

      InjectorContract placeholderContract =
          InjectorContractFixture.createDefaultInjectorContract();
      placeholderContract.setTenant(new Tenant(tenant.getId()));
      injectorContractWrapperComposers.add(
          injectorContractComposer
              .forInjectorContract(placeholderContract)
              .withDomain(domainComposer.forDomain(DomainFixture.getRandomDomain()).persist())
              .withInjector(injector)
              .persist());

      return injectAssistantService.generateInjectsWithTargetsByVulnerabilities(
          scenario, Set.of(vulnerability), Map.of(), 1, placeholderContract);
    }

    @DisplayName(
        "Given a vulnerability with no contract and a curated affected product, should generate"
            + " one enabled installed-version check per platform")
    @Test
    void given_curatedAffectedProduct_should_generateEnabledInstalledVersionChecks()
        throws Exception {
      Tenant tenant = tenantWithPayloadInjector("installed-version-curated");
      VulnerabilityAffectedProduct chrome =
          VulnerabilityAffectedProduct.builder()
              .vendor("google")
              .product("chrome")
              .versionEndExcluding("120.0.6099.109")
              .build();

      List<Inject> generated = generateForUnlinkedVulnerability(tenant, List.of(chrome));

      assertEquals(3, generated.size());
      generated.forEach(
          inject -> {
            assertTrue(inject.isEnabled());
            InjectorContract contract = inject.getInjectorContract().orElseThrow();
            assertNotNull(contract.getPayload());
            assertEquals(Command.COMMAND_TYPE, contract.getPayload().getType());
            assertTrue(
                inject
                    .getContent()
                    .get(InstalledVersionCheckScripts.SPEC_KEY)
                    .asText()
                    .startsWith("A|google:chrome|"));
          });

      // A second generation reuses the same built-in contracts: no second payload per tenant.
      List<Inject> again = generateForUnlinkedVulnerability(tenant, List.of(chrome));
      assertEquals(contractIds(generated), contractIds(again), "the built-in check must be reused");
    }

    @DisplayName(
        "Given a vulnerability with no contract and an unmapped affected product, should generate"
            + " a name-search check that can only conclude inconclusive")
    @Test
    void given_unmappedAffectedProduct_should_generateNameSearchChecks() throws Exception {
      Tenant tenant = tenantWithPayloadInjector("installed-version-unmapped");
      VulnerabilityAffectedProduct widget =
          VulnerabilityAffectedProduct.builder()
              .vendor("acme")
              .product("super_widget")
              .versionEndExcluding("4.2")
              .build();

      List<Inject> generated = generateForUnlinkedVulnerability(tenant, List.of(widget));

      assertEquals(3, generated.size());
      generated.forEach(
          inject ->
              assertEquals(
                  "B|acme:super_widget|super widget",
                  inject.getContent().get(InstalledVersionCheckScripts.SPEC_KEY).asText()));
    }

    @DisplayName(
        "Given a vulnerability with no contract and no affected product, should keep the manual"
            + " placeholder")
    @Test
    void given_noAffectedProduct_should_keepPlaceholder() throws Exception {
      Tenant tenant = tenantWithPayloadInjector("installed-version-none");

      List<Inject> generated = generateForUnlinkedVulnerability(tenant, List.of());

      assertEquals(1, generated.size());
      assertFalse(generated.getFirst().isEnabled());
      assertNull(generated.getFirst().getInjectorContract().orElseThrow().getPayload());
      assertTrue(
          generated
              .getFirst()
              .getDescription()
              .endsWith(
                  "no affected product or version range is stored for it"
                      + " (the NVD collector sends them)."));
    }

    @DisplayName(
        "Given a vulnerability whose products cannot be looked for on any platform, should say"
            + " that no installed-version check applies")
    @Test
    void given_productsWithNoCheck_should_sayNoCheckApplies() throws Exception {
      Tenant tenant = tenantWithPayloadInjector("installed-version-no-check");
      VulnerabilityAffectedProduct noName =
          VulnerabilityAffectedProduct.builder().vendor("acme").product("$$$").build();

      List<Inject> generated = generateForUnlinkedVulnerability(tenant, List.of(noName));

      assertEquals(1, generated.size());
      assertFalse(generated.getFirst().isEnabled());
      assertTrue(
          generated
              .getFirst()
              .getDescription()
              .endsWith("no contract is linked and no installed-version check applies."));
    }

    private static Set<String> contractIds(List<Inject> injects) {
      Set<String> ids = new HashSet<>();
      injects.forEach(inject -> ids.add(inject.getInjectorContract().orElseThrow().getId()));
      return ids;
    }

    @DisplayName("Given number of inject by ttp more than 5, should throw an exception")
    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    void given_injectByTTPNumberMoreThan5_should_throwAnException() {
      // --PREPARE--
      InjectAssistantInput input = new InjectAssistantInput();
      input.setAssetGroupIds(List.of(ALL_ASSETGROUP.getId()));
      input.setAssetIds(List.of(LINUX_X86_64.getId(), WINDOWS_X86_64.getId()));
      input.setAttackPatternIds(List.of(ATTACKPATTERN.getId()));
      input.setInjectByTTPNumber(10);

      // --EXECUTE--
      Exception exception =
          assertThrows(
              ServletException.class,
              () ->
                  mvc.perform(
                      post(SCENARIO_URI + "/" + SCENARIO.getId() + "/injects/assistant")
                          .content(asJsonString(input))
                          .contentType(MediaType.APPLICATION_JSON)
                          .accept(MediaType.APPLICATION_JSON)
                          .with(csrf())));

      // --ASSERT--
      assertTrue(
          exception
              .getMessage()
              .contains("Number of inject by Attack Pattern must be less than or equal to 5"));
    }

    @DisplayName(
        "Given an injector contract matching all platforms, should create one inject with all assets and asset groups")
    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    void
        given_InjectorContractMatchingAllPlatforms_should_createOneInjectWithAllAssetsAndAssetGroup()
            throws Exception {
      Endpoint.PLATFORM_TYPE[] allPlatforms =
          new Endpoint.PLATFORM_TYPE[] {
            Endpoint.PLATFORM_TYPE.MacOS,
            Endpoint.PLATFORM_TYPE.Linux,
            Endpoint.PLATFORM_TYPE.Windows
          };
      buildInjectorContract(
          ATTACKPATTERN, allPlatforms, Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES);

      InjectAssistantInput input = new InjectAssistantInput();
      input.setAssetGroupIds(List.of(ALL_ASSETGROUP.getId()));
      input.setAssetIds(List.of(LINUX_X86_64.getId(), WINDOWS_X86_64.getId()));
      input.setAttackPatternIds(List.of(ATTACKPATTERN.getId()));
      input.setInjectByTTPNumber(1);

      String response =
          mvc.perform(
                  post(SCENARIO_URI + "/" + SCENARIO.getId() + "/injects/assistant")
                      .content(asJsonString(input))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      Set<Inject> injects = injectRepository.findByScenarioId(SCENARIO.getId());
      Inject inject = injects.stream().findFirst().get();

      JSONArray jsonArray = new JSONArray(response);
      assertEquals(1, jsonArray.length());
      assertEquals(JsonPath.read(response, "$[0].inject_id"), inject.getId());

      assertEquals(1, injects.size());
      assertEquals(2, inject.getAssets().size());
      assertEquals(1, inject.getAssetGroups().size());
      AssetGroup assetGroupInject = inject.getAssetGroups().getFirst();
      assertEquals(ALL_ASSETGROUP.getId(), assetGroupInject.getId());
      org.hamcrest.MatcherAssert.assertThat(
          inject.getAssets().stream().map(Asset::getId).toList(),
          org.hamcrest.Matchers.containsInAnyOrder(LINUX_X86_64.getId(), WINDOWS_X86_64.getId()));
    }

    // TODO fix the code for this case
    @DisplayName(
        "Given injectorContract matching all Windows, should create one inject with all windows assets and with all windows group")
    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    void given_InjectorContractMatchingAllWindows_should_createOneInject() throws Exception {
      buildInjectorContract(
          ATTACKPATTERN,
          new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Windows},
          Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES);

      InjectAssistantInput input = new InjectAssistantInput();
      input.setAssetIds(List.of(WINDOWS_X86_64.getId()));
      input.setAssetGroupIds(List.of(ALL_WINDOWS.getId()));
      input.setAttackPatternIds(List.of(ATTACKPATTERN.getId()));
      input.setInjectByTTPNumber(1);

      String response =
          mvc.perform(
                  post(SCENARIO_URI + "/" + SCENARIO.getId() + "/injects/assistant")
                      .content(asJsonString(input))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      Set<Inject> injects = injectRepository.findByScenarioId(SCENARIO.getId());

      JSONArray jsonArray = new JSONArray(response);
      assertEquals(1, jsonArray.length());
      Inject inject = injects.stream().findFirst().get();
      assertEquals(JsonPath.read(response, "$[0].inject_id"), inject.getId());

      assertEquals(1, injects.size());
      assertEquals(1, inject.getAssets().size());
      assertEquals(1, inject.getAssetGroups().size());
      AssetGroup assetGroupInject = inject.getAssetGroups().getFirst();
      assertEquals(ALL_WINDOWS.getId(), assetGroupInject.getId());
      Asset assetInject = inject.getAssets().getFirst();
      assertEquals(WINDOWS_X86_64.getId(), assetInject.getId());
    }

    @DisplayName(
        "Given injectorContracts each matching Windows x86_64 and Windows arm64, should create two injects")
    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    void given_TwoInjectorContractWindows_should_createTwoInjects() throws Exception {
      buildInjectorContract(
          ATTACKPATTERN,
          new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Windows},
          Payload.PAYLOAD_EXECUTION_ARCH.x86_64);
      buildInjectorContract(
          ATTACKPATTERN,
          new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Windows},
          Payload.PAYLOAD_EXECUTION_ARCH.arm64);

      InjectAssistantInput input = new InjectAssistantInput();
      input.setAssetIds(List.of(WINDOWS_X86_64.getId(), WINDOWS_ARM64.getId()));
      input.setAttackPatternIds(List.of(ATTACKPATTERN.getId()));
      input.setInjectByTTPNumber(1);

      String response =
          mvc.perform(
                  post(SCENARIO_URI + "/" + SCENARIO.getId() + "/injects/assistant")
                      .content(asJsonString(input))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      Set<Inject> injects = injectRepository.findByScenarioId(SCENARIO.getId());

      JSONArray jsonArray = new JSONArray(response);
      assertEquals(2, jsonArray.length());
      assertEquals(2, injects.size());
    }

    @DisplayName("Given injectorContracts that do not match Windows, should create manualInject")
    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    void given_NoInjectorContractMatching_should_createManualInject() throws Exception {
      buildInjectorContract(
          ATTACKPATTERN,
          new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.MacOS},
          Payload.PAYLOAD_EXECUTION_ARCH.arm64);

      InjectAssistantInput input = new InjectAssistantInput();
      input.setAssetIds(List.of(LINUX_X86_64.getId()));
      input.setAssetGroupIds(List.of(ALL_WINDOWS.getId()));
      input.setAttackPatternIds(List.of(ATTACKPATTERN.getId()));
      input.setInjectByTTPNumber(1);

      String response =
          mvc.perform(
                  post(SCENARIO_URI + "/" + SCENARIO.getId() + "/injects/assistant")
                      .content(asJsonString(input))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      Set<Inject> injects = injectRepository.findByScenarioId(SCENARIO.getId());

      JSONArray jsonArray = new JSONArray(response);
      assertEquals(2, jsonArray.length());
      assertEquals(2, injects.size());
      injects.forEach(
          i -> {
            assertEquals(ManualContract.MANUAL_DEFAULT, i.getInjectorContract().get().getId());
            boolean hasLinuxPlatform =
                Arrays.stream(i.getInjectorContract().get().getPlatforms())
                    .anyMatch(platform -> platform == Endpoint.PLATFORM_TYPE.Linux);
            if (hasLinuxPlatform) {
              assertEquals(
                  "This placeholder is disabled because the TTP "
                      + ATTACKPATTERN.getExternalId()
                      + " with platform Linux and architecture x86_64 is currently not covered. Please create the payloads for the missing TTP",
                  i.getDescription());
            }
          });
    }

    // Test inject number per TTP
    @DisplayName("Given injectByTTPNumber to 2, should create 2 injects")
    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    void given_TwoInjectByTTPNumber_should_createTwoInjects() throws Exception {
      buildInjectorContract(
          ATTACKPATTERN,
          new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Windows},
          Payload.PAYLOAD_EXECUTION_ARCH.x86_64);
      buildInjectorContract(
          ATTACKPATTERN,
          new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Windows},
          Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES);

      InjectAssistantInput input = new InjectAssistantInput();
      input.setAssetIds(List.of(WINDOWS_X86_64.getId()));
      input.setAttackPatternIds(List.of(ATTACKPATTERN.getId()));
      input.setInjectByTTPNumber(2);

      String response =
          mvc.perform(
                  post(SCENARIO_URI + "/" + SCENARIO.getId() + "/injects/assistant")
                      .content(asJsonString(input))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      Set<Inject> injects = injectRepository.findByScenarioId(SCENARIO.getId());

      JSONArray jsonArray = new JSONArray(response);
      assertEquals(2, jsonArray.length());
      assertEquals(2, injects.size());
    }

    @DisplayName("Retrieve injects simple list for scenario with asset")
    @Test
    @Transactional
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    void retrieveInjectSimpleForScenarioTestWithAsset() throws Exception {
      // -- PREPARE --
      ScenarioComposer.Composer composer =
          scenarioComposer
              .forScenario(ScenarioFixture.createDefaultCrisisScenario())
              .withInject(
                  injectComposer
                      .forInject(InjectFixture.getDefaultInject())
                      .withTeam(teamComposer.forTeam(TeamFixture.getDefaultTeam()))
                      .withExercise(
                          exerciseComposer.forExercise(ExerciseFixture.createDefaultExercise()))
                      .withTag(tagComposer.forTag(TagFixture.getTagWithText("test")))
                      .withEndpoint(endpointComposer.forEndpoint(EndpointFixture.createEndpoint())))
              .persist();

      // -- EXECUTE --
      String response =
          mvc.perform(
                  get(SCENARIO_URI + "/" + composer.get().getId() + "/injects/simple")
                      .accept(MediaType.APPLICATION_JSON))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -- ASSERT --
      assertNotNull(response);
      assertEquals(composer.get().getId(), JsonPath.read(response, "$[0].inject_scenario"));
      assertNotNull(JsonPath.read(response, "$[0].inject_updated_at"));

      // -- CLEAN --
      composer.delete();
    }

    @DisplayName("Retrieve injects simple list for scenario with asset group")
    @Test
    @Transactional
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @Order(value = 13)
    void retrieveInjectSimpleForScenarioTestWithAssetGroup() throws Exception {
      // -- PREPARE --
      ScenarioComposer.Composer composer =
          scenarioComposer
              .forScenario(ScenarioFixture.createDefaultCrisisScenario())
              .withInject(
                  injectComposer
                      .forInject(InjectFixture.getDefaultInject())
                      .withTeam(teamComposer.forTeam(TeamFixture.getDefaultTeam()))
                      .withExercise(
                          exerciseComposer.forExercise(ExerciseFixture.createDefaultExercise()))
                      .withTag(tagComposer.forTag(TagFixture.getTagWithText("test")))
                      .withAssetGroup(
                          assetGroupComposer.forAssetGroup(
                              AssetGroupFixture.createDefaultAssetGroup("test"))))
              .persist();

      // -- EXECUTE --
      String response =
          mvc.perform(
                  get(SCENARIO_URI + "/" + composer.get().getId() + "/injects/simple")
                      .accept(MediaType.APPLICATION_JSON))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -- ASSERT --
      assertNotNull(response);
      assertEquals(composer.get().getId(), JsonPath.read(response, "$[0].inject_scenario"));

      // -- CLEAN --
      composer.delete();
    }
  }

  @Nested
  @DisplayName("Inject check")
  @WithMockUser(isAdmin = true)
  class ScenarioInjectsCheck {
    @DisplayName(
        "createInjectForScenario: should return InjectOutput with inject_id and inject_ready")
    @Test
    @Order(1)
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    void createInjectForScenario_shouldReturnInjectOutputWithChecks() throws Exception {
      // -- PREPARE --
      InjectInput input = new InjectInput();
      input.setTitle("Test inject");
      input.setInjectorContract(EMAIL_DEFAULT);
      input.setDependsDuration(0L);

      // -- EXECUTE --
      String response =
          mvc.perform(
                  post(SCENARIO_URI + "/" + SCENARIO.getId() + "/injects")
                      .with(csrf())
                      .content(asJsonString(input))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -- ASSERT --
      assertNotNull(response);
      SCENARIO_INJECT_ID = JsonPath.read(response, "$.inject_id");
      assertNotNull(SCENARIO_INJECT_ID);
      assertTrue(
          response.contains("inject_ready"),
          "The response must include the inject_ready field from InjectOutput.");
    }

    @DisplayName(
        "createInjectForScenario: inject_ready should reflect missing content when contract is set")
    @Test
    @Order(2)
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    void createInjectForScenario_shouldReturnChecksReflectingInjectState() throws Exception {
      // -- PREPARE --
      InjectInput input = new InjectInput();
      input.setTitle("Inject with missing content");
      input.setInjectorContract(EMAIL_DEFAULT);
      input.setDependsDuration(0L);

      // -- EXECUTE --
      String response =
          mvc.perform(
                  post(SCENARIO_URI + "/" + SCENARIO.getId() + "/injects")
                      .with(csrf())
                      .content(asJsonString(input))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -- ASSERT --
      assertNotNull(JsonPath.read(response, "$.inject_id"));
      Object checks = JsonPath.read(response, "$.inject_ready");
      assertNotNull(checks, "inject_ready must not be null.");
    }

    @DisplayName(
        "updateInjectForScenario: should return InjectOutput with updated title and inject_ready")
    @Test
    @Order(3)
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    void updateInjectForScenario_shouldReturnInjectOutputWithChecks() throws Exception {
      // -- PREPARE --
      Inject inject =
          inDefaultTenant(() -> injectRepository.findById(SCENARIO_INJECT_ID).orElseThrow());
      InjectInput input = new InjectInput();
      String newTitle = "Updated inject title";
      input.setTitle(newTitle);
      input.setInjectorContract(
          inject.getInjectorContract().map(InjectorContract::getId).orElse(null));
      input.setDependsDuration(inject.getDependsDuration());

      // -- EXECUTE --
      String response =
          mvc.perform(
                  put(SCENARIO_URI + "/" + SCENARIO.getId() + "/injects/" + SCENARIO_INJECT_ID)
                      .with(csrf())
                      .content(asJsonString(input))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -- ASSERT --
      assertNotNull(response);
      assertEquals(newTitle, JsonPath.read(response, "$.inject_title"));
      assertTrue(
          response.contains("inject_ready"),
          "The response must contain inject_ready, indicating that it is an InjectOutput.");
      String returnedId = JsonPath.read(response, "$.inject_id");
      assertEquals(
          SCENARIO_INJECT_ID,
          returnedId,
          "Checks must be performed on the persisted inject, not on an intermediate instance.");
    }

    // -------------------------------------------------------------------------
    // duplicateInjectForScenario
    // -------------------------------------------------------------------------

    @DisplayName(
        "duplicateInjectForScenario: should return InjectOutput with new inject_id and inject_ready")
    @Test
    @Order(4)
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    void duplicateInjectForScenario_shouldReturnInjectOutputWithChecks() throws Exception {
      // -- EXECUTE --
      String response =
          mvc.perform(
                  post(SCENARIO_URI + "/" + SCENARIO.getId() + "/injects/" + SCENARIO_INJECT_ID)
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // -- ASSERT --
      assertNotNull(response);
      String duplicatedInjectId = JsonPath.read(response, "$.inject_id");

      assertNotEquals(
          SCENARIO_INJECT_ID,
          duplicatedInjectId,
          "The duplicated inject must have a new identifier.");

      assertTrue(
          response.contains("inject_ready"), "The duplication response must include inject_ready.");

      assertTrue(inDefaultTenant(() -> injectRepository.existsById(duplicatedInjectId)));
      String duplicatedTitle = JsonPath.read(response, "$.inject_title");
      assertTrue(
          duplicatedTitle.contains("duplicate"),
          "The title of the duplicated inject must contain the word “duplicate”.");
    }
  }
}
