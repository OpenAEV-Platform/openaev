package io.openaev.service.stix;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.Payload;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.SecurityCoverage;
import io.openaev.database.model.StixRefToExternalRef;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.ScenarioRepository;
import io.openaev.injectors.manual.ManualContract;
import io.openaev.utils.fixtures.AssetGroupFixture;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.PayloadFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.SecurityCoverageFixture;
import io.openaev.utils.fixtures.TagFixture;
import io.openaev.utils.fixtures.TagRuleFixture;
import io.openaev.utils.fixtures.composers.AssetGroupComposer;
import io.openaev.utils.fixtures.composers.AttackPatternComposer;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.InjectorContractComposer;
import io.openaev.utils.fixtures.composers.PayloadComposer;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.fixtures.composers.TagComposer;
import io.openaev.utils.fixtures.composers.TagRuleComposer;
import io.openaev.utils.fixtures.files.AttackPatternFixture;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("SecurityCoverageInjectService does not duplicate the injects a scenario already has")
class SecurityCoverageInjectServiceNoDuplicateInjectsTest extends IntegrationTest {

  private static final String ATTACK_PATTERN_COVERED_ON_WINDOWS = "T1001";
  private static final String ATTACK_PATTERN_ADDED_LATER = "T1003";

  @Autowired private SecurityCoverageInjectService securityCoverageInjectService;
  @Autowired private ScenarioRepository scenarioRepository;
  @Autowired private InjectRepository injectRepository;

  @Autowired private AttackPatternComposer attackPatternComposer;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private PayloadComposer payloadComposer;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private AssetGroupComposer assetGroupComposer;
  @Autowired private TagComposer tagComposer;
  @Autowired private TagRuleComposer tagRuleComposer;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private InjectorContractFixture injectorContractFixture;

  private InjectorContract windowsContractOfFirstAttackPattern;
  private InjectorContract windowsContractOfSecondAttackPattern;
  private InjectorContract linuxContractOfSecondAttackPattern;
  private Scenario scenario;

  @BeforeEach
  void setUp() {
    attackPatternComposer.reset();
    injectorContractComposer.reset();
    payloadComposer.reset();
    endpointComposer.reset();
    assetGroupComposer.reset();
    tagComposer.reset();
    tagRuleComposer.reset();
    scenarioComposer.reset();

    // The placeholders of the coverage are built on the manual contract
    injectorContractComposer
        .forInjectorContract(injectorContractFixture.getWellKnownSingleManualContract())
        .persist();

    // No contract covers every platform: the first attack pattern only has a Windows contract, the
    // second one has one contract per platform
    AttackPatternComposer.Composer firstAttackPattern =
        attackPatternComposer.forAttackPattern(
            AttackPatternFixture.createAttackPatternsWithExternalId(
                ATTACK_PATTERN_COVERED_ON_WINDOWS));
    AttackPatternComposer.Composer secondAttackPattern =
        attackPatternComposer.forAttackPattern(
            AttackPatternFixture.createAttackPatternsWithExternalId(ATTACK_PATTERN_ADDED_LATER));
    windowsContractOfFirstAttackPattern =
        persistContract(firstAttackPattern, Endpoint.PLATFORM_TYPE.Windows);
    windowsContractOfSecondAttackPattern =
        persistContract(secondAttackPattern, Endpoint.PLATFORM_TYPE.Windows);
    linuxContractOfSecondAttackPattern =
        persistContract(secondAttackPattern, Endpoint.PLATFORM_TYPE.Linux);

    // One asset group per platform, both reached from the scenario tag
    TagComposer.Composer tag =
        tagComposer.forTag(TagFixture.getTagWithText("security coverage: duplicates"));
    tagRuleComposer
        .forTagRule(TagRuleFixture.createDefaultTagRule())
        .withTag(tag)
        .withAssetGroup(
            assetGroupComposer
                .forAssetGroup(AssetGroupFixture.createDefaultAssetGroup("windows group"))
                .withAsset(
                    endpointComposer.forEndpoint(
                        EndpointFixture.createDefaultWindowsEndpointWithArch(
                            Endpoint.PLATFORM_ARCH.x86_64))))
        .withAssetGroup(
            assetGroupComposer
                .forAssetGroup(AssetGroupFixture.createDefaultAssetGroup("linux group"))
                .withAsset(
                    endpointComposer.forEndpoint(
                        EndpointFixture.createDefaultLinuxEndpointWithArch(
                            Endpoint.PLATFORM_ARCH.x86_64))))
        .persist();
    scenario =
        scenarioComposer.forScenario(ScenarioFixture.getScenario()).withTag(tag).persist().get();
  }

  @Nested
  @DisplayName("When the coverage grows")
  class WhenCoverageGrows {

    @Test
    @DisplayName(
        "given an attack pattern already covered on Windows, when another attack pattern is added to"
            + " the coverage, should keep one inject per contract")
    void
        given_attackPatternAlreadyCoveredOnWindows_when_anotherAttackPatternIsAdded_should_keepOneInjectPerContract() {
      // Arrange: a first synchronisation covers the first attack pattern on Windows
      synchronise(attackPatternRefs(ATTACK_PATTERN_COVERED_ON_WINDOWS));
      assertThat(injectCountPerContract())
          .containsOnly(Map.entry(windowsContractOfFirstAttackPattern.getId(), 1L));

      // Act: the coverage now also holds the second attack pattern, missing on both platforms
      synchronise(attackPatternRefs(ATTACK_PATTERN_COVERED_ON_WINDOWS, ATTACK_PATTERN_ADDED_LATER));

      // Assert: the first attack pattern is not generated again on Windows
      assertThat(injectCountPerContract())
          .containsOnly(
              Map.entry(windowsContractOfFirstAttackPattern.getId(), 1L),
              Map.entry(windowsContractOfSecondAttackPattern.getId(), 1L),
              Map.entry(linuxContractOfSecondAttackPattern.getId(), 1L));
    }
  }

  private InjectorContract persistContract(
      AttackPatternComposer.Composer attackPattern, Endpoint.PLATFORM_TYPE platform) {
    return injectorContractComposer
        .forInjectorContract(
            InjectorContractFixture.createInjectorContractWithPlatforms(
                new Endpoint.PLATFORM_TYPE[] {platform}))
        .withAttackPattern(attackPattern)
        .withPayload(
            payloadComposer.forPayload(
                PayloadFixture.createDefaultCommandWithPlatformsAndArchitecture(
                    new Endpoint.PLATFORM_TYPE[] {platform},
                    Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES)))
        .persist()
        .get();
  }

  private static Set<StixRefToExternalRef> attackPatternRefs(String... externalIds) {
    return Arrays.stream(externalIds)
        .map(
            externalId ->
                new StixRefToExternalRef(
                    "attack-pattern--" + UUID.randomUUID(), List.of(externalId)))
        .collect(Collectors.toSet());
  }

  /** Runs a synchronisation the way a bundle does: on the scenario as it is stored. */
  private void synchronise(Set<StixRefToExternalRef> attackPatternRefs) {
    SecurityCoverage securityCoverage = SecurityCoverageFixture.createDefaultSecurityCoverage();
    securityCoverage.setAttackPatternRefs(attackPatternRefs);
    entityManager.flush();
    entityManager.clear();
    Scenario storedScenario = scenarioRepository.findById(scenario.getId()).orElseThrow();
    securityCoverageInjectService.createdInjectsForScenarioAndSecurityCoverage(
        TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID), storedScenario, securityCoverage);
    entityManager.flush();
    entityManager.clear();
  }

  private Map<String, Long> injectCountPerContract() {
    return injectRepository.findByScenarioId(scenario.getId()).stream()
        .map(Inject::getInjectorContract)
        .flatMap(Optional::stream)
        .map(InjectorContract::getId)
        .filter(contractId -> !ManualContract.MANUAL_DEFAULT.equals(contractId))
        .collect(Collectors.groupingBy(contractId -> contractId, Collectors.counting()));
  }
}
