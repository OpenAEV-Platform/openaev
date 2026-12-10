package io.openaev.rest.injector_contract;

import static io.openaev.api.autonomous.AutonomousRunApi.AUTONOMOUS_URI;
import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;
import static io.openaev.database.model.InjectorContract.CONTRACT_CONTENT_KEY_CONTRACT_ID;
import static io.openaev.rest.attack_pattern.AttackPatternApi.ATTACK_PATTERN_URI;
import static io.openaev.rest.injector.InjectorApi.INJECT0R_URI;
import static io.openaev.rest.injector.InjectorApi.TENANT_INJECTOR_URI;
import static io.openaev.rest.injector_contract.InjectorContractApi.INJECTOR_CONTRACT_URL;
import static io.openaev.rest.injector_contract.InjectorContractApi.TENANT_INJECTOR_CONTRACT_URL;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.api.autonomous.dto.CapabilityQueryInput;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.AttackPattern;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Grant;
import io.openaev.database.model.Group;
import io.openaev.database.model.Injector;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.InjectorContractId;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.InjectorContractRepository;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.rest.injector_contract.input.InjectorContractSearchPaginationInput;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.GrantFixture;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.InjectorFixture;
import io.openaev.utils.fixtures.PlatformRoleFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.composers.AttackPatternComposer;
import io.openaev.utils.fixtures.composers.GrantComposer;
import io.openaev.utils.fixtures.composers.InjectorContractComposer;
import io.openaev.utils.fixtures.composers.PlatformRoleComposer;
import io.openaev.utils.fixtures.composers.TenantGroupComposer;
import io.openaev.utils.fixtures.files.AttackPatternFixture;
import io.openaev.utils.fixtures.platform.PlatformGroupComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupFixture;
import io.openaev.utils.mockUser.TestUserHolder;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.RowTenantScope;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/**
 * The contracts listed for a technique (the capability report of autonomous runs), the contracts of
 * an attack pattern and the contracts of an injector are the contracts the threat arsenal search
 * shows the same user. One tenant holds two contracts of one technique and one injector, and a
 * contract of another injector and no technique; the user holds an observer grant on one of the
 * two.
 */
@TestInstance(PER_CLASS)
@Transactional
@WithMockUser
@DisplayName("Contract lists follow the threat arsenal visibility of the user")
class ContractListsThreatArsenalVisibilityTest extends IntegrationTest {

  private static final String ARSENAL_CONTRACT_IDS = "$.content[*].injector_contract_id";
  private static final String REPORT_CONTRACT_IDS =
      "$.resolutions[0].contracts[*].injector_contract_id";
  private static final String CONTRACT_IDS = "$[*].injector_contract_id";
  private static final String CONTENT_CONTRACT_IDS = "$[*]." + CONTRACT_CONTENT_KEY_CONTRACT_ID;

  /** A contract list on one URL form, and where its response carries the contract ids. */
  enum ContractRoute {
    CAPABILITY_REPORT(REPORT_CONTRACT_IDS, false),
    CAPABILITY_REPORT_IN_TENANT(REPORT_CONTRACT_IDS, true),
    ATTACK_PATTERN(CONTRACT_IDS, false),
    ATTACK_PATTERN_IN_TENANT(CONTRACT_IDS, true),
    INJECTOR(CONTENT_CONTRACT_IDS, false),
    INJECTOR_IN_TENANT(CONTENT_CONTRACT_IDS, true);

    private final String contractIds;
    private final boolean tenantPrefixed;

    ContractRoute(String contractIds, boolean tenantPrefixed) {
      this.contractIds = contractIds;
      this.tenantPrefixed = tenantPrefixed;
    }
  }

  /** Besides the grant, the user holds nothing or the superuser capability of a platform group. */
  enum Caller {
    TENANT_MEMBER,
    PLATFORM_SUPERUSER
  }

  @Autowired private MockMvc mvc;
  @Autowired private EntityManager entityManager;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private RowTenantScope rowTenantScope;
  @Autowired private TestUserHolder testUserHolder;
  @Autowired private InjectorContractRepository injectorContractRepository;
  @Autowired private AttackPatternComposer attackPatternComposer;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private TenantGroupComposer tenantGroupComposer;
  @Autowired private GrantComposer grantComposer;
  @Autowired private PlatformGroupComposer platformGroupComposer;
  @Autowired private PlatformRoleComposer platformRoleComposer;

  // The capability report is EE-gated; the mock's license checks default to "active".
  @MockitoBean private EnterpriseEditionService enterpriseEditionService;

  private String tenantId;
  private AttackPattern pattern;
  private String injectorId;
  private String grantedContractId;
  private String otherContractId;

  @BeforeEach
  void resetComposers() {
    attackPatternComposer.reset();
    injectorContractComposer.reset();
    tenantGroupComposer.reset();
    grantComposer.reset();
    platformGroupComposer.reset();
    platformRoleComposer.reset();
  }

  @Nested
  @DisplayName("Users who see part of the threat arsenal")
  class UsersWhoSeePartOfTheArsenal {

    static Stream<Arguments> callersAndRoutes() {
      return Arrays.stream(Caller.values())
          .flatMap(c -> Arrays.stream(ContractRoute.values()).map(r -> Arguments.of(c, r)));
    }

    @ParameterizedTest
    @MethodSource("callersAndRoutes")
    @DisplayName("given_contractOutsideTheUsersArsenal_should_listWhatTheArsenalSearchLists")
    void given_contractOutsideTheUsersArsenal_should_listWhatTheArsenalSearchLists(
        Caller caller, ContractRoute route) throws Exception {
      // Arrange
      seedTwoContractsOfOneTechnique(Set.of(), caller == Caller.PLATFORM_SUPERUSER);
      assertThat(storedContractIds()).containsExactlyInAnyOrder(grantedContractId, otherContractId);

      // Act
      String arsenal = searchArsenal(route.tenantPrefixed);
      String listed = list(route);

      // Assert
      assertThatJson(arsenal)
          .inPath(ARSENAL_CONTRACT_IDS)
          .isArray()
          .containsExactly(grantedContractId);
      assertThatJson(listed).inPath(route.contractIds).isArray().containsExactly(grantedContractId);
    }

    @ParameterizedTest
    @EnumSource(ContractRoute.class)
    @DisplayName("given_contractGrantedToTheUser_should_listIt")
    void given_contractGrantedToTheUser_should_listIt(ContractRoute route) throws Exception {
      // Arrange
      seedTwoContractsOfOneTechnique(Set.of(), false);

      // Act
      String listed = list(route);

      // Assert
      assertThatJson(listed).inPath(route.contractIds).isArray().contains(grantedContractId);
    }

    @ParameterizedTest
    @EnumSource(
        value = ContractRoute.class,
        names = {"ATTACK_PATTERN", "ATTACK_PATTERN_IN_TENANT", "INJECTOR", "INJECTOR_IN_TENANT"})
    @DisplayName("given_unknownAttackPatternOrInjector_should_answerNotFound")
    void given_unknownAttackPatternOrInjector_should_answerNotFound(ContractRoute route)
        throws Exception {
      // Arrange
      tenantId =
          tenantHelper
              .createTenantWithCapabilities("contract-lists-" + UUID.randomUUID(), Set.of())
              .getId();

      // Act
      ResultActions response = mvc.perform(request(route, UUID.randomUUID().toString()));

      // Assert
      response.andExpect(status().isNotFound());
    }
  }

  @Nested
  @DisplayName("Users who see the whole threat arsenal of the tenant")
  class UsersWhoSeeTheWholeArsenal {

    static Stream<Arguments> capabilitiesAndRoutes() {
      return Stream.of(Capability.ACCESS_THREAT_ARSENALS, Capability.BYPASS)
          .flatMap(c -> Arrays.stream(ContractRoute.values()).map(r -> Arguments.of(c, r)));
    }

    @ParameterizedTest
    @MethodSource("capabilitiesAndRoutes")
    @DisplayName("given_tenantCapability_should_listEveryContractOfTheTechnique")
    void given_tenantCapability_should_listEveryContractOfTheTechnique(
        Capability capability, ContractRoute route) throws Exception {
      // Arrange
      seedTwoContractsOfOneTechnique(Set.of(capability), false);

      // Act
      String arsenal = searchArsenal(route.tenantPrefixed);
      String listed = list(route);

      // Assert
      assertThatJson(arsenal)
          .inPath(ARSENAL_CONTRACT_IDS)
          .isArray()
          .containsExactlyInAnyOrder(grantedContractId, otherContractId);
      assertThatJson(listed)
          .inPath(route.contractIds)
          .isArray()
          .containsExactlyInAnyOrder(grantedContractId, otherContractId);
    }

    @ParameterizedTest
    @EnumSource(ContractRoute.class)
    @WithMockUser(isAdmin = true)
    @DisplayName("given_platformAdmin_should_listEveryContractOfTheTechnique")
    void given_platformAdmin_should_listEveryContractOfTheTechnique(ContractRoute route)
        throws Exception {
      // Arrange
      seedTwoContractsOfOneTechnique(Set.of(), false);

      // Act
      String listed = list(route);

      // Assert
      assertThatJson(listed)
          .inPath(route.contractIds)
          .isArray()
          .containsExactlyInAnyOrder(grantedContractId, otherContractId);
    }
  }

  private void seedTwoContractsOfOneTechnique(
      Set<Capability> capabilities, boolean platformSuperuser) throws Exception {
    Tenant tenant =
        tenantHelper.createTenantWithCapabilities(
            "contract-lists-" + UUID.randomUUID(), capabilities);
    tenantId = tenant.getId();
    Injector injector = InjectorFixture.createDefaultPayloadInjector();
    AttackPatternComposer.Composer patternComposer =
        attackPatternComposer.forAttackPattern(AttackPatternFixture.createDefaultAttackPattern());
    InjectorContractComposer.Composer granted = contractOf(tenant, injector, patternComposer);
    InjectorContractComposer.Composer other = contractOf(tenant, injector, patternComposer);
    InjectorContractComposer.Composer ofAnotherInjector =
        injectorContractComposer
            .forInjectorContract(InjectorContractFixture.createImplantInjectorContract())
            .withInjector(InjectorFixture.createDefaultPayloadInjector())
            .withTenant(tenant);
    rowTenantScope.write(
        tenantId,
        () -> {
          granted.persist();
          other.persist();
          ofAnotherInjector.persist();
        });
    pattern = patternComposer.get();
    injectorId = injector.getId();
    grantedContractId = granted.get().getId();
    otherContractId = other.get().getId();

    Group group = TenantGroupFixture.getGroup("contract-lists-grant");
    group.setUsers(new ArrayList<>(List.of(testUserHolder.get())));
    tenantGroupComposer
        .forGroup(group)
        .withTenant(tenant)
        .withGrant(
            grantComposer.forGrant(
                GrantFixture.getGrantForThreatArsenal(
                    grantedContractId, Grant.GRANT_TYPE.OBSERVER)))
        .persist();
    if (platformSuperuser) {
      Group platformGroup = PlatformGroupFixture.getPlatformGroup("superuser-" + UUID.randomUUID());
      platformGroup.setUsers(new ArrayList<>(List.of(testUserHolder.get())));
      platformGroupComposer
          .forPlatformGroup(platformGroup)
          .withRole(
              platformRoleComposer.forPlatformRole(
                  PlatformRoleFixture.getPlatformRole(
                      "superuser-" + UUID.randomUUID(), Set.of(Capability.BYPASS))))
          .persist();
    }
    entityManager.flush();
    entityManager.clear();
    testUserHolder.refreshSecurityContext();
  }

  /** The injector is linked before the contract takes its tenant, as the composer expects. */
  private InjectorContractComposer.Composer contractOf(
      Tenant tenant, Injector injector, AttackPatternComposer.Composer patternComposer)
      throws Exception {
    return injectorContractComposer
        .forInjectorContract(InjectorContractFixture.createImplantInjectorContract())
        .withInjector(injector)
        .withTenant(tenant)
        .withAttackPattern(patternComposer);
  }

  /** The two seeded contracts, read through the repository in the tenant that owns them. */
  private List<String> storedContractIds() {
    entityManager.flush();
    entityManager.clear();
    List<String> stored =
        tenantTx.executeOnCurrentTransaction(
            TxCtx.forTenant(tenantId),
            () ->
                Stream.of(grantedContractId, otherContractId)
                    .flatMap(
                        id ->
                            injectorContractRepository
                                .findById(new InjectorContractId(id, tenantId))
                                .stream())
                    .map(InjectorContract::getId)
                    .toList());
    testUserHolder.refreshSecurityContext();
    return stored;
  }

  private String searchArsenal(boolean tenantPrefixed) throws Exception {
    InjectorContractSearchPaginationInput input = new InjectorContractSearchPaginationInput();
    input.setPage(0);
    input.setSize(10);
    input.setInjectorContractIdsToProcess(List.of(grantedContractId, otherContractId));
    return perform(
        withBody(
            tenantPrefixed
                ? post(TENANT_INJECTOR_CONTRACT_URL + "/search", tenantId)
                : post(INJECTOR_CONTRACT_URL + "/search"),
            input));
  }

  private String list(ContractRoute route) throws Exception {
    return perform(
        request(
            route,
            switch (route) {
              case INJECTOR, INJECTOR_IN_TENANT -> injectorId;
              default -> pattern.getId();
            }));
  }

  /** The request of the route; the capability report asks for the technique of the seed. */
  private RequestBuilder request(ContractRoute route, String parentId) {
    String contractsOf = "/{id}/injector_contracts";
    return switch (route) {
      case CAPABILITY_REPORT, CAPABILITY_REPORT_IN_TENANT -> {
        CapabilityQueryInput input = new CapabilityQueryInput();
        input.setTechniques(List.of(pattern.getExternalId()));
        yield withBody(
            route.tenantPrefixed
                ? post(TENANT_PREFIX + "/autonomous-runs/capabilities/resolve", tenantId)
                : post(AUTONOMOUS_URI + "/capabilities/resolve"),
            input);
      }
      case ATTACK_PATTERN -> get(ATTACK_PATTERN_URI + contractsOf, parentId);
      case ATTACK_PATTERN_IN_TENANT ->
          get(TENANT_PREFIX + "/attack_patterns" + contractsOf, tenantId, parentId);
      case INJECTOR -> get(INJECT0R_URI + contractsOf, parentId);
      case INJECTOR_IN_TENANT -> get(TENANT_INJECTOR_URI + contractsOf, tenantId, parentId);
    };
  }

  private static RequestBuilder withBody(MockHttpServletRequestBuilder request, Object body) {
    return request.contentType(MediaType.APPLICATION_JSON).content(asJsonString(body)).with(csrf());
  }

  private String perform(RequestBuilder request) throws Exception {
    return mvc.perform(request)
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }
}
