package io.openaev.rest.injector_contract;

import static io.openaev.migration.V6_20261014160000000__Make_injector_contract_unique_indexes_tenant_aware.EXTERNAL_ID_INDEX;
import static io.openaev.rest.injector_contract.InjectorContractApi.INJECTOR_CONTRACT_URL;
import static io.openaev.service.UserService.buildAuthenticationToken;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultHandlers.print;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.IntegrationTest;
import io.openaev.database.model.*;
import io.openaev.database.repository.DomainRepository;
import io.openaev.database.repository.InjectorContractRepository;
import io.openaev.helper.SupportedLanguage;
import io.openaev.injector_contract.Contract;
import io.openaev.injector_contract.ContractConfig;
import io.openaev.injector_contract.ContractDef;
import io.openaev.injector_contract.fields.ContractText;
import io.openaev.rest.domain.enums.PresetDomain;
import io.openaev.rest.injector_contract.form.InjectorContractAddInput;
import io.openaev.rest.injector_contract.form.InjectorContractDomainDTO;
import io.openaev.rest.injector_contract.form.InjectorContractUpdateInput;
import io.openaev.rest.injector_contract.form.InjectorContractUpdateMappingInput;
import io.openaev.rest.injector_contract.input.InjectorContractSearchPaginationInput;
import io.openaev.rest.injector_contract.output.InjectorContractBaseOutput;
import io.openaev.rest.injector_contract.output.InjectorContractFullOutput;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.*;
import io.openaev.utils.fixtures.composers.*;
import io.openaev.utils.fixtures.files.AttackPatternFixture;
import io.openaev.utils.helpers.UserTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utils.pagination.SearchPaginationInput;
import jakarta.persistence.EntityManager;
import java.sql.BatchUpdateException;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.javacrumbs.jsonunit.core.Option;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("Injector Contract API tests")
public class InjectorContractApiTest extends IntegrationTest {

  @Autowired private MockMvc mvc;
  @Autowired private EntityManager em;
  @Autowired private ObjectMapper mapper;
  @Autowired private InjectorFixture injectorFixture;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private AttackPatternComposer attackPatternComposer;
  @Autowired private VulnerabilityComposer vulnerabilityComposer;
  @Autowired private InjectorContractRepository injectorContractRepository;
  @Autowired private InjectorContractService injectorContractService;
  @Autowired private DomainComposer domainComposer;
  @Autowired private PayloadComposer payloadComposer;
  @Autowired private DomainRepository domainRepository;
  @Autowired private TagComposer tagComposer;

  @Autowired private UserComposer userComposer;
  @Autowired private TenantGroupComposer tenantGroupComposer;
  @Autowired private TenantRoleComposer tenantRoleComposer;
  @Autowired private GrantComposer grantComposer;

  @Autowired private UserTestHelper userTestHelper;
  @Autowired private TenantIsolationTestHelper tenantHelper;

  @BeforeEach
  public void setup() {
    injectorContractComposer.reset();
    attackPatternComposer.reset();
    payloadComposer.reset();
    vulnerabilityComposer.reset();
    userComposer.reset();
    tenantGroupComposer.reset();
    tenantRoleComposer.reset();
    grantComposer.reset();
    domainComposer.reset();
    tagComposer.reset();
  }

  @Nested
  @DisplayName("With internal ID")
  class WithInternalId {

    @Test
    @DisplayName("When internal ID is empty, fetching by internal ID fails with NOT FOUND")
    void whenExternalIdIsNull_FetchingByExternalIdFailsWithBadRequest() throws Exception {
      mvc.perform(
              get(INJECTOR_CONTRACT_URL + "//")
                  .contentType(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isNotFound());
    }

    @Nested
    @DisplayName("When injector contract already exists")
    class WhenInjectorContractAlreadyExists {

      private void createStaticInjectorContract() {
        injectorContractComposer
            .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
            .withInjector(injectorFixture.getWellKnownOaevImplantInjector())
            .persist();
        em.flush();
        em.clear();
      }

      @BeforeEach
      void beforeEach() {
        createStaticInjectorContract();
      }

      @Test
      @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
      @DisplayName("Updating attack pattern mappings succeeds")
      void updatingAttackPatternMappingsSucceeds() throws Exception {
        for (int i = 0; i < 3; ++i) {
          attackPatternComposer
              .forAttackPattern(AttackPatternFixture.createDefaultAttackPattern())
              .persist();
        }
        em.flush();
        em.clear();

        InjectorContractUpdateMappingInput input = new InjectorContractUpdateMappingInput();
        input.setAttackPatternsIds(
            attackPatternComposer.generatedItems.stream().map(AttackPattern::getId).toList());

        mvc.perform(
                put(INJECTOR_CONTRACT_URL
                        + "/"
                        + injectorContractComposer.generatedItems.getFirst().getId()
                        + "/mapping")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(input))
                    .with(csrf()))
            .andExpect(status().isOk());
      }

      @Test
      @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
      @DisplayName(
          "Updating attack pattern mappings with non-existing attack patterns fail with NOT FOUND")
      void updatingAttackPatternMappingsWithNonExistingAttackPatternsFailWithNotFound()
          throws Exception {
        InjectorContractUpdateMappingInput input = new InjectorContractUpdateMappingInput();
        input.setAttackPatternsIds(List.of(UUID.randomUUID().toString()));

        mvc.perform(
                put(INJECTOR_CONTRACT_URL
                        + "/"
                        + injectorContractComposer.generatedItems.getFirst().getId()
                        + "/mapping")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(input))
                    .with(csrf()))
            .andExpect(status().isNotFound());
      }

      @Test
      @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
      @DisplayName("Fetching by internal ID succeeds")
      void fetchByExternalIdSucceeds() throws Exception {
        InjectorContract ic = injectorContractComposer.generatedItems.getFirst();
        String body =
            mvc.perform(
                    get(INJECTOR_CONTRACT_URL
                            + "/"
                            + injectorContractComposer.generatedItems.getFirst().getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .with(csrf()))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertThatJson(body)
            .whenIgnoringPaths("injector_contract_created_at", "injector_contract_updated_at")
            .when(Option.IGNORING_EXTRA_FIELDS)
            .isEqualTo(mapper.writeValueAsString(ic));
      }

      @Nested
      @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
      @DisplayName("When deleting an injector contract")
      class WhenDeletingAnInjectorContract {

        @Test
        @DisplayName("Deleting a non custom contract fails")
        void deleteNonCustomContractFails() throws Exception {
          mvc.perform(
                  delete(
                          INJECTOR_CONTRACT_URL
                              + "/"
                              + injectorContractComposer.generatedItems.getFirst().getId())
                      .contentType(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isBadRequest());
        }

        @Test
        @DisplayName("Deleting custom contract succeeds")
        void deleteCustomContractSucceeds() throws Exception {
          String customContractExternalId = "custom contract internal id";

          InjectorContract ic =
              InjectorContractFixture.createDefaultInjectorContractWithExternalId(
                  customContractExternalId);
          ic.setCustom(true);
          InjectorContract customContract =
              injectorContractComposer
                  .forInjectorContract(ic)
                  .withInjector(injectorFixture.getWellKnownOaevImplantInjector())
                  .persist()
                  .get();
          em.flush();
          em.clear();

          mvc.perform(
                  delete(INJECTOR_CONTRACT_URL + "/" + customContract.getExternalId())
                      .contentType(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isOk());
        }
      }

      @Test
      @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
      @DisplayName("Updating contract succeeds")
      void updateContractSucceeds() throws Exception {
        VulnerabilityComposer.Composer vulnWrapper =
            vulnerabilityComposer
                .forVulnerability(
                    VulnerabilityFixture.createVulnerabilityInput(
                        VulnerabilityFixture.getRandomExternalVulnerabilityId()))
                .persist();
        AttackPatternComposer.Composer attackPatternWrapper =
            attackPatternComposer
                .forAttackPattern(AttackPatternFixture.createDefaultAttackPattern())
                .persist();
        em.flush();
        Set<Domain> domains =
            domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().getSet();

        InjectorContractUpdateInput input = new InjectorContractUpdateInput();
        input.setContent("{\"fields\":[], \"arbitrary_field\": \"test\"}");
        input.setVulnerabilityIds(List.of(vulnWrapper.get().getId()));
        input.setAttackPatternsIds(List.of(attackPatternWrapper.get().getId()));
        input.setDomains(
            domains.stream()
                .map(InjectorContractDomainDTO::fromDomain)
                .collect(Collectors.toSet()));

        String response =
            mvc.perform(
                    put(INJECTOR_CONTRACT_URL
                            + "/"
                            + injectorContractComposer.generatedItems.getFirst().getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(input))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertThatJson(response)
            .node("injector_contract_attack_patterns")
            .isEqualTo(mapper.writeValueAsString(List.of(attackPatternWrapper.get().getId())));
        assertThatJson(response)
            .node("injector_contract_vulnerabilities")
            .isEqualTo(mapper.writeValueAsString(List.of(vulnWrapper.get().getId())));
      }

      @Test
      @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
      @DisplayName("Updating contract succeeds with external vuln IDs")
      void updateContractWithExtVulnIdsSucceeds() throws Exception {
        VulnerabilityComposer.Composer vulnWrapper =
            vulnerabilityComposer
                .forVulnerability(
                    VulnerabilityFixture.createVulnerabilityInput(
                        VulnerabilityFixture.getRandomExternalVulnerabilityId()))
                .persist();
        VulnerabilityComposer.Composer otherVulnWrapper =
            vulnerabilityComposer
                .forVulnerability(
                    VulnerabilityFixture.createVulnerabilityInput(
                        VulnerabilityFixture.getRandomExternalVulnerabilityId()))
                .persist();
        AttackPatternComposer.Composer attackPatternWrapper =
            attackPatternComposer
                .forAttackPattern(AttackPatternFixture.createDefaultAttackPattern())
                .persist();
        em.flush();

        Set<Domain> domains =
            domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().getSet();

        InjectorContractUpdateInput input = new InjectorContractUpdateInput();
        input.setContent("{\"fields\":[], \"arbitrary_field\": \"test\"}");
        input.setVulnerabilityIds(List.of(vulnWrapper.get().getId()));
        input.setVulnerabilityExternalIds(List.of(otherVulnWrapper.get().getExternalId()));
        input.setAttackPatternsIds(List.of(attackPatternWrapper.get().getId()));
        input.setDomains(
            domains.stream()
                .map(InjectorContractDomainDTO::fromDomain)
                .collect(Collectors.toSet()));

        String response =
            mvc.perform(
                    put(INJECTOR_CONTRACT_URL
                            + "/"
                            + injectorContractComposer.generatedItems.getFirst().getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(input))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertThatJson(response)
            .node("injector_contract_attack_patterns")
            .isEqualTo(mapper.writeValueAsString(List.of(attackPatternWrapper.get().getId())));
        // external iDs should override internal IDs for consistency
        assertThatJson(response)
            .node("injector_contract_vulnerabilities")
            .isEqualTo(mapper.writeValueAsString(List.of(otherVulnWrapper.get().getId())));
      }

      @Test
      @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
      @DisplayName("Updating contract links the vulnerabilities whatever the case of their ext IDs")
      void updateContractWithExtVulnIdsInAnyCaseLinksOnlyTheMatchingVulnerabilities()
          throws Exception {
        // Arrange: ids stored in genuinely different cases, a vulnerability that must stay out,
        // and the same id as a linked one in another tenant
        Vulnerability storedUpperSentLower =
            persistVulnerability("CVE-" + UUID.randomUUID().toString().toUpperCase());
        Vulnerability storedLowerSentUpper =
            persistVulnerability("cve-" + UUID.randomUUID().toString().toLowerCase());
        Vulnerability storedLowerSentAsStored =
            persistVulnerability("cve-" + UUID.randomUUID().toString().toLowerCase());
        Vulnerability unrelated =
            persistVulnerability(VulnerabilityFixture.getRandomExternalVulnerabilityId());
        Tenant otherTenant = tenantHelper.createTenant("other-tenant-vulnerabilities");
        Vulnerability sameIdInOtherTenant =
            persistVulnerabilityInTenant(storedUpperSentLower.getExternalId(), otherTenant);
        em.flush();
        em.clear();

        InjectorContractUpdateInput input = new InjectorContractUpdateInput();
        input.setContent("{\"fields\":[], \"arbitrary_field\": \"test\"}");
        input.setVulnerabilityExternalIds(
            List.of(
                storedUpperSentLower.getExternalId().toLowerCase(),
                storedLowerSentUpper.getExternalId().toUpperCase(),
                storedLowerSentAsStored.getExternalId()));

        // Act
        String response =
            mvc.perform(
                    put(INJECTOR_CONTRACT_URL
                            + "/"
                            + injectorContractComposer.generatedItems.getFirst().getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(input))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        // Assert: exactly the three matching vulnerabilities of the contract's tenant
        assertThatJson(response)
            .when(Option.IGNORING_ARRAY_ORDER)
            .node("injector_contract_vulnerabilities")
            .isEqualTo(
                mapper.writeValueAsString(
                    List.of(
                        storedUpperSentLower.getId(),
                        storedLowerSentUpper.getId(),
                        storedLowerSentAsStored.getId())));
        assertThat(response)
            .doesNotContain(unrelated.getId())
            .doesNotContain(sameIdInOtherTenant.getId());
      }

      private Vulnerability persistVulnerability(String externalId) {
        return vulnerabilityComposer
            .forVulnerability(VulnerabilityFixture.createVulnerabilityInput(externalId))
            .persist()
            .get();
      }

      private Vulnerability persistVulnerabilityInTenant(String externalId, Tenant tenant) {
        Vulnerability vulnerability = VulnerabilityFixture.createVulnerabilityInput(externalId);
        vulnerability.setTenant(tenant);
        return vulnerabilityComposer.forVulnerability(vulnerability).persist().get();
      }

      @Nested
      @DisplayName("When an injector sends the same update again")
      class WhenAnInjectorSendsTheSameUpdateAgain {

        private String contractId() {
          return injectorContractComposer.generatedItems.getFirst().getId();
        }

        private InjectorContractUpdateInput update(String content, List<String> cveIds) {
          InjectorContractUpdateInput input = new InjectorContractUpdateInput();
          input.setLabels(Map.of("en", "Synced contract"));
          input.setContent(content);
          input.setVulnerabilityExternalIds(cveIds);
          return input;
        }

        private void sendUpdate(InjectorContractUpdateInput input) throws Exception {
          mvc.perform(
                  put(INJECTOR_CONTRACT_URL + "/" + contractId())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(mapper.writeValueAsString(input))
                      .with(csrf()))
              .andExpect(status().isOk());
          em.flush();
          em.clear();
        }

        private InjectorContract reloadContract() {
          return injectorContractRepository
              .findByIdOrExternalId(contractId(), contractId())
              .orElseThrow();
        }

        private Statistics contractStatistics() {
          Statistics statistics =
              em.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
          statistics.setStatisticsEnabled(true);
          statistics.clear();
          return statistics;
        }

        private long contractUpdates(Statistics statistics) {
          return statistics.getEntityStatistics(InjectorContract.class.getName()).getUpdateCount();
        }

        @Test
        @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
        @DisplayName("Given an unchanged update, should write nothing and keep the update date")
        void given_unchangedUpdate_should_writeNothingAndKeepTheUpdateDate() throws Exception {
          // -- ARRANGE --
          InjectorContractUpdateInput input = update("{\"fields\":[]}", List.of());
          sendUpdate(input);
          Instant updatedAt = reloadContract().getUpdatedAt();
          em.clear();
          Statistics statistics = contractStatistics();

          // -- ACT --
          try {
            sendUpdate(input);

            // -- ASSERT --
            assertThat(contractUpdates(statistics)).isZero();
          } finally {
            statistics.setStatisticsEnabled(false);
          }
          assertThat(reloadContract().getUpdatedAt()).isEqualTo(updatedAt);
        }

        @Test
        @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
        @DisplayName(
            "Given an unchanged update with attack patterns, domains, CVEs and platforms, should"
                + " write nothing")
        void given_unchangedUpdateWithLinks_should_writeNothing() throws Exception {
          // -- ARRANGE --
          AttackPattern attackPattern =
              attackPatternComposer
                  .forAttackPattern(AttackPatternFixture.createDefaultAttackPattern())
                  .persist()
                  .get();
          String cveId = VulnerabilityFixture.getRandomExternalVulnerabilityId();
          persistVulnerability(cveId);
          em.flush();
          Set<Domain> domains =
              domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().getSet();
          InjectorContractUpdateInput input =
              update("{\"fields\":[{\"key\":\"target\"}]}", List.of(cveId));
          input.setAttackPatternsIds(List.of(attackPattern.getId()));
          input.setDomains(
              domains.stream()
                  .map(InjectorContractDomainDTO::fromDomain)
                  .collect(Collectors.toSet()));
          input.setPlatforms(new String[] {"Windows", "Linux"});
          sendUpdate(input);
          Instant updatedAt = reloadContract().getUpdatedAt();
          em.clear();
          Statistics statistics = contractStatistics();

          // -- ACT --
          try {
            sendUpdate(input);

            // -- ASSERT --
            assertThat(contractUpdates(statistics)).isZero();
            assertThat(statistics.getCollectionRecreateCount()).isZero();
            assertThat(statistics.getCollectionRemoveCount()).isZero();
            assertThat(statistics.getCollectionUpdateCount()).isZero();
          } finally {
            statistics.setStatisticsEnabled(false);
          }
          InjectorContract contract = reloadContract();
          assertThat(contract.getUpdatedAt()).isEqualTo(updatedAt);
          assertThat(contract.getAttackPatterns()).hasSize(1);
          assertThat(contract.getDomains()).hasSize(1);
          assertThat(contract.getVulnerabilities()).hasSize(1);
        }

        @Test
        @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
        @DisplayName("Given a changed label only, should write it and move the update date")
        void given_changedLabelOnly_should_writeItAndMoveTheUpdateDate() throws Exception {
          // -- ARRANGE --
          InjectorContractUpdateInput input = update("{\"fields\":[]}", List.of());
          sendUpdate(input);
          Instant updatedAt = reloadContract().getUpdatedAt();
          em.clear();

          // -- ACT --
          input.setLabels(Map.of("en", "Renamed contract"));
          sendUpdate(input);

          // -- ASSERT --
          InjectorContract contract = reloadContract();
          assertThat(contract.getLabels()).containsEntry("en", "Renamed contract");
          assertThat(contract.getUpdatedAt()).isAfter(updatedAt);
        }

        @Test
        @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
        @DisplayName("Given a new domain only, should link it and move the update date")
        void given_newDomainOnly_should_linkItAndMoveTheUpdateDate() throws Exception {
          // -- ARRANGE --
          Set<Domain> domains =
              domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().getSet();
          em.flush();
          InjectorContractUpdateInput input = update("{\"fields\":[]}", List.of());
          sendUpdate(input);
          Instant updatedAt = reloadContract().getUpdatedAt();
          em.clear();

          // -- ACT --
          input.setDomains(
              domains.stream()
                  .map(InjectorContractDomainDTO::fromDomain)
                  .collect(Collectors.toSet()));
          sendUpdate(input);

          // -- ASSERT --
          InjectorContract contract = reloadContract();
          assertThat(contract.getDomains())
              .extracting(Domain::getId)
              .containsExactlyElementsOf(domains.stream().map(Domain::getId).toList());
          assertThat(contract.getUpdatedAt()).isAfter(updatedAt);
        }

        @Test
        @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
        @DisplayName("Given a changed content, should write it and move the update date")
        void given_changedContent_should_writeItAndMoveTheUpdateDate() throws Exception {
          // -- ARRANGE --
          sendUpdate(update("{\"fields\":[]}", List.of()));
          Instant updatedAt = reloadContract().getUpdatedAt();
          em.clear();

          // -- ACT --
          sendUpdate(update("{\"fields\":[],\"changed\":true}", List.of()));

          // -- ASSERT --
          InjectorContract contract = reloadContract();
          assertThat(contract.getContent()).contains("changed");
          assertThat(contract.getUpdatedAt()).isAfter(updatedAt);
        }

        @Test
        @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
        @DisplayName("Given a new attack pattern only, should link it and move the update date")
        void given_newAttackPatternOnly_should_linkItAndMoveTheUpdateDate() throws Exception {
          // -- ARRANGE --
          AttackPattern attackPattern =
              attackPatternComposer
                  .forAttackPattern(AttackPatternFixture.createDefaultAttackPattern())
                  .persist()
                  .get();
          InjectorContractUpdateInput input = update("{\"fields\":[]}", List.of());
          sendUpdate(input);
          Instant updatedAt = reloadContract().getUpdatedAt();
          em.clear();

          // -- ACT --
          input.setAttackPatternsIds(List.of(attackPattern.getId()));
          sendUpdate(input);

          // -- ASSERT --
          InjectorContract contract = reloadContract();
          assertThat(contract.getAttackPatterns())
              .extracting(AttackPattern::getId)
              .containsExactly(attackPattern.getId());
          assertThat(contract.getUpdatedAt()).isAfter(updatedAt);
        }

        @Test
        @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
        @DisplayName(
            "Given a CVE created after the first sync, should link it at the next same update")
        void given_cveCreatedAfterTheFirstSync_should_linkItAtTheNextSameUpdate() throws Exception {
          // -- ARRANGE --
          String cveId = VulnerabilityFixture.getRandomExternalVulnerabilityId();
          InjectorContractUpdateInput input = update("{\"fields\":[]}", List.of(cveId));
          sendUpdate(input);
          InjectorContract firstSync = reloadContract();
          assertThat(firstSync.getVulnerabilities()).isEmpty();
          Instant updatedAt = firstSync.getUpdatedAt();
          em.clear();
          Vulnerability cve = persistVulnerability(cveId);
          em.flush();
          em.clear();

          // -- ACT --
          sendUpdate(input);

          // -- ASSERT --
          InjectorContract contract = reloadContract();
          assertThat(contract.getVulnerabilities())
              .extracting(Vulnerability::getId)
              .containsExactly(cve.getId());
          assertThat(contract.getUpdatedAt()).isAfter(updatedAt);
        }
      }
    }

    @Nested
    @DisplayName("When injector contract does not already exists")
    class WhenInjectorContractDoesNotAlreadyExists {

      private final String injectorContractInternalId = UUID.randomUUID().toString();
      private String tenantId;

      @BeforeEach
      void grantCurrentUserATenant() {
        // Grant capabilities on the ambient default tenant rather than creating a new one: tenant
        // creation also runs the onboarding chain (built-in injector/connector registration),
        // which would seed a second row for the well-known injector ID this test relies on being
        // unique.
        tenantId = Tenant.DEFAULT_TENANT_UUID;
        tenantHelper.grantCapabilitiesInTenant(tenantId, Set.of(Capability.MANAGE_TENANT_SETTINGS));
      }

      @Test
      @DisplayName("Without attack patterns, creating contract succeeds")
      void createContractSucceeds() throws Exception {
        Set<Domain> domains =
            domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().getSet();
        InjectorContractAddInput input = new InjectorContractAddInput();
        input.setId(injectorContractInternalId);
        input.setInjectorId(injectorFixture.getWellKnownOaevImplantInjector().getId());
        input.setDomains(
            domains.stream()
                .map(InjectorContractDomainDTO::fromDomain)
                .collect(Collectors.toSet()));
        input.setContent("{\"fields\":[]}");
        String response =
            mvc.perform(
                    post(INJECTOR_CONTRACT_URL)
                        .header("X-Tenant-Ids", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(input))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertThatJson(response)
            .when(Option.IGNORING_ARRAY_ORDER)
            .whenIgnoringPaths("injector_contract_created_at", "injector_contract_updated_at")
            .when(Option.IGNORING_EXTRA_FIELDS)
            .isEqualTo(
                String.format(
                    """
{
  "convertedContent":null,"listened":true,"injector_contract_id":"%s",
  "injector_contract_external_id":null,
  "injector_contract_labels":null,"injector_contract_manual":false,
  "injector_contract_content":"{\\"fields\\":[]}",
  "injector_contract_custom":true,"injector_contract_needs_executor":false,
  "injector_contract_platforms":[],"injector_contract_payload":null,
  "injector_contract_injectors":["49229430-b5b5-431f-ba5b-f36f599b0144"],
  "injector_contract_injector_names":{"49229430-b5b5-431f-ba5b-f36f599b0144":"OpenAEV Implant"},
  "injector_contract_attack_patterns":[],"injector_contract_vulnerabilities":[],
  "injector_contract_atomic_testing":true,
  "injector_contract_import_available":false,"injector_contract_arch":null,
  "injector_contract_injector_type":"openaev_implant",
  "injector_contract_domains":[],
  "injector_contract_tags":[]
}
""",
                    injectorContractInternalId));
      }

      @Test
      @DisplayName("With missing attack patterns, creating contract fails with NOT FOUND")
      void withMissingAttackPatternsCreateContractFailsWithNOTFOUND() throws Exception {
        Set<Domain> domains =
            domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().getSet();
        InjectorContractAddInput input = new InjectorContractAddInput();
        input.setId(injectorContractInternalId);
        input.setAttackPatternsIds(List.of(UUID.randomUUID().toString()));
        input.setInjectorId(injectorFixture.getWellKnownOaevImplantInjector().getId());
        input.setDomains(
            domains.stream()
                .map(InjectorContractDomainDTO::fromDomain)
                .collect(Collectors.toSet()));
        input.setContent("{\"fields\":[]}");

        mvc.perform(
                post(INJECTOR_CONTRACT_URL)
                    .header("X-Tenant-Ids", tenantId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(input))
                    .with(csrf()))
            .andExpect(status().isNotFound());
      }

      @Test
      @DisplayName("With missing vulnerabilities, creating contract fails with NOT FOUND")
      void withMissingVulnerabilitiesCreateContractFailsWithNOTFOUND() throws Exception {
        Set<Domain> domains =
            domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().getSet();
        InjectorContractAddInput input = new InjectorContractAddInput();
        input.setId(injectorContractInternalId);
        input.setVulnerabilityIds(List.of(UUID.randomUUID().toString()));
        input.setInjectorId(injectorFixture.getWellKnownOaevImplantInjector().getId());
        input.setDomains(
            domains.stream()
                .map(InjectorContractDomainDTO::fromDomain)
                .collect(Collectors.toSet()));
        input.setContent("{\"fields\":[]}");

        mvc.perform(
                post(INJECTOR_CONTRACT_URL)
                    .header("X-Tenant-Ids", tenantId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(input))
                    .with(csrf()))
            .andExpect(status().isNotFound());
      }

      @Test
      @DisplayName("With existing attack patterns by internal ID, creating contract succeeds")
      void withExistingAttackPatternsByInternalIdCreateContractSucceeds() throws Exception {
        for (int i = 0; i < 3; ++i) {
          attackPatternComposer
              .forAttackPattern(AttackPatternFixture.createDefaultAttackPattern())
              .persist();
        }
        em.flush();
        em.clear();
        Set<Domain> domains =
            domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().getSet();

        InjectorContractAddInput input = new InjectorContractAddInput();
        input.setId(injectorContractInternalId);
        input.setAttackPatternsIds(
            attackPatternComposer.generatedItems.stream().map(AttackPattern::getId).toList());
        input.setInjectorId(injectorFixture.getWellKnownOaevImplantInjector().getId());
        input.setDomains(
            domains.stream()
                .map(InjectorContractDomainDTO::fromDomain)
                .collect(Collectors.toSet()));
        input.setContent("{\"fields\":[]}");

        String response =
            mvc.perform(
                    post(INJECTOR_CONTRACT_URL)
                        .header("X-Tenant-Ids", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(input))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertThatJson(response)
            .when(Option.IGNORING_ARRAY_ORDER)
            .whenIgnoringPaths("injector_contract_created_at", "injector_contract_updated_at")
            .when(Option.IGNORING_EXTRA_FIELDS)
            .isEqualTo(
                String.format(
                    """
{
  "convertedContent":null,"listened":true,"injector_contract_id":"%s",
  "injector_contract_external_id":null,
  "injector_contract_labels":null,"injector_contract_manual":false,
  "injector_contract_content":"{\\"fields\\":[]}",
  "injector_contract_custom":true,"injector_contract_needs_executor":false,
  "injector_contract_platforms":[],"injector_contract_payload":null,
  "injector_contract_injectors":["49229430-b5b5-431f-ba5b-f36f599b0144"],
  "injector_contract_injector_names":{"49229430-b5b5-431f-ba5b-f36f599b0144":"OpenAEV Implant"},
  "injector_contract_attack_patterns":[%s],"injector_contract_vulnerabilities":[],
  "injector_contract_atomic_testing":true,
  "injector_contract_import_available":false,"injector_contract_arch":null,
  "injector_contract_injector_type":"openaev_implant",
  "injector_contract_domains":[],
  "injector_contract_tags":[]
}
""",
                    injectorContractInternalId,
                    String.join(
                        ",",
                        attackPatternComposer.generatedItems.stream()
                            .map(ap -> String.format("\"" + ap.getId() + "\""))
                            .toList())));
      }

      @Test
      @DisplayName("With existing attack patterns by external ID, creating contract succeeds")
      void withExistingAttackPatternsByExternalIdCreateContractSucceeds() throws Exception {
        for (int i = 0; i < 3; ++i) {
          attackPatternComposer
              .forAttackPattern(AttackPatternFixture.createDefaultAttackPattern())
              .persist();
        }
        em.flush();
        em.clear();

        Set<Domain> domains =
            domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().getSet();
        InjectorContractAddInput input = new InjectorContractAddInput();
        input.setId(injectorContractInternalId);
        input.setAttackPatternsExternalIds(
            attackPatternComposer.generatedItems.stream()
                .map(ap -> ap.getExternalId().toLowerCase())
                .toList());
        input.setInjectorId(injectorFixture.getWellKnownOaevImplantInjector().getId());
        input.setContent("{\"fields\":[]}");
        input.setDomains(
            domains.stream()
                .map(InjectorContractDomainDTO::fromDomain)
                .collect(Collectors.toSet()));

        String response =
            mvc.perform(
                    post(INJECTOR_CONTRACT_URL)
                        .header("X-Tenant-Ids", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(input))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertThatJson(response)
            .when(Option.IGNORING_ARRAY_ORDER)
            .whenIgnoringPaths("injector_contract_created_at", "injector_contract_updated_at")
            .when(Option.IGNORING_EXTRA_FIELDS)
            .isEqualTo(
                String.format(
                    """
{
  "convertedContent":null,"listened":true,"injector_contract_id":"%s",
  "injector_contract_external_id":null,
  "injector_contract_labels":null,"injector_contract_manual":false,
  "injector_contract_content":"{\\"fields\\":[]}",
  "injector_contract_custom":true,"injector_contract_needs_executor":false,
  "injector_contract_platforms":[],"injector_contract_payload":null,
  "injector_contract_injectors":["49229430-b5b5-431f-ba5b-f36f599b0144"],
  "injector_contract_injector_names":{"49229430-b5b5-431f-ba5b-f36f599b0144":"OpenAEV Implant"},
  "injector_contract_attack_patterns":[%s],"injector_contract_vulnerabilities":[],
  "injector_contract_atomic_testing":true,
  "injector_contract_import_available":false,"injector_contract_arch":null,
  "injector_contract_injector_type":"openaev_implant",
  "injector_contract_domains":[],
  "injector_contract_tags":[]
}
""",
                    injectorContractInternalId,
                    String.join(
                        ",",
                        attackPatternComposer.generatedItems.stream()
                            .map(ap -> String.format("\"" + ap.getId() + "\""))
                            .toList())));
      }

      @Test
      @DisplayName("With existing vulnerabilities, creating contract succeeds")
      void withExistingVulnerabilitiesCreateContractSucceeds() throws Exception {
        for (int i = 0; i < 3; ++i) {
          vulnerabilityComposer
              .forVulnerability(
                  VulnerabilityFixture.createVulnerabilityInput(
                      VulnerabilityFixture.getRandomExternalVulnerabilityId()))
              .persist();
        }
        em.flush();
        em.clear();
        Set<Domain> domains =
            domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().getSet();

        InjectorContractAddInput input = new InjectorContractAddInput();
        input.setId(injectorContractInternalId);
        input.setVulnerabilityIds(
            vulnerabilityComposer.generatedItems.stream().map(Vulnerability::getId).toList());
        input.setInjectorId(injectorFixture.getWellKnownOaevImplantInjector().getId());
        input.setDomains(
            domains.stream()
                .map(InjectorContractDomainDTO::fromDomain)
                .collect(Collectors.toSet()));
        input.setContent("{\"fields\":[]}");

        String response =
            mvc.perform(
                    post(INJECTOR_CONTRACT_URL)
                        .header("X-Tenant-Ids", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(input))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertThatJson(response)
            .when(Option.IGNORING_ARRAY_ORDER)
            .whenIgnoringPaths("injector_contract_created_at", "injector_contract_updated_at")
            .when(Option.IGNORING_EXTRA_FIELDS)
            .isEqualTo(
                String.format(
                    """
{
  "convertedContent":null,"listened":true,"injector_contract_id":"%s",
  "injector_contract_external_id":null,
  "injector_contract_labels":null,"injector_contract_manual":false,
  "injector_contract_content":"{\\"fields\\":[]}",
  "injector_contract_custom":true,"injector_contract_needs_executor":false,
  "injector_contract_platforms":[],"injector_contract_payload":null,
  "injector_contract_injectors":["49229430-b5b5-431f-ba5b-f36f599b0144"],
  "injector_contract_injector_names":{"49229430-b5b5-431f-ba5b-f36f599b0144":"OpenAEV Implant"},
  "injector_contract_attack_patterns":[],"injector_contract_vulnerabilities":[%s],
  "injector_contract_atomic_testing":true,
  "injector_contract_import_available":false,"injector_contract_arch":null,
  "injector_contract_injector_type":"openaev_implant",
  "injector_contract_domains":[],
  "injector_contract_tags":[]
}
""",
                    injectorContractInternalId,
                    String.join(
                        ",",
                        vulnerabilityComposer.generatedItems.stream()
                            .map(vuln -> String.format("\"" + vuln.getId() + "\""))
                            .toList())));
      }

      @Test
      @DisplayName("With existing vulnerabilities by external ID, creating contract succeeds")
      void withExistingVulnerabilitiesByExternalIdCreateContractSucceeds() throws Exception {
        for (int i = 0; i < 3; ++i) {
          vulnerabilityComposer
              .forVulnerability(
                  VulnerabilityFixture.createVulnerabilityInput(
                      VulnerabilityFixture.getRandomExternalVulnerabilityId()))
              .persist();
        }
        em.flush();
        em.clear();
        Set<Domain> domains =
            domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().getSet();

        InjectorContractAddInput input = new InjectorContractAddInput();
        input.setId(injectorContractInternalId);
        input.setVulnerabilityExternalIds(
            // force converting the ids to lower case; it must work in case-insensitive mode
            vulnerabilityComposer.generatedItems.stream()
                .map(vuln -> vuln.getExternalId().toLowerCase())
                .toList());
        input.setInjectorId(injectorFixture.getWellKnownOaevImplantInjector().getId());
        input.setDomains(
            domains.stream()
                .map(InjectorContractDomainDTO::fromDomain)
                .collect(Collectors.toSet()));
        input.setContent("{\"fields\":[]}");

        String response =
            mvc.perform(
                    post(INJECTOR_CONTRACT_URL)
                        .header("X-Tenant-Ids", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(input))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertThatJson(response)
            .whenIgnoringPaths("injector_contract_created_at", "injector_contract_updated_at")
            .when(Option.IGNORING_ARRAY_ORDER)
            .when(Option.IGNORING_EXTRA_FIELDS)
            .isEqualTo(
                String.format(
                    """
{
  "convertedContent":null,"listened":true,"injector_contract_id":"%s",
  "injector_contract_external_id":null,
  "injector_contract_labels":null,"injector_contract_manual":false,
  "injector_contract_content":"{\\"fields\\":[]}",
  "injector_contract_custom":true,"injector_contract_needs_executor":false,
  "injector_contract_platforms":[],"injector_contract_payload":null,
  "injector_contract_injectors":["49229430-b5b5-431f-ba5b-f36f599b0144"],
  "injector_contract_injector_names":{"49229430-b5b5-431f-ba5b-f36f599b0144":"OpenAEV Implant"},
  "injector_contract_attack_patterns":[],"injector_contract_vulnerabilities":[%s],
  "injector_contract_atomic_testing":true,
  "injector_contract_import_available":false,"injector_contract_arch":null,
  "injector_contract_injector_type":"openaev_implant",
  "injector_contract_domains":[],
  "injector_contract_tags":[]
}
""",
                    injectorContractInternalId,
                    String.join(
                        ",",
                        vulnerabilityComposer.generatedItems.stream()
                            .map(vuln -> String.format("\"" + vuln.getId() + "\""))
                            .toList())));
      }

      @Test
      @DisplayName("Fetching by internal ID fails with NOT FOUND")
      void fetchByInternalIdFailsWithNotFound() throws Exception {
        mvc.perform(
                get(INJECTOR_CONTRACT_URL + "/" + injectorContractInternalId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().isNotFound());
      }

      @Test
      @DisplayName("Updating attack pattern mappings fails with NOT FOUND")
      void updatingAttackPatternMappingsFailsWithNotFound() throws Exception {
        for (int i = 0; i < 3; ++i) {
          attackPatternComposer
              .forAttackPattern(AttackPatternFixture.createDefaultAttackPattern())
              .persist();
        }
        em.flush();
        em.clear();

        InjectorContractUpdateMappingInput input = new InjectorContractUpdateMappingInput();
        input.setAttackPatternsIds(
            attackPatternComposer.generatedItems.stream().map(AttackPattern::getId).toList());

        mvc.perform(
                put(INJECTOR_CONTRACT_URL + "/" + injectorContractInternalId + "/mapping")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(input))
                    .with(csrf()))
            .andExpect(status().isNotFound());
      }

      @Test
      @DisplayName("Deleting contract fails with NOT FOUND")
      void deleteContractFailsWithNotFound() throws Exception {
        mvc.perform(
                delete(INJECTOR_CONTRACT_URL + "/" + injectorContractInternalId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().isNotFound());
      }

      @Test
      @DisplayName("Updating contract fails with NOT FOUND")
      void updateContractFailsWithNotFound() throws Exception {
        InjectorContractUpdateInput input = new InjectorContractUpdateInput();
        Set<Domain> domains =
            domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().getSet();
        input.setDomains(
            domains.stream()
                .map(InjectorContractDomainDTO::fromDomain)
                .collect(Collectors.toSet()));
        input.setContent("{\"fields\":[], \"arbitrary_field\": \"test\"}");

        mvc.perform(
                put(INJECTOR_CONTRACT_URL + "/" + injectorContractInternalId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(input))
                    .with(csrf()))
            .andExpect(status().isNotFound());
      }
    }
  }

  @Nested
  @DisplayName("With external ID")
  class WithExternalId {

    private final String externalId = "contract external id";

    @Test
    @DisplayName("When external ID is empty, fetching by External ID fails with NOT FOUND")
    void whenExternalIdIsNull_FetchingByExternalIdFailsWithBadRequest() throws Exception {
      mvc.perform(
              get(INJECTOR_CONTRACT_URL + "//")
                  .contentType(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isNotFound());
    }

    @Nested
    @DisplayName("When injector contract already exists")
    class WhenInjectorContractAlreadyExists {

      private void createStaticInjectorContract() {
        injectorContractComposer
            .forInjectorContract(
                InjectorContractFixture.createDefaultInjectorContractWithExternalId(externalId))
            .withInjector(injectorFixture.getWellKnownOaevImplantInjector())
            .persist();
        em.flush();
        em.clear();
      }

      @BeforeEach
      void beforeEach() {
        createStaticInjectorContract();
      }

      @Test
      @DisplayName("Creating contract with same external ID conflicts in the database")
      void createContractFailsWithConflict() {
        assertThatThrownBy(this::createStaticInjectorContract)
            .hasCauseInstanceOf(BatchUpdateException.class)
            .cause()
            .hasMessageContaining(EXTERNAL_ID_INDEX);
      }

      @Test
      @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
      @DisplayName("Updating attack pattern mappings succeeds")
      void updatingAttackPatternMappingsSucceeds() throws Exception {
        for (int i = 0; i < 3; ++i) {
          attackPatternComposer
              .forAttackPattern(AttackPatternFixture.createDefaultAttackPattern())
              .persist();
        }
        em.flush();
        em.clear();

        InjectorContractUpdateMappingInput input = new InjectorContractUpdateMappingInput();
        input.setAttackPatternsIds(
            attackPatternComposer.generatedItems.stream().map(AttackPattern::getId).toList());

        mvc.perform(
                put(INJECTOR_CONTRACT_URL + "/" + externalId + "/mapping")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(input))
                    .with(csrf()))
            .andExpect(status().isOk());
      }

      @Test
      @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
      @DisplayName(
          "Updating attack pattern mappings with non-existing attack patterns fail with NOT FOUND")
      void updatingAttackPatternMappingsWithNonExistingAttackPatternsFailWithNotFound()
          throws Exception {
        InjectorContractUpdateMappingInput input = new InjectorContractUpdateMappingInput();
        input.setAttackPatternsIds(List.of(UUID.randomUUID().toString()));

        mvc.perform(
                put(INJECTOR_CONTRACT_URL + "/" + externalId + "/mapping")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(input))
                    .with(csrf()))
            .andExpect(status().isNotFound());
      }

      @Test
      @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
      @DisplayName("Fetching by External ID succeeds")
      void fetchByExternalIdSucceeds() throws Exception {
        InjectorContract ic = injectorContractComposer.generatedItems.getFirst();
        String body =
            mvc.perform(
                    get(INJECTOR_CONTRACT_URL + "/" + externalId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .with(csrf()))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertThatJson(body)
            .whenIgnoringPaths("injector_contract_created_at", "injector_contract_updated_at")
            .when(Option.IGNORING_EXTRA_FIELDS)
            .isEqualTo(mapper.writeValueAsString(ic));
      }

      @Nested
      @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
      @DisplayName("When deleting an injector contract")
      class WhenDeletingAnInjectorContract {

        @Test
        @DisplayName("Deleting a non custom contract fails")
        void deleteNonCustomContractFails() throws Exception {
          mvc.perform(
                  delete(INJECTOR_CONTRACT_URL + "/" + externalId)
                      .contentType(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isBadRequest());
        }

        @Test
        @DisplayName("Deleting custom contract succeeds")
        void deleteCustomContractSucceeds() throws Exception {
          String customContractExternalId = "custom contract external id";

          InjectorContract ic =
              InjectorContractFixture.createDefaultInjectorContractWithExternalId(
                  customContractExternalId);
          ic.setCustom(true);
          InjectorContract customContract =
              injectorContractComposer
                  .forInjectorContract(ic)
                  .withInjector(injectorFixture.getWellKnownOaevImplantInjector())
                  .persist()
                  .get();
          em.flush();
          em.clear();

          mvc.perform(
                  delete(INJECTOR_CONTRACT_URL + "/" + customContract.getExternalId())
                      .contentType(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isOk());
        }
      }

      @Test
      @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
      @DisplayName("Updating contract succeeds")
      void updateContractSucceeds() throws Exception {
        VulnerabilityComposer.Composer vulnWrapper =
            vulnerabilityComposer
                .forVulnerability(
                    VulnerabilityFixture.createVulnerabilityInput(
                        VulnerabilityFixture.getRandomExternalVulnerabilityId()))
                .persist();
        AttackPatternComposer.Composer attackPatternWrapper =
            attackPatternComposer
                .forAttackPattern(AttackPatternFixture.createDefaultAttackPattern())
                .persist();
        em.flush();
        Set<Domain> domains =
            domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().getSet();

        InjectorContractUpdateInput input = new InjectorContractUpdateInput();
        input.setContent("{\"fields\":[], \"arbitrary_field\": \"test\"}");
        input.setVulnerabilityIds(List.of(vulnWrapper.get().getId()));
        input.setAttackPatternsIds(List.of(attackPatternWrapper.get().getId()));
        input.setDomains(
            domains.stream()
                .map(InjectorContractDomainDTO::fromDomain)
                .collect(Collectors.toSet()));

        String response =
            mvc.perform(
                    put(INJECTOR_CONTRACT_URL + "/" + externalId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(input))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertThatJson(response)
            .node("injector_contract_attack_patterns")
            .isEqualTo(mapper.writeValueAsString(List.of(attackPatternWrapper.get().getId())));
        assertThatJson(response)
            .node("injector_contract_vulnerabilities")
            .isEqualTo(mapper.writeValueAsString(List.of(vulnWrapper.get().getId())));
      }
    }

    @Nested
    @DisplayName("When injector contract does not already exists")
    class WhenInjectorContractDoesNotAlreadyExists {

      private String tenantId;

      @BeforeEach
      void grantCurrentUserATenant() {
        // Grant capabilities on the ambient default tenant rather than creating a new one: tenant
        // creation also runs the onboarding chain (built-in injector/connector registration),
        // which would seed a second row for the well-known injector ID this test relies on being
        // unique.
        tenantId = Tenant.DEFAULT_TENANT_UUID;
        tenantHelper.grantCapabilitiesInTenant(tenantId, Set.of(Capability.MANAGE_TENANT_SETTINGS));
      }

      @Test
      @DisplayName("Creating contract succeeds from injector payload type")
      void createContractSucceedsFromInjectorPayloadType() throws Exception {
        Set<Domain> domains =
            domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().getSet();
        String newId = UUID.randomUUID().toString();
        InjectorContractAddInput input = new InjectorContractAddInput();
        input.setId(newId);
        input.setExternalId(externalId);
        input.setDomains(
            domains.stream()
                .map(InjectorContractDomainDTO::fromDomain)
                .collect(Collectors.toSet()));
        input.setInjectorId(injectorFixture.getWellKnownOaevImplantInjector().getId());
        input.setContent("{\"fields\":[]}");

        String response =
            mvc.perform(
                    post(INJECTOR_CONTRACT_URL)
                        .header("X-Tenant-Ids", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(input))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertThatJson(response)
            .whenIgnoringPaths("injector_contract_created_at", "injector_contract_updated_at")
            .when(Option.IGNORING_EXTRA_FIELDS)
            .isEqualTo(
                String.format(
                    """
{
  "convertedContent":null,"listened":true,"injector_contract_id":"%s",
  "injector_contract_external_id":"contract external id",
  "injector_contract_labels":null,"injector_contract_manual":false,
  "injector_contract_content":"{\\"fields\\":[]}",
  "injector_contract_custom":true,"injector_contract_needs_executor":false,
  "injector_contract_platforms":[],"injector_contract_payload":null,
  "injector_contract_injectors":["49229430-b5b5-431f-ba5b-f36f599b0144"],
  "injector_contract_injector_names":{"49229430-b5b5-431f-ba5b-f36f599b0144":"OpenAEV Implant"},
  "injector_contract_attack_patterns":[],"injector_contract_vulnerabilities":[],
  "injector_contract_atomic_testing":true,
  "injector_contract_import_available":false,"injector_contract_arch":null,
  "injector_contract_injector_type":"openaev_implant",
  "injector_contract_domains":[],
  "injector_contract_tags":[]
}""",
                    newId));
      }

      @Test
      @DisplayName("Creating contract succeeds")
      void createContractSucceeds() throws Exception {
        Domain domain = DomainFixture.getRandomDomain();
        Set<Domain> domains = domainComposer.forDomain(domain).persist().getSet();
        String newId = UUID.randomUUID().toString();
        InjectorContractAddInput input = new InjectorContractAddInput();
        input.setId(newId);
        input.setExternalId(externalId);
        input.setDomains(
            domains.stream()
                .map(InjectorContractDomainDTO::fromDomain)
                .collect(Collectors.toSet()));
        input.setInjectorId(injectorFixture.getWellKnownEmailInjector(false).getId());
        input.setContent("{\"fields\":[]}");

        String response =
            mvc.perform(
                    post(INJECTOR_CONTRACT_URL)
                        .header("X-Tenant-Ids", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(input))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertThatJson(response)
            .whenIgnoringPaths("injector_contract_created_at", "injector_contract_updated_at")
            .when(Option.IGNORING_EXTRA_FIELDS)
            .isEqualTo(
                String.format(
                    """
{
  "convertedContent":null,"listened":true,"injector_contract_id":"%s",
  "injector_contract_external_id":"contract external id",
  "injector_contract_labels":null,"injector_contract_manual":false,
  "injector_contract_content":"{\\"fields\\":[]}",
  "injector_contract_custom":true,"injector_contract_needs_executor":false,
  "injector_contract_platforms":[],"injector_contract_payload":null,
  "injector_contract_injectors":["41b4dd55-5bd1-4614-98cd-9e3770753306"],
  "injector_contract_injector_names":{"41b4dd55-5bd1-4614-98cd-9e3770753306":"Email"},
  "injector_contract_attack_patterns":[],"injector_contract_vulnerabilities":[],
  "injector_contract_atomic_testing":true,
  "injector_contract_import_available":false,"injector_contract_arch":null,
  "injector_contract_injector_type":"openaev_email",
  "injector_contract_domains":["%s"],
  "injector_contract_tags": []
}""",
                    newId, domain.getId()));
      }

      @Test
      @DisplayName("Fetching by External ID fails with NOT FOUND")
      void fetchByExternalIdFailsWithNotFound() throws Exception {
        mvc.perform(
                get(INJECTOR_CONTRACT_URL + "/" + externalId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().isNotFound());
      }

      @Test
      @DisplayName("Updating attack pattern mappings fails with NOT FOUND")
      void updatingAttackPatternMappingsFailsWithNotFound() throws Exception {
        for (int i = 0; i < 3; ++i) {
          attackPatternComposer
              .forAttackPattern(AttackPatternFixture.createDefaultAttackPattern())
              .persist();
        }
        em.flush();
        em.clear();

        InjectorContractUpdateMappingInput input = new InjectorContractUpdateMappingInput();
        input.setAttackPatternsIds(
            attackPatternComposer.generatedItems.stream().map(AttackPattern::getId).toList());

        mvc.perform(
                put(INJECTOR_CONTRACT_URL + "/" + externalId + "/mapping")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(input))
                    .with(csrf()))
            .andExpect(status().isNotFound());
      }

      @Test
      @DisplayName("Deleting contract fails with NOT FOUND")
      void deleteContractFailsWithNotFound() throws Exception {
        mvc.perform(
                delete(INJECTOR_CONTRACT_URL + "/" + externalId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().isNotFound());
      }

      @Test
      @DisplayName("Updating contract fails with NOT FOUND")
      void updateContractFailsWithNotFound() throws Exception {
        Set<Domain> domains =
            domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().getSet();
        InjectorContractUpdateInput input = new InjectorContractUpdateInput();
        input.setDomains(
            domains.stream()
                .map(InjectorContractDomainDTO::fromDomain)
                .collect(Collectors.toSet()));
        input.setContent("{\"fields\":[], \"arbitrary_field\": \"test\"}");

        mvc.perform(
                put(INJECTOR_CONTRACT_URL + "/" + externalId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(input))
                    .with(csrf()))
            .andExpect(status().isNotFound());
      }
    }
  }

  @Nested
  @DisplayName("Injector Contract search tests")
  class InjectorContractSearchTests {

    private void createStaticInjectorContract() {
      injectorContractComposer
          .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
          .withInjector(injectorFixture.getWellKnownOaevImplantInjector())
          .persist();
      em.flush();
      em.clear();
    }

    @BeforeEach
    void setUp() {
      for (int i = 0; i < 3; ++i) {
        createStaticInjectorContract();
      }
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("With classic SearchPaginationInput, search returns expected items")
    void WithClassicSearchPaginationInput() throws Exception {
      SearchPaginationInput input =
          PaginationFixture.simpleSearchWithAndOperator(
              "injector_contract_injectors",
              injectorFixture.getWellKnownOaevImplantInjector().getId(),
              Filters.FilterOperator.contains);

      String response =
          mvc.perform(
                  post(INJECTOR_CONTRACT_URL + "/search")
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(mapper.writeValueAsString(input))
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      assertThatJson(response)
          .whenIgnoringPaths("content[*].injector_contract_updated_at")
          .when(Option.IGNORING_ARRAY_ORDER)
          .node("content")
          .isArray()
          .isEqualTo(
              mapper.writeValueAsString(
                  injectorContractComposer.generatedItems.stream()
                      .map(InjectorContractFullOutput::fromInjectorContract)));
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName(
        "With SearchPaginationWithSerialisationOptionsInput and ignore content option is set,"
            + " search returns expected items with no content")
    void WithSearchPaginationWithSerialisationOptionsInput() throws Exception {
      InjectorContractSearchPaginationInput input =
          PaginationFixture.optionedSearchWithAndOperator(
              "injector_contract_injectors",
              injectorFixture.getWellKnownOaevImplantInjector().getId(),
              Filters.FilterOperator.contains);
      input.setIncludeFullDetails(false);

      String response =
          mvc.perform(
                  post(INJECTOR_CONTRACT_URL + "/search")
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(mapper.writeValueAsString(input))
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      assertThatJson(response)
          .whenIgnoringPaths("content[*].injector_contract_updated_at")
          .when(Option.IGNORING_ARRAY_ORDER)
          .node("content")
          .isArray()
          .isEqualTo(
              mapper.writeValueAsString(
                  injectorContractComposer.generatedItems.stream()
                      .map(InjectorContractBaseOutput::fromInjectorContract)));
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("Free-text search must not match the raw contract content JSON")
    void withTextSearch_should_notMatchRawContractContentJson() throws Exception {
      // Every real contract content embeds the built-in variable definitions ("user.email",
      // "Email of the user", ...). If the content JSON leaks into free-text search, a term like
      // "mail" matches EVERY contract instead of the email-related ones.
      InjectorContract emailContract =
          InjectorContractFixture.createInjectorContract(
              Map.of("en", "Send an email with attachments"), "{\"fields\": []}");
      InjectorContract noiseContract =
          InjectorContractFixture.createInjectorContract(
              Map.of("en", "Nmap TCP scan"),
              "{\"fields\": [], \"variables\": [{\"key\": \"user.email\","
                  + " \"label\": \"Email of the user\"}]}");
      injectorContractComposer
          .forInjectorContract(emailContract)
          .withInjector(injectorFixture.getWellKnownOaevImplantInjector())
          .persist();
      injectorContractComposer
          .forInjectorContract(noiseContract)
          .withInjector(injectorFixture.getWellKnownOaevImplantInjector())
          .persist();
      em.flush();
      em.clear();

      String response =
          mvc.perform(
                  post(INJECTOR_CONTRACT_URL + "/search")
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(
                          mapper.writeValueAsString(PaginationFixture.simpleTextSearch("mail")))
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      List<String> returnedIds = new ArrayList<>();
      mapper
          .readTree(response)
          .get("content")
          .forEach(node -> returnedIds.add(node.get("injector_contract_id").asText()));
      assertThat(returnedIds).contains(emailContract.getId());
      assertThat(returnedIds).doesNotContain(noiseContract.getId());
    }

    @Nested
    @DisplayName("Providing filter (injector_contract_providing)")
    class ProvidingFilter {

      private static final String TOKEN = "providingfilterprobe";

      private InjectorContract nativePortContract;
      private InjectorContract payloadPortContract;
      private InjectorContract nativeReportContract;

      @BeforeEach
      void seed() throws Exception {
        // A contract without payload declaring its outputs in its content, as a native injector
        // (a network scanner) registers it.
        nativePortContract =
            InjectorContractFixture.createInjectorContract(
                Map.of("en", TOKEN + " native scan"),
                "{\"fields\": [], \"outputs\": [{\"type\": \"portscan\", \"field\": \"scan_results\","
                    + " \"isMultiple\": true}, {\"type\": \"port\", \"field\": \"ports\","
                    + " \"isMultiple\": true}]}");
        injectorContractComposer
            .forInjectorContract(nativePortContract)
            .withInjector(injectorFixture.getWellKnownOaevImplantInjector())
            .persist();

        // A payload-based contract whose output parser produces ports.
        Payload command = PayloadFixture.createDefaultCommand();
        command.setOutputParsers(
            Set.of(
                OutputParserFixture.getOutputParser(
                    Set.of(
                        OutputParserFixture.getContractOutputElement(
                            ContractOutputType.Port,
                            "(\\d+)",
                            Set.of(OutputParserFixture.getDefaultRegexGroup()),
                            false)))));
        payloadPortContract =
            InjectorContractFixture.createInjectorContract(
                Map.of("en", TOKEN + " payload scan"), "{\"fields\": []}");
        injectorContractComposer
            .forInjectorContract(payloadPortContract)
            .withInjector(injectorFixture.getWellKnownOaevImplantInjector())
            .withPayload(payloadComposer.forPayload(command))
            .persist();

        // A contract without payload whose content mentions ports, but declares no output.
        nativeReportContract =
            InjectorContractFixture.createInjectorContract(
                Map.of("en", TOKEN + " native report"),
                "{\"fields\": [], \"description\": \"export an open port report, import"
                    + " port lists\"}");
        injectorContractComposer
            .forInjectorContract(nativeReportContract)
            .withInjector(injectorFixture.getWellKnownOaevImplantInjector())
            .persist();
        em.flush();
        em.clear();
      }

      private SearchPaginationInput providingSearch(
          Filters.FilterOperator operator, List<String> values) {
        Filters.Filter filter = new Filters.Filter();
        filter.setKey("injector_contract_providing");
        filter.setMode(Filters.FilterMode.or);
        filter.setOperator(operator);
        filter.setValues(new ArrayList<>(values));
        Filters.FilterGroup filterGroup = new Filters.FilterGroup();
        filterGroup.setMode(Filters.FilterMode.and);
        filterGroup.setFilters(new ArrayList<>(List.of(filter)));
        return PaginationFixture.getDefault()
            .size(100)
            .textSearch(TOKEN)
            .filterGroup(filterGroup)
            .build();
      }

      private List<String> searchIds(SearchPaginationInput input) throws Exception {
        String response =
            mvc.perform(
                    post(INJECTOR_CONTRACT_URL + "/search")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(input))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        List<String> ids = new ArrayList<>();
        mapper
            .readTree(response)
            .get("content")
            .forEach(node -> ids.add(node.get("injector_contract_id").asText()));
        return ids;
      }

      @Test
      @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
      @DisplayName("eq matches native contracts by their declared outputs and payload contracts")
      void eq_should_matchNativeAndPayloadContracts() throws Exception {
        List<String> ids =
            searchIds(providingSearch(Filters.FilterOperator.eq, List.of("port", "portscan")));

        assertThat(ids).contains(nativePortContract.getId(), payloadPortContract.getId());
        assertThat(ids).doesNotContain(nativeReportContract.getId());
      }

      @Test
      @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
      @DisplayName("eq port does not match a native contract that only mentions the word port")
      void eqPort_should_notMatchContentMentioningPort() throws Exception {
        List<String> ids = searchIds(providingSearch(Filters.FilterOperator.eq, List.of("port")));

        assertThat(ids).contains(nativePortContract.getId(), payloadPortContract.getId());
        assertThat(ids).doesNotContain(nativeReportContract.getId());
      }

      @Test
      @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
      @DisplayName("not_eq port excludes every contract providing ports")
      void notEq_should_excludeProvidingContracts() throws Exception {
        List<String> ids =
            searchIds(providingSearch(Filters.FilterOperator.not_eq, List.of("port")));

        assertThat(ids).contains(nativeReportContract.getId());
        assertThat(ids).doesNotContain(nativePortContract.getId(), payloadPortContract.getId());
      }

      @Test
      @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
      @DisplayName("not_empty and empty split contracts on whether they provide any output")
      void emptyAndNotEmpty_should_splitOnAnyOutput() throws Exception {
        List<String> provides =
            searchIds(providingSearch(Filters.FilterOperator.not_empty, List.of()));
        List<String> providesNothing =
            searchIds(providingSearch(Filters.FilterOperator.empty, List.of()));

        assertThat(provides).contains(nativePortContract.getId(), payloadPortContract.getId());
        assertThat(provides).doesNotContain(nativeReportContract.getId());
        assertThat(providesNothing).contains(nativeReportContract.getId());
        assertThat(providesNothing)
            .doesNotContain(nativePortContract.getId(), payloadPortContract.getId());
      }

      @Test
      @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
      @DisplayName("facet counts accept the providing filter")
      void facetCounts_should_acceptProvidingFilter() throws Exception {
        mvc.perform(
                post(INJECTOR_CONTRACT_URL + "/facet-counts")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        mapper.writeValueAsString(
                            providingSearch(Filters.FilterOperator.eq, List.of("port"))))
                    .with(csrf()))
            .andExpect(status().isOk());
      }
    }
  }

  @Nested
  @DisplayName("Injector Contract search tests with different user types for RBAC")
  class InjectorContractSearchTestsForDifferentUsers {

    // Enum for user types to make parameterized tests cleaner
    enum UserType {
      NO_GROUPS,
      ADMIN,
      WITH_BYPASS,
      WITH_ACCESS_THREAT_ARSENALS,
    }

    public UserComposer.Composer createTestUser(UserType userType, List<String> resourceIds) {
      return userTestHelper.createTestUser(
          UserTestHelper.UserType.valueOf(userType.name()), resourceIds);
    }

    /**
     * Persists the test user and makes it a member of the default tenant, the tenant the static
     * injector contracts below are created in: injectors_contracts is tenant-active, so a user with
     * no tenant membership resolves no scope and sees nothing regardless of RBAC.
     */
    private User createAndPersistTestUser(UserType userType, List<String> resourceIds) {
      User testUser = createTestUser(userType, resourceIds).persist().get();
      tenantHelper.attachUserToTenant(testUser.getId(), Tenant.DEFAULT_TENANT_UUID);
      return testUser;
    }

    private int preExistingContractsCount;
    private List<InjectorContract> injectorContractsCreated = new ArrayList<>();

    private void createStaticInjectorContract(boolean addPayload) {
      InjectorContractComposer.Composer icComposer =
          injectorContractComposer
              .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
              .withDomain(domainComposer.forDomain(DomainFixture.getRandomDomain()).persist())
              .withInjector(injectorFixture.getWellKnownOaevImplantInjector());
      if (addPayload) {
        icComposer.withPayload(payloadComposer.forPayload(PayloadFixture.createDefaultCommand()));
      }
      InjectorContract ic = icComposer.persist().get();
      injectorContractsCreated.add(ic);
      em.flush();
      em.clear();
    }

    @BeforeEach
    void setUp() {
      injectorContractsCreated.clear();
      preExistingContractsCount = (int) injectorContractRepository.count();
      for (int i = 0; i < 3; ++i) {
        createStaticInjectorContract(i == 0);
      }
    }

    // Method source for parameterized tests
    private static Stream<Arguments> userTestCases() {
      return Stream.of(
          Arguments.of(
              "User with no groups",
              UserType.NO_GROUPS,
              0, // number of granted threat Arsenal action
              false // shouldSeeAllContracts
              ),
          Arguments.of(
              "Admin user",
              UserType.ADMIN,
              0, // number of granted threat Arsenal action
              true // Admin sees all
              ),
          Arguments.of(
              "User with BYPASS capability",
              UserType.WITH_BYPASS,
              0, // number of granted threat Arsenal action
              true // BYPASS users should see all
              ),
          Arguments.of(
              "User with ACCESS_THREAT_ARSENALS capability",
              UserType.WITH_ACCESS_THREAT_ARSENALS,
              0, // number of granted threat Arsenal action
              true // ACCESS_THREAT_ARSENALS users should see all actions
              ),
          Arguments.of(
              "User with OBSERVER grant on threat arsenal",
              UserType.NO_GROUPS,
              2, // number of granted threat Arsenal action
              false // users should see granted actions only
              ));
    }

    @ParameterizedTest(name = "{index} - {0}")
    @MethodSource("userTestCases")
    @DisplayName("GET /injector-contracts - Test access control for different user types")
    void testGetInjectContracts(
        String testCase, UserType userType, int grantedActionNumber, boolean shouldSeeAllContracts)
        throws Exception {

      List<String> grantedResourceIds = new ArrayList<>();
      for (int i = 0; i < grantedActionNumber; i++) {
        grantedResourceIds.add(injectorContractsCreated.get(i).getId());
      }
      // Create test user based on type
      User testUser = createAndPersistTestUser(userType, grantedResourceIds);
      Authentication auth = buildAuthenticationToken(testUser);

      // Perform the request with the test user context
      ResultActions result =
          mvc.perform(
                  get(INJECTOR_CONTRACT_URL)
                      .with(authentication(auth))
                      .contentType(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andDo(print())
              .andExpect(status().is(HttpStatus.OK.value()));

      // Verify the response based on user permissions
      if (shouldSeeAllContracts) {
        // Admin, BYPASS, ACCESS_THREAT_ARSENALS users see everything
        result.andExpect(jsonPath("$", hasSize(equalTo(preExistingContractsCount + 3))));
      } else {
        // User with no groups only sees contracts granted
        result.andExpect(jsonPath("$", hasSize(equalTo(grantedActionNumber))));
      }
    }

    @ParameterizedTest(name = "{index} - {0}")
    @MethodSource("userTestCases")
    @DisplayName(
        "POST /injector-contracts/search without full details - Test search access control for"
            + " different user types")
    void testSearchInjectorContracts(
        String testCase, UserType userType, int grantedActionNumber, boolean shouldSeeAllContracts)
        throws Exception {

      List<String> grantedResourceIds = new ArrayList<>();
      for (int i = 0; i < grantedActionNumber; i++) {
        grantedResourceIds.add(injectorContractsCreated.get(i).getId());
      }

      // Create test user based on type
      User testUser = createAndPersistTestUser(userType, grantedResourceIds);

      Authentication auth = buildAuthenticationToken(testUser);

      // Create search input
      InjectorContractSearchPaginationInput searchPaginationInput = PaginationFixture.getOptioned();
      searchPaginationInput.setIncludeFullDetails(false);

      ResultActions result =
          mvc.perform(
                  post(INJECTOR_CONTRACT_URL + "/search")
                      .with(authentication(auth))
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(searchPaginationInput))
                      .with(csrf()))
              .andExpect(status().is(HttpStatus.OK.value()));

      // Verify pagination response
      result.andExpect(jsonPath("$.totalElements").exists());
      result.andExpect(jsonPath("$.content").isArray());

      if (shouldSeeAllContracts) {
        // Should see at least contracts without payload
        result.andExpect(jsonPath("$.totalElements", equalTo(preExistingContractsCount + 3)));
      } else {
        // Should only see contracts without payload
        result.andExpect(
            jsonPath("$.totalElements", equalTo(preExistingContractsCount + grantedActionNumber)));
      }
    }

    //
    @ParameterizedTest(name = "{index} - {0}")
    @MethodSource("userTestCases")
    @DisplayName(
        "POST /injector-contracts/search with full details - Test search access control for"
            + " different user types")
    void testSearchInjectorContractsWithFullDetails(
        String testCase, UserType userType, int grantedActionNumber, boolean shouldSeeAllContracts)
        throws Exception {

      List<String> grantedResourceIds = new ArrayList<>();
      for (int i = 0; i < grantedActionNumber; i++) {
        grantedResourceIds.add(injectorContractsCreated.get(i).getId());
      }

      // Create test user based on type
      User testUser = createAndPersistTestUser(userType, grantedResourceIds);

      Authentication auth = buildAuthenticationToken(testUser);

      // Create search input
      InjectorContractSearchPaginationInput searchPaginationInput = PaginationFixture.getOptioned();
      searchPaginationInput.setIncludeFullDetails(true);

      ResultActions result =
          mvc.perform(
                  post(INJECTOR_CONTRACT_URL + "/search")
                      .with(authentication(auth))
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(searchPaginationInput))
                      .with(csrf()))
              .andExpect(status().is(HttpStatus.OK.value()));

      // Verify pagination response with full details
      result.andExpect(jsonPath("$.totalElements").exists());
      result.andExpect(jsonPath("$.content").isArray());

      // When full details are requested, verify additional fields are present
      if ((shouldSeeAllContracts || grantedActionNumber > 0)
          && result.andReturn().getResponse().getContentAsString().contains("content")) {
        result.andExpect(jsonPath("$.content[0].injector_contract_content").exists());
      }

      if (shouldSeeAllContracts) {
        result.andExpect(jsonPath("$.totalElements", equalTo(preExistingContractsCount + 3)));
      } else {
        // Should only see contracts without payload
        result.andExpect(
            jsonPath("$.totalElements", equalTo(preExistingContractsCount + grantedActionNumber)));
      }
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName(
        "A contract with one attack pattern and several tags returns that attack pattern only once")
    void searchDoesNotDuplicateAttackPatternsWhenContractHasSeveralTags() throws Exception {
      // buildCommonInjectorContractContext aggregates domains/attackPatterns/tags via parallel
      // LEFT JOINs under a single GROUP BY that covers none of them; more than one tag on the
      // contract used to fan out the cartesian product and duplicate the single attack pattern.
      AttackPatternComposer.Composer attackPatternWrapper =
          attackPatternComposer
              .forAttackPattern(AttackPatternFixture.createDefaultAttackPattern())
              .persist();
      InjectorContract taggedContract =
          injectorContractComposer
              .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
              .withInjector(injectorFixture.getWellKnownOaevImplantInjector())
              .withAttackPattern(attackPatternWrapper)
              .withTag(tagComposer.forTag(TagFixture.getTagWithText("tag-one")).persist())
              .withTag(tagComposer.forTag(TagFixture.getTagWithText("tag-two")).persist())
              .persist()
              .get();
      em.flush();
      em.clear();

      InjectorContractSearchPaginationInput searchInput =
          new InjectorContractSearchPaginationInput();
      searchInput.setIncludeFullDetails(true);
      searchInput.setInjectorContractIdsToProcess(List.of(taggedContract.getId()));

      String response =
          mvc.perform(
                  post(INJECTOR_CONTRACT_URL + "/search")
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(mapper.writeValueAsString(searchInput))
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      assertThatJson(response)
          .node("content[0].injector_contract_attack_patterns")
          .isArray()
          .isEqualTo(mapper.writeValueAsString(List.of(attackPatternWrapper.get().getId())));
    }
  }

  @Nested
  @DisplayName("When contracts are linked to security domains")
  class WhenContractsAreLinkedToDomains {
    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("It should aggregate counts correctly by domain category")
    void getDomainCountsReturnAggregation() throws Exception {
      domainRepository.deleteAll();
      em.flush();

      Set<Domain> endpointDomain =
          domainComposer.forDomain(PresetDomain.getEndpoint()).persist().getSet();
      Set<Domain> cloudDomain =
          domainComposer.forDomain(PresetDomain.getCloud()).persist().getSet();

      Injector validInjector = injectorFixture.getWellKnownOaevImplantInjector();

      InjectorContract contract1 = InjectorContractFixture.createDefaultInjectorContract();
      contract1.setId(UUID.randomUUID().toString());

      contract1.setDomains(new HashSet<>(endpointDomain));

      injectorContractComposer.forInjectorContract(contract1).withInjector(validInjector).persist();

      InjectorContract contract2 = InjectorContractFixture.createDefaultInjectorContract();
      contract2.setId(UUID.randomUUID().toString());

      contract2.setDomains(new HashSet<>(endpointDomain));

      injectorContractComposer.forInjectorContract(contract2).withInjector(validInjector).persist();

      InjectorContract contract3 = InjectorContractFixture.createDefaultInjectorContract();
      contract3.setId(UUID.randomUUID().toString());

      contract3.setDomains(new HashSet<>(cloudDomain));

      injectorContractComposer.forInjectorContract(contract3).withInjector(validInjector).persist();

      InjectorContractSearchPaginationInput input = new InjectorContractSearchPaginationInput();

      String response =
          mvc.perform(
                  post(INJECTOR_CONTRACT_URL + "/domain-counts")
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input))
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      assertThatJson(response)
          .when(Option.IGNORING_EXTRA_ARRAY_ITEMS, Option.IGNORING_ARRAY_ORDER)
          .isEqualTo(
              String.format(
                  """
                  [
                    {
                      "domain": "%s",
                      "count": 2
                    },
                    {
                      "domain": "%s",
                      "count": 1
                    }
                  ]
                  """,
                  endpointDomain.iterator().next().getId(), cloudDomain.iterator().next().getId()));
    }
  }

  @Nested
  @DisplayName("Builtin contract registration (applyBuiltinContractData)")
  class BuiltinContractRegistration {

    private Contract buildSourceContract(String id, List<String> attackPatternExternalIds) {
      ContractConfig config =
          new ContractConfig(
              "test-type",
              Map.of(SupportedLanguage.en, "Test Injector"),
              "#000000",
              "#FFFFFF",
              null);
      Contract contract =
          Contract.executableContract(
              config,
              id,
              Map.of(SupportedLanguage.en, "Test Contract"),
              ContractDef.contractBuilder()
                  .mandatory(ContractText.textField("field1", "Field 1"))
                  .build(),
              List.of(Endpoint.PLATFORM_TYPE.Generic),
              false,
              Set.of());
      attackPatternExternalIds.forEach(contract::addAttackPattern);
      return contract;
    }

    @Test
    @DisplayName(
        "given source contract with attack pattern external IDs — should resolve and set attack"
            + " patterns from DB")
    void givenSourceWithAttackPatterns_shouldResolveAndSetAttackPatterns() {
      // -- ARRANGE --
      Injector injector = injectorFixture.getWellKnownOaevImplantInjector();

      AttackPattern ap1 =
          attackPatternComposer
              .forAttackPattern(
                  AttackPatternFixture.createAttackPatternsWithExternalId("T1566.001"))
              .persist()
              .get();
      AttackPattern ap2 =
          attackPatternComposer
              .forAttackPattern(
                  AttackPatternFixture.createAttackPatternsWithExternalId("T1059.001"))
              .persist()
              .get();
      em.flush();

      String contractId = UUID.randomUUID().toString();
      Contract source = buildSourceContract(contractId, List.of("T1566.001", "T1059.001"));

      // -- ACT --
      InjectorContract result =
          injectorContractService.createBuiltinInjectorContract(source, injector, true);

      // -- ASSERT --
      assertThat(result.getAttackPatterns())
          .extracting(AttackPattern::getExternalId)
          .containsExactlyInAnyOrder("T1566.001", "T1059.001");
    }

    @Test
    @DisplayName(
        "given ObjectMapper that fails to serialize — should throw IllegalStateException wrapping"
            + " cause")
    void givenSerializationFailure_shouldThrowIllegalStateException() throws Exception {
      // -- ARRANGE --
      Injector injector = injectorFixture.getWellKnownOaevImplantInjector();

      String contractId = UUID.randomUUID().toString();
      Contract source = buildSourceContract(contractId, List.of());

      // Temporarily replace the mapper in the service with a spy that throws
      ObjectMapper originalMapper =
          (ObjectMapper)
              org.springframework.test.util.ReflectionTestUtils.getField(
                  injectorContractService, "mapper");
      ObjectMapper spyMapper = org.mockito.Mockito.spy(originalMapper);
      org.mockito.Mockito.doThrow(
              new com.fasterxml.jackson.core.JsonProcessingException("Simulated failure") {})
          .when(spyMapper)
          .writeValueAsString(source);
      org.springframework.test.util.ReflectionTestUtils.setField(
          injectorContractService, "mapper", spyMapper);

      try {
        // -- ACT & ASSERT --
        assertThatThrownBy(
                () -> injectorContractService.createBuiltinInjectorContract(source, injector, true))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Failed to serialize contract content for: " + contractId)
            .hasCauseInstanceOf(com.fasterxml.jackson.core.JsonProcessingException.class);
      } finally {
        // Restore the original mapper
        org.springframework.test.util.ReflectionTestUtils.setField(
            injectorContractService, "mapper", originalMapper);
      }
    }
  }

  @Nested
  @DisplayName("Content of an action backed by a payload (#8410)")
  class PayloadBackedContent {

    private InjectorContract payloadBackedContract() {
      InjectorContract contract =
          injectorContractComposer
              .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
              .withInjector(injectorFixture.getWellKnownOaevImplantInjector())
              .withPayload(payloadComposer.forPayload(PayloadFixture.createDefaultCommand()))
              .persist()
              .get();
      em.flush();
      em.clear();
      return contract;
    }

    private InjectorContractUpdateInput updateWithContent(String content) {
      InjectorContractUpdateInput input = new InjectorContractUpdateInput();
      input.setContent(content);
      input.setDomains(Set.of());
      return input;
    }

    @Test
    @DisplayName("given_payloadBackedContract_should_refuseContentChange")
    void given_payloadBackedContract_should_refuseContentChange() throws Exception {
      // -- ARRANGE --
      InjectorContract contract = payloadBackedContract();
      String contentBefore =
          injectorContractRepository.findById(contract.getId()).orElseThrow().getContent();

      // -- ACT --
      mvc.perform(
              put(INJECTOR_CONTRACT_URL + "/" + contract.getId())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(
                      mapper.writeValueAsString(
                          updateWithContent("{\"fields\":[],\"changed\":true}")))
                  .with(csrf()))
          // -- ASSERT --
          .andExpect(status().isBadRequest());
      em.clear();
      assertThat(injectorContractRepository.findById(contract.getId()).orElseThrow().getContent())
          .isEqualTo(contentBefore);
    }

    @Test
    @DisplayName("given_payloadBackedContract_should_acceptUnchangedContent")
    void given_payloadBackedContract_should_acceptUnchangedContent() throws Exception {
      // -- ARRANGE --
      InjectorContract contract = payloadBackedContract();
      String content =
          injectorContractRepository.findById(contract.getId()).orElseThrow().getContent();

      // -- ACT & ASSERT --
      mvc.perform(
              put(INJECTOR_CONTRACT_URL + "/" + contract.getId())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(mapper.writeValueAsString(updateWithContent(content)))
                  .with(csrf()))
          .andExpect(status().isOk());
    }
  }
}
