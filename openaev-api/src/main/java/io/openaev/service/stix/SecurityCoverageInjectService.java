package io.openaev.service.stix;

import static io.openaev.database.model.Tag.OPENCTI_TAG_NAME;
import static io.openaev.rest.payload.service.PayloadService.DYNAMIC_DNS_RESOLUTION_HOSTNAME_KEY;
import static io.openaev.rest.payload.service.PayloadService.DYNAMIC_DNS_RESOLUTION_HOSTNAME_VARIABLE;
import static io.openaev.utils.AssetUtils.extractPlatformArchPairs;

import io.openaev.context.TxCtx;
import io.openaev.database.audit.IndexEvent;
import io.openaev.database.audit.ModelBaseListener;
import io.openaev.database.model.*;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.InjectorContractRepository;
import io.openaev.injectors.manual.ManualContract;
import io.openaev.rest.attack_pattern.service.AttackPatternService;
import io.openaev.rest.document.DocumentService;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.inject.service.InjectAssistantService;
import io.openaev.rest.inject.service.InjectService;
import io.openaev.rest.injector_contract.InjectorContractService;
import io.openaev.rest.payload.service.PayloadService;
import io.openaev.rest.tag.TagService;
import io.openaev.rest.vulnerability.service.VulnerabilityService;
import io.openaev.service.AssetGroupService;
import io.openaev.service.payload_approval.PayloadApprovalGate;
import io.openaev.service.scenario.ScenarioService;
import io.openaev.utils.InjectUtils;
import io.openaev.utils.SecurityCoverageUtils;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.tuple.Pair;
import org.apache.commons.lang3.tuple.Triple;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.validation.annotation.Validated;

@RequiredArgsConstructor
@Service
@Slf4j
@Validated
public class SecurityCoverageInjectService {

  public static final int TARGET_NUMBER_OF_INJECTS = 1;
  public static final Endpoint.PLATFORM_TYPE[] ALL_PLATFORMS =
      new Endpoint.PLATFORM_TYPE[] {
        Endpoint.PLATFORM_TYPE.Windows, Endpoint.PLATFORM_TYPE.Linux, Endpoint.PLATFORM_TYPE.MacOS
      };

  private final InjectService injectService;
  private final InjectAssistantService injectAssistantService;
  private final AttackPatternService attackPatternService;
  private final VulnerabilityService vulnerabilityService;
  private final AssetGroupService assetGroupService;
  private final PayloadService payloadService;
  private final DocumentService documentService;

  private final InjectRepository injectRepository;
  private final InjectorContractRepository injectorContractRepository;
  private final InjectorContractService injectorContractService;
  private final PayloadApprovalGate payloadApprovalGate;
  private final TagService tagService;

  private final SecurityCoverageUtils securityCoverageUtils;
  private final ScenarioService scenarioService;
  private final ApplicationEventPublisher eventPublisher;

  /**
   * The scenario inject rebuild deletes are native queries: no JPA lifecycle event fires, so the
   * search engine must be notified explicitly or the deleted inject docs (and their dependent
   * expectation/finding docs) would remain in the indexes forever.
   */
  private void notifyEngineOfDeletedInjects(List<String> injectIds) {
    injectIds.forEach(
        id -> eventPublisher.publishEvent(new IndexEvent(ModelBaseListener.DATA_DELETE, id)));
  }

  /**
   * Creates and manages injects for the given scenario based on the associated security coverage.
   *
   * @param scenario the scenario for which injects are managed
   * @param securityCoverage the related security coverage providing AttackPattern references
   * @return list injects related to this scenario
   */
  public Set<Inject> createdInjectsForScenarioAndSecurityCoverage(
      TxCtx ctx, Scenario scenario, SecurityCoverage securityCoverage) {

    // 1. Remove all inject placeholders and installed-version checks, generated again below
    cleanInjectPlaceholders(scenario.getId());
    cleanInstalledVersionChecks(scenario);

    // 2. Fetch asset groups via tag rules
    Set<AssetGroup> assetGroups = assetGroupService.fetchAssetGroupsFromScenarioTagRules(scenario);

    // 3. Get all endpoints per asset group
    Map<AssetGroup, List<Endpoint>> requiredAssetGroupMap =
        assetGroupService.assetsFromAssetGroupMap(new ArrayList<>(assetGroups));

    // 4. Fetch InjectorContract to use for inject placeholder. injectors_contracts is tenant-active
    // and the manual built-in id repeats across tenants (#8485): the general, id-only lookup is
    // ambiguous once the scope spans more than one tenant, so resolve it in the scenario's own
    // tenant, the tenant the injects being created here are written into, rather than the ambient
    // one (the default tenant on the non-prefixed route).
    InjectorContract contractForInjectPlaceholders =
        injectorContractService
            .injectorContractByIdInTenant(
                ManualContract.MANUAL_DEFAULT, scenario.getTenant().getId())
            .orElseThrow(() -> new ElementNotFoundException("Threat arsenal item not found"));

    // 5. Build injects from Vulnerabilities
    createInjectsByVulnerabilities(
        scenario,
        securityCoverage.getVulnerabilitiesRefs(),
        requiredAssetGroupMap,
        contractForInjectPlaceholders);

    // 6. Build injects from Attack Patterns
    createInjectsByAttackPatterns(
        scenario,
        securityCoverage.getAttackPatternRefs(),
        requiredAssetGroupMap,
        contractForInjectPlaceholders);

    // 7. Build injects from Indicators
    createInjectsByIndicators(
        ctx, scenario, securityCoverage.getIndicatorsRefs(), requiredAssetGroupMap);

    // 8. Build injects from Artifacts
    createInjectsByArtifacts(
        ctx,
        scenario,
        securityCoverage.getArtifactsRefs(),
        requiredAssetGroupMap,
        contractForInjectPlaceholders);

    return injectRepository.findByScenarioId(scenario.getId());
  }

  private void cleanInjectPlaceholders(String scenarioId) {
    List<String> deletedIds =
        injectRepository.findInjectIdsByScenarioIdAndInjectorContract(
            ManualContract.MANUAL_DEFAULT, scenarioId);
    injectRepository.deleteAllByScenarioIdAndInjectorContract(
        ManualContract.MANUAL_DEFAULT, scenarioId);
    notifyEngineOfDeletedInjects(deletedIds);
  }

  /**
   * Removes the installed-version checks of the scenario. Like a placeholder, a check stands in for
   * a contract the vulnerability does not have, and its contract links no vulnerability: the
   * covered-vulnerability map cannot see it, so it is regenerated at each synchronisation instead
   * of being matched, and a synchronisation never adds a second one.
   */
  private void cleanInstalledVersionChecks(Scenario scenario) {
    List<String> deletedIds = new ArrayList<>();
    for (String contractId :
        payloadService.existingInstalledVersionCheckContractIds(scenario.getTenant().getId())) {
      deletedIds.addAll(
          injectRepository.findInjectIdsByScenarioIdAndInjectorContract(
              contractId, scenario.getId()));
      injectRepository.deleteAllByScenarioIdAndInjectorContract(contractId, scenario.getId());
    }
    // Same as the placeholders: the scenario's in-memory list is left as it is, the covered
    // vulnerability map never counts a check since its contract links no vulnerability.
    notifyEngineOfDeletedInjects(deletedIds);
  }

  // -- INJECTS BY ARTIFACTS --

  /**
   * Create injects for the given scenario based on the associated security coverage and artifacts
   * refs.
   *
   * <p>Steps:
   *
   * <ul>
   *   <li>Resolves internal artifacts from the coverage
   *   <li>Remove all inject from scenario linked to drop files if there is no artifacts to manage
   *   <li>Generates injects based on injector contract related to these artifacts
   *   <li>Delete injects who doesn't exist anymore on the STIX
   * </ul>
   *
   * @param scenario the scenario for which injects are managed
   * @param artifactsRefs the related security coverage providing Artifact references
   * @param assetsFromGroupMap the asset groups to add on new injects
   * @param contractForPlaceholder to create placeholder on failed download
   */
  private void createInjectsByArtifacts(
      TxCtx ctx,
      Scenario scenario,
      Set<StixRefToExternalRef> artifactsRefs,
      Map<AssetGroup, List<Endpoint>> assetsFromGroupMap,
      InjectorContract contractForPlaceholder) {
    Set<StixRefToExternalRef> fileDropRefs =
        artifactsRefs.stream()
            .filter(
                artifact ->
                    artifact.getExternalRefs() != null && !artifact.getExternalRefs().isEmpty())
            .collect(Collectors.toSet());
    List<Document> previousDocuments =
        documentService.findAllDistinctOnInjectsByScenarioId(scenario.getId());

    // 1. Remove Inject and Scenario on Documents with contract related to File Drop if there is no
    // any Artifact to
    // manage

    if (fileDropRefs.isEmpty()) {
      List<String> deletedIds =
          injectRepository.findInjectIdsWithFileDropContractsByScenarioId(scenario.getId());
      injectRepository.deleteAllInjectsWithFileDropContractsByScenarioId(scenario.getId());
      notifyEngineOfDeletedInjects(deletedIds);
      Set<String> allInjectIds =
          scenario.getInjects().stream().map(Inject::getId).collect(Collectors.toSet());
      cleanScenarioFromDocuments(scenario, previousDocuments, allInjectIds);
      return;
    }

    // 2. Copy existing injects on scenario, and all previous documents
    final List<Inject> previousExistingInject =
        scenario.getInjects().stream()
            .filter(
                inject ->
                    inject.getInjectorContract().isPresent()
                        && inject.getInjectorContract().get().getPayload() instanceof FileDrop)
            .toList();
    List<String> managedInjectsIds = new ArrayList<>();

    // 3. Manage all artifacts with documents to create
    fileDropRefs.forEach(
        artifact -> {

          // 4. Manage each documents for the current artifact
          artifact
              .getExternalRefs()
              .forEach(
                  documentId -> {
                    // 5. Search for existing inject on scenario by document id
                    String existingInjectId =
                        findExistingInjectIdByDocumentId(scenario, documentId);
                    if (existingInjectId != null) {
                      managedInjectsIds.add(existingInjectId);
                      return;
                    }

                    // 6. Create placeholders for missing files
                    if (!this.documentService.documentExists(documentId)) {
                      Inject inject =
                          injectAssistantService.buildManualInject(
                              contractForPlaceholder,
                              documentId,
                              null,
                              null,
                              FileDrop.FILE_DROP_TYPE);
                      InjectUtils.attachToScenario(inject, scenario);
                      this.injectRepository.save(inject);
                      return;
                    }

                    // 7. Fetch existing or created FileDrop Payload by document id
                    FileDrop fileDrop =
                        payloadService.getFileDropPayloadByDocument(ctx, documentId, scenario);

                    // 8. Create an inject, linked to the scenario for each contract
                    createInjectsByInjectorContracts(ctx, fileDrop, assetsFromGroupMap, scenario);
                  });
        });

    // 9. Delete all previous injects non existing anymore on the OpenCTI report
    Set<String> injectToDelete =
        previousExistingInject.stream()
            .map(Inject::getId)
            .filter(id -> !managedInjectsIds.contains(id))
            .collect(Collectors.toSet());
    injectRepository.deleteAllByIdInBatch(injectToDelete);

    // 9. Clean all Scenario on unused documents
    cleanScenarioFromDocuments(scenario, previousDocuments, injectToDelete);
  }

  /**
   * Remove scenario from all unused documents
   *
   * @param scenario to verify
   * @param previousDocuments to compare
   * @param deletedInjects to filter
   */
  private void cleanScenarioFromDocuments(
      Scenario scenario, List<Document> previousDocuments, Set<String> deletedInjects) {
    List<Inject> currentInjects =
        scenario.getInjects().stream()
            .filter(inject -> !deletedInjects.contains(inject.getId()))
            .toList();
    List<String> documentIdsInScenario =
        currentInjects.stream()
            .filter(
                inject ->
                    inject.getPayload().isPresent()
                        && inject.getPayload().get() instanceof FileDrop)
            .map(fileDrop -> ((FileDrop) fileDrop.getPayload().get()).getFileDropFile().getId())
            .toList();

    previousDocuments.stream()
        .filter(document -> !documentIdsInScenario.contains(document.getId()))
        .forEach(
            documentToClean -> {
              documentToClean.getScenarios().remove(scenario);
              documentService.save(documentToClean);
            });
  }

  /**
   * Create an inject from an injector contract, and link it to the given scenario
   *
   * @param injectName to create inject
   * @param injectDescription to create inject
   * @param injectorContract to create inject
   * @param assetGroups to create inject
   * @param scenario to link inject to
   * @param tags to add to the injects
   * @return created inject
   */
  private Inject createInjectAndAssociateToScenario(
      String injectName,
      String injectDescription,
      InjectorContract injectorContract,
      List<AssetGroup> assetGroups,
      Scenario scenario,
      Set<Tag> tags) {
    Inject inject =
        injectService.buildInject(injectorContract, injectName, injectDescription, true);
    inject.setTags(tags);
    InjectUtils.attachToScenario(inject, scenario);
    inject.setAssetGroups(assetGroups);
    return inject;
  }

  // -- INJECTS BY INDICATORS --

  /**
   * Create injects for the given scenario based on the associated security coverage and indicators
   * refs.
   *
   * <p>Steps:
   *
   * <ul>
   *   <li>Resolves internal indicators from the coverage
   *   <li>Remove all inject from scenario linked to dns resolution if there is no indicators to
   *       manage
   *   <li>Generates injects based on injector contract related to these indicators
   *   <li>Delete injects who doesn't exist anymore on the STIX
   * </ul>
   *
   * @param scenario the scenario for which injects are managed
   * @param indicatorsRefs the related security coverage providing Indicator references
   * @param assetsFromGroupMap the asset groups to add on new injects
   */
  private void createInjectsByIndicators(
      TxCtx ctx,
      Scenario scenario,
      Set<StixRefToExternalRef> indicatorsRefs,
      Map<AssetGroup, List<Endpoint>> assetsFromGroupMap) {
    Set<StixRefToExternalRef> dnsResolutionRefs =
        indicatorsRefs.stream()
            .filter(
                indicator ->
                    indicator.getExternalRefs() != null && !indicator.getExternalRefs().isEmpty())
            .collect(Collectors.toSet());

    // 1. Remove Inject with contract related to Dns Resolution if there is no any DNS Indicator to
    // manage
    if (dnsResolutionRefs.isEmpty()) {
      List<String> deletedIds =
          injectRepository.findInjectIdsWithDnsResolutionContractsByScenarioId(scenario.getId());
      injectRepository.deleteAllInjectsWithDnsResolutionContractsByScenarioId(scenario.getId());
      notifyEngineOfDeletedInjects(deletedIds);
      return;
    }

    // 2. Copy existing injects on scenario
    final List<Inject> previousExistingInject =
        scenario.getInjects().stream()
            .filter(
                inject ->
                    inject.getInjectorContract().isPresent()
                        && inject.getInjectorContract().get().getPayload() instanceof DnsResolution)
            .toList();
    List<String> managedInjectsIds = new ArrayList<>();

    // 3. Manage all indicators with hostname value to create
    dnsResolutionRefs.forEach(
        indicator -> {
          // 4. Search for existing inject on scenario by hostname
          String existingInjectId =
              findExistingInjectIdByHostname(scenario, indicator.getExternalRefs().getFirst());
          if (existingInjectId != null) {
            managedInjectsIds.add(existingInjectId);
            return;
          }

          // 5. Fetch Dynamic DNS Resolution Payload
          DnsResolution dynamicDnsResolutionPayload =
              payloadService.getDynamicDnsResolutionPayload(ctx);

          // 6. Create an inject, linked to the scenario for each contract
          createInjectsByInjectorContracts(
              ctx,
              indicator.getExternalRefs().getFirst(),
              dynamicDnsResolutionPayload,
              assetsFromGroupMap,
              scenario);
        });

    // 7. Delete all previous injects non existing anymore on the OpenCTI report
    injectRepository.deleteAllByIdInBatch(
        previousExistingInject.stream()
            .map(Inject::getId)
            .filter(id -> !managedInjectsIds.contains(id))
            .collect(Collectors.toSet()));
  }

  // -- INJECTS BY VULNERABILITIES --

  /**
   * Create injects for the given scenario based on the associated security coverage and
   * vulnerability refs.
   *
   * <p>Steps:
   *
   * <ul>
   *   <li>Resolves internal vulnerabilities from the coverage
   *   <li>Remove all inject from scenario where vulnerability refs is empty
   *   <li>Generates injects based on injector contract related to these vulnerabilities
   * </ul>
   *
   * @param scenario the scenario for which injects are managed
   * @param vulnerabilityRefs the related security coverage providing AttackPattern references
   */
  private void createInjectsByVulnerabilities(
      Scenario scenario,
      Set<StixRefToExternalRef> vulnerabilityRefs,
      Map<AssetGroup, List<Endpoint>> requiredAssetGroupMap,
      InjectorContract contractForPlaceholder) {

    // 1. Remove Inject with contract related to vulnerabilities if vulnerabilityRefs is empty
    if (vulnerabilityRefs.isEmpty()) {
      List<String> deletedIds =
          injectRepository.findInjectIdsWithVulnerableContractsByScenarioId(scenario.getId());
      injectRepository.deleteAllInjectsWithVulnerableContractsByScenarioId(scenario.getId());
      notifyEngineOfDeletedInjects(deletedIds);
    }

    // 2. Fetch internal Ids for Vulnerabilities
    Set<Vulnerability> requiredVulnerabilities =
        vulnerabilityService.getVulnerabilitiesByExternalIds(
            securityCoverageUtils.getExternalIds(vulnerabilityRefs));

    // 3. Create placeholders for vulnerabilities
    List<String> foundVulnerabilities =
        requiredVulnerabilities.stream().map(Vulnerability::getExternalId).toList();
    List<String> missingVulnerabilities =
        vulnerabilityRefs.stream()
            .flatMap(ref -> ref.getExternalRefs().stream())
            .filter(ref -> !foundVulnerabilities.contains(ref))
            .toList();
    List<Inject> placeholdersInject =
        missingVulnerabilities.stream()
            .flatMap(
                vulnerabilityId ->
                    Stream.of(
                        injectAssistantService.buildVulnerabilityPlaceholder(
                            contractForPlaceholder,
                            vulnerabilityId,
                            InjectAssistantService.VulnerabilityPlaceholderReason.UNKNOWN)))
            .peek(inject -> InjectUtils.attachToScenario(inject, scenario))
            .toList();
    injectService.saveAll(placeholdersInject);

    // 4. Fetch covered vulnerabilities and endpoints
    Map<Vulnerability, Set<Inject>> currentlyCoveredCveInjectsMap =
        buildCoveredCveInjectsMap(scenario.getInjects());

    // 5. remove obsolete injects
    injectService.deleteAll(
        findObsoleteInjects(currentlyCoveredCveInjectsMap, requiredVulnerabilities));

    // 6. Identify missing injects
    Set<Vulnerability> missingVulns = new HashSet<>();
    for (Vulnerability key : requiredVulnerabilities) {
      if (!currentlyCoveredCveInjectsMap.containsKey(key)) {
        missingVulns.add(key);
      }
    }

    // 7. Generate injects for missing vulnerabilities
    if (!missingVulns.isEmpty()) {
      injectService.saveAll(
          injectAssistantService.generateInjectsWithTargetsByVulnerabilities(
              scenario,
              missingVulns,
              requiredAssetGroupMap,
              TARGET_NUMBER_OF_INJECTS,
              contractForPlaceholder));
    }
  }

  private Map<Vulnerability, Set<Inject>> buildCoveredCveInjectsMap(List<Inject> coveredInjects) {
    return coveredInjects.stream()
        // Keep only injects that have a contract and vulnerabilities
        .filter(
            inject ->
                inject.getInjectorContract().isPresent()
                    && inject.getInjectorContract().get().getVulnerabilities() != null)
        .flatMap(
            inject ->
                inject.getInjectorContract().get().getVulnerabilities().stream()
                    .map(vuln -> Map.entry(vuln, inject)))
        .collect(
            Collectors.groupingBy(
                Map.Entry::getKey, Collectors.mapping(Map.Entry::getValue, Collectors.toSet())));
  }

  private List<Inject> findObsoleteInjects(
      Map<Vulnerability, Set<Inject>> coveredCveEndpointsMap,
      Set<Vulnerability> requiredVulnerabilities) {
    List<Inject> injectsToRemove = new ArrayList<>();

    for (Map.Entry<Vulnerability, Set<Inject>> entry : coveredCveEndpointsMap.entrySet()) {
      Vulnerability coveredVuln = entry.getKey();
      Set<Inject> injects = entry.getValue();

      for (Inject inject : injects) {
        Optional<InjectorContract> contractOpt = inject.getInjectorContract();

        // Remove inject if vulnerability is not required or contract is missing
        if (!requiredVulnerabilities.contains(coveredVuln) || contractOpt.isEmpty()) {
          injectsToRemove.add(inject);
        }
      }
    }

    return injectsToRemove;
  }

  // -- INJECTS BY ATTACK PATTERNS --
  /**
   * Creates and manages injects for the given scenario based on the associated security coverage.
   *
   * <p>Steps:
   *
   * <ul>
   *   <li>Resolves internal AttackPatterns from the coverage
   *   <li>Fetches asset groups based on scenario tag rules
   *   <li>Analyzes existing inject coverage
   *   <li>Removes outdated injects
   *   <li>Generates missing injects depending on whether asset groups are available
   * </ul>
   *
   * @param scenario the scenario for which injects are managed
   * @param attackPatternRefs the related security coverage providing AttackPattern references
   */
  private void createInjectsByAttackPatterns(
      Scenario scenario,
      Set<StixRefToExternalRef> attackPatternRefs,
      Map<AssetGroup, List<Endpoint>> assetsFromGroupMap,
      InjectorContract contractForPlaceholder) {

    // 1. Remove Inject with contract related to attack patterns if attackPattern is empty
    if (attackPatternRefs.isEmpty()) {
      List<String> deletedIds =
          injectRepository.findInjectIdsWithAttackPatternContractsByScenarioId(scenario.getId());
      injectRepository.deleteAllInjectsWithAttackPatternContractsByScenarioId(scenario.getId());
      notifyEngineOfDeletedInjects(deletedIds);
      return;
    }

    // 2. Fetch internal Ids for AttackPatterns
    Map<String, AttackPattern> attackPatterns =
        attackPatternService.fetchInternalAttackPatternIds(attackPatternRefs);

    // 3. Create placeholders for missing patterns
    List<String> foundAttackPatterns =
        attackPatterns.values().stream().map(AttackPattern::getExternalId).toList();
    List<String> missingPatterns =
        attackPatternRefs.stream()
            .flatMap(ref -> ref.getExternalRefs().stream())
            .filter(ref -> !foundAttackPatterns.contains(ref))
            .toList();
    List<Inject> placeholdersInject =
        missingPatterns.stream()
            .flatMap(
                attackPatternId ->
                    Stream.of(
                        injectAssistantService.buildManualInject(
                            contractForPlaceholder, attackPatternId, null, null, null)))
            .peek(inject -> InjectUtils.attachToScenario(inject, scenario))
            .toList();
    injectService.saveAll(placeholdersInject);

    // 4. Fetch Inject coverage
    Map<Inject, Set<Triple<String, Endpoint.PLATFORM_TYPE, String>>> injectCoverageMap =
        injectService.extractCombinationAttackPatternPlatformArchitecture(scenario);

    // Check if assetgroups are empties because it could reduce the code
    boolean assetGroupsAreEmpties =
        assetsFromGroupMap.isEmpty()
            || assetsFromGroupMap.values().stream().allMatch(List::isEmpty);
    if (assetGroupsAreEmpties) {
      handleNoAssetGroupsCase(scenario, attackPatterns, injectCoverageMap, contractForPlaceholder);
    } else {
      handleWithAssetGroupsCase(
          scenario, assetsFromGroupMap, attackPatterns, injectCoverageMap, contractForPlaceholder);
    }
  }

  // --- Helper methods ---

  /**
   * Handles inject deletion and generation when no asset groups are defined or available.
   *
   * <p>Only required AttackPatterns are used to determine what to remove or generate.
   *
   * @param scenario the scenario being processed
   * @param requiredAttackPatterns list of required AttackPatterns
   * @param injectCoverageMap current inject coverage
   */
  private void handleNoAssetGroupsCase(
      Scenario scenario,
      Map<String, AttackPattern> requiredAttackPatterns,
      Map<Inject, Set<Triple<String, Endpoint.PLATFORM_TYPE, String>>> injectCoverageMap,
      InjectorContract contractForPlaceholder) {
    Set<String> coveredAttackPatterns =
        injectCoverageMap.values().stream()
            .flatMap(Set::stream)
            .map(Triple::getLeft)
            .collect(Collectors.toSet());

    // 4. Remove AttackPatterns already covered
    Set<String> requiredAttackPatternIds = requiredAttackPatterns.keySet();

    Set<String> missingAttackPatterns = new HashSet<>(requiredAttackPatternIds);
    missingAttackPatterns.removeAll(coveredAttackPatterns);

    // 5. Remove injects not in requiredAttackPatterns
    List<Inject> injectsToRemove =
        injectCoverageMap.entrySet().stream()
            .filter(
                entry -> {
                  Set<Triple<String, Endpoint.PLATFORM_TYPE, String>> triples = entry.getValue();
                  return triples.isEmpty() // In order to filter Placeholders
                      || triples.stream()
                          .map(Triple::getLeft)
                          .noneMatch(requiredAttackPatternIds::contains);
                })
            .map(Map.Entry::getKey)
            .toList();

    injectRepository.deleteAll(injectsToRemove);

    // 6. Generate missing injects only for missing AttackPatterns and relevant asset groups
    if (!missingAttackPatterns.isEmpty()) {
      Set<AttackPattern> missingAttacks =
          missingAttackPatterns.stream()
              .map(requiredAttackPatterns::get)
              .filter(Objects::nonNull)
              .collect(Collectors.toSet());

      injectService.saveAll(
          injectAssistantService.generateInjectsByAttackPatternsWithoutAssetGroups(
              scenario, missingAttacks, TARGET_NUMBER_OF_INJECTS, contractForPlaceholder));
    }
  }

  /**
   * Handles inject deletion and generation when asset groups and endpoints are available.
   *
   * <p>Performs:
   *
   * <ul>
   *   <li>Required combination computation
   *   <li>Comparison with existing injects
   *   <li>Obsolete inject deletion
   *   <li>Missing inject generation
   * </ul>
   *
   * @param scenario the scenario being processed
   * @param assetsFromGroupMap the available asset groups and their endpoints
   * @param attackPatterns list of required AttackPatterns
   * @param injectCoverageMap existing inject coverage
   */
  private void handleWithAssetGroupsCase(
      Scenario scenario,
      Map<AssetGroup, List<Endpoint>> assetsFromGroupMap,
      Map<String, AttackPattern> attackPatterns,
      Map<Inject, Set<Triple<String, Endpoint.PLATFORM_TYPE, String>>> injectCoverageMap,
      InjectorContract contractForPlaceholder) {

    // 4. Compute all (Platform, Arch) configs across all endpoints
    List<Endpoint> endpoints = assetsFromGroupMap.values().stream().flatMap(List::stream).toList();
    Set<Pair<Endpoint.PLATFORM_TYPE, String>> allPlatformArchs =
        extractPlatformArchPairs(endpoints);

    // 5. Build required (AttackPattern × Platform × Arch) combinations
    Set<Triple<String, Endpoint.PLATFORM_TYPE, String>> requiredCombinations =
        buildCombinationAttackPatternPlatformArchitecture(
            attackPatterns.keySet(), allPlatformArchs);

    // 6. Extract covered combinations from existing injects
    Set<Triple<String, Endpoint.PLATFORM_TYPE, String>> coveredCombinations =
        injectCoverageMap.values().stream().flatMap(Set::stream).collect(Collectors.toSet());

    // 7. Identify injects to delete: if all their combinations are irrelevant
    // 8. Delete injects
    removeInjectsNoLongerNecessary(injectCoverageMap, requiredCombinations);

    // 9. Compute, for each AttackPattern, the endpoints of the asset groups it is still missing on
    Map<String, Map<AssetGroup, List<Endpoint>>> missingAssetsByAttackPattern =
        getMissingAssetsByAttackPattern(
            requiredCombinations, coveredCombinations, assetsFromGroupMap);

    // 10. Generate each AttackPattern only where it is missing, never again where it is covered
    List<Inject> injectsToCreate = new ArrayList<>();
    missingAssetsByAttackPattern.forEach(
        (attackPatternId, missingAssetsFromGroupMap) -> {
          AttackPattern attackPattern = attackPatterns.get(attackPatternId);
          if (attackPattern != null) {
            injectsToCreate.addAll(
                injectAssistantService.generateInjectsByAttackPatternsWithAssetGroups(
                    scenario,
                    Set.of(attackPattern),
                    TARGET_NUMBER_OF_INJECTS,
                    missingAssetsFromGroupMap,
                    contractForPlaceholder));
          }
        });
    if (!injectsToCreate.isEmpty()) {
      injectService.saveAll(injectsToCreate);
    }
  }

  /**
   * Builds the complete set of required combinations of TTPs and platform-architecture pairs.
   *
   * @param attackPatterns list of attack patterns (TTPs)
   * @param allPlatformArchs set of platform-architecture pairs
   * @return set of (TTP × Platform × Architecture) combinations
   */
  private Set<Triple<String, Endpoint.PLATFORM_TYPE, String>>
      buildCombinationAttackPatternPlatformArchitecture(
          Set<String> attackPatterns, Set<Pair<Endpoint.PLATFORM_TYPE, String>> allPlatformArchs) {
    return attackPatterns.stream()
        .flatMap(
            attackPattern ->
                allPlatformArchs.stream()
                    .map(
                        platformArch ->
                            Triple.of(
                                attackPattern, platformArch.getLeft(), platformArch.getRight())))
        .collect(Collectors.toSet());
  }

  /**
   * Removes injects that do not match any of the required (AttackPattern × Platform × Architecture)
   * combinations.
   *
   * @param injectCoverageMap current inject coverage
   * @param requiredCombinations all required combinations
   */
  private void removeInjectsNoLongerNecessary(
      Map<Inject, Set<Triple<String, Endpoint.PLATFORM_TYPE, String>>> injectCoverageMap,
      Set<Triple<String, Endpoint.PLATFORM_TYPE, String>> requiredCombinations) {
    // 7. Identify injects to delete: if all their combinations are irrelevant
    // Inject with configuration outdated
    List<Inject> injectsToRemove =
        injectCoverageMap.entrySet().stream()
            .filter(
                entry ->
                    entry.getValue().isEmpty() // In order to filter Placeholders
                        || entry.getValue().stream().noneMatch(requiredCombinations::contains))
            .map(Map.Entry::getKey)
            .toList();

    // 8. Remove outdated injects
    injectRepository.deleteAll(injectsToRemove);
  }

  /**
   * For each AttackPattern with a missing (Platform × Arch) combination, keeps only the endpoints
   * of the asset groups that are missing it. An AttackPattern is never generated again for a group
   * whose endpoints it already covers, even when another AttackPattern is missing on that group.
   * Injects target the whole group, so a group mixing covered and missing endpoints is still
   * targeted as a whole.
   *
   * @param requiredCombinations expected combinations to be covered
   * @param coveredCombinations currently covered combinations
   * @param assetsFromGroupMap map of asset groups to endpoints
   * @return the endpoints still to cover, by asset group, for each AttackPattern that misses some
   */
  private Map<String, Map<AssetGroup, List<Endpoint>>> getMissingAssetsByAttackPattern(
      Set<Triple<String, Endpoint.PLATFORM_TYPE, String>> requiredCombinations,
      Set<Triple<String, Endpoint.PLATFORM_TYPE, String>> coveredCombinations,
      Map<AssetGroup, List<Endpoint>> assetsFromGroupMap) {
    Set<Triple<String, Endpoint.PLATFORM_TYPE, String>> missingCombinations =
        new HashSet<>(requiredCombinations);
    missingCombinations.removeAll(coveredCombinations);

    Map<String, Set<Pair<Endpoint.PLATFORM_TYPE, String>>> missingPlatformArchsByAttackPattern =
        missingCombinations.stream()
            .collect(
                Collectors.groupingBy(
                    Triple::getLeft,
                    Collectors.mapping(
                        triple -> Pair.of(triple.getMiddle(), triple.getRight()),
                        Collectors.toSet())));

    Map<String, Map<AssetGroup, List<Endpoint>>> missingAssetsByAttackPattern = new HashMap<>();
    missingPlatformArchsByAttackPattern.forEach(
        (attackPatternId, missingPlatformArchs) -> {
          Map<AssetGroup, List<Endpoint>> missingAssetsFromGroupMap =
              filterGroupsMissing(assetsFromGroupMap, missingPlatformArchs);
          if (!missingAssetsFromGroupMap.isEmpty()) {
            missingAssetsByAttackPattern.put(attackPatternId, missingAssetsFromGroupMap);
          }
        });
    return missingAssetsByAttackPattern;
  }

  private Map<AssetGroup, List<Endpoint>> filterGroupsMissing(
      Map<AssetGroup, List<Endpoint>> assetsFromGroupMap,
      Set<Pair<Endpoint.PLATFORM_TYPE, String>> missingPlatformArchs) {
    Map<AssetGroup, List<Endpoint>> missingAssetsFromGroupMap = new HashMap<>();
    assetsFromGroupMap.forEach(
        (assetGroup, endpoints) -> {
          List<Endpoint> missingEndpoints =
              endpoints.stream()
                  .filter(endpoint -> isMissingOn(endpoint, missingPlatformArchs))
                  .toList();
          if (!missingEndpoints.isEmpty()) {
            missingAssetsFromGroupMap.put(assetGroup, missingEndpoints);
          }
        });
    return missingAssetsFromGroupMap;
  }

  private boolean isMissingOn(
      Endpoint endpoint, Set<Pair<Endpoint.PLATFORM_TYPE, String>> missingPlatformArchs) {
    return extractPlatformArchPairs(List.of(endpoint)).stream()
        .anyMatch(missingPlatformArchs::contains);
  }

  /**
   * Retrieve an existing inject on the given scenario by Document id
   *
   * @param scenario to retrieve injects
   * @param documentId to find
   * @return found inject id, null if not
   */
  private String findExistingInjectIdByDocumentId(Scenario scenario, String documentId) {
    return scenario.getInjects().stream()
        .filter(inject -> hasFileDropFor(inject, documentId))
        .findAny()
        .map(Inject::getId)
        .orElse(null);
  }

  /**
   * Check if the inject has a payload of FileDrop type with given document id
   *
   * @param inject to check
   * @param documentId to find
   * @return true if the inject have a FileDrop with given document id, false if not
   */
  private boolean hasFileDropFor(Inject inject, String documentId) {
    if (inject.getInjectorContract().isEmpty()) {
      return false;
    }

    Object payload = inject.getInjectorContract().get().getPayload();
    if (!(payload instanceof FileDrop fileDrop)) {
      return false;
    }

    return documentId.equals(fileDrop.getFileDropFile().getId());
  }

  /**
   * Retrieve an existing inject on the given scenario by Payload hostname
   *
   * @param scenario to retrieve injects
   * @param hostname to find
   * @return founded inject id, null if not
   */
  private String findExistingInjectIdByHostname(Scenario scenario, String hostname) {
    return scenario.getInjects().stream()
        .filter(inject -> hasDnsResolutionFor(inject, hostname))
        .findAny()
        .map(Inject::getId)
        .orElse(null);
  }

  /**
   * Check if the inject has a payload of DnsResolution type with given hostname
   *
   * @param inject to check
   * @param hostname to find
   * @return true if the inject have a DnsResolution with given hostname, false if not
   */
  private boolean hasDnsResolutionFor(Inject inject, String hostname) {
    if (inject.getInjectorContract().isEmpty()) {
      return false;
    }

    Object payload = inject.getInjectorContract().get().getPayload();
    if (!(payload instanceof DnsResolution dns)) {
      return false;
    }

    return inject.getContent() != null
        && inject.getContent().has(DYNAMIC_DNS_RESOLUTION_HOSTNAME_KEY)
        && inject.getContent().get(DYNAMIC_DNS_RESOLUTION_HOSTNAME_KEY).textValue().equals(hostname)
        && DYNAMIC_DNS_RESOLUTION_HOSTNAME_VARIABLE.equals(dns.getHostname());
  }

  /**
   * Automatic selection only uses payloads that can run. The platform's own DNS resolution and file
   * drop payloads are approved; this skips them if a human edit sent them back to approval.
   */
  private boolean isNotRunnable(Payload payload) {
    if (payloadApprovalGate.isRunnable(payload)) {
      return false;
    }
    log.info("Security coverage: payload {} is not approved, no inject created", payload.getId());
    return true;
  }

  /**
   * Create an inject for all the injector contracts by payload, and link them to the scenario
   *
   * @param hostname to set on inject
   * @param payload to filter injector contracts
   * @param assetsFromGroupMap to set on inject
   * @param scenario to link
   */
  private void createInjectsByInjectorContracts(
      TxCtx ctx,
      String hostname,
      Payload payload,
      Map<AssetGroup, List<Endpoint>> assetsFromGroupMap,
      Scenario scenario) {
    if (isNotRunnable(payload)) {
      return;
    }
    Optional<InjectorContract> injectorContract =
        injectorContractRepository.findInjectorContractByPayload(payload);

    if (injectorContract.isEmpty()) {
      return;
    }

    Set<Tag> tags =
        tagService.findOrCreateTagsFromNames(ctx, new HashSet<>(Set.of(OPENCTI_TAG_NAME)));
    Inject injectToCreate =
        createInjectAndAssociateToScenario(
            hostname,
            injectorContract.get(),
            new ArrayList<>(assetsFromGroupMap.keySet()),
            scenario,
            tags);

    injectRepository.save(injectToCreate);
  }

  /**
   * Create an inject from an injector contract, and link it to the given scenario
   *
   * @param hostname to set on inject
   * @param injectorContract to create inject
   * @param assetGroups to create inject
   * @param scenario to link inject to
   * @param tags to add to the injects
   * @return created inject
   */
  private Inject createInjectAndAssociateToScenario(
      String hostname,
      InjectorContract injectorContract,
      List<AssetGroup> assetGroups,
      Scenario scenario,
      Set<Tag> tags) {
    Inject inject =
        injectService.buildInject(
            injectorContract, "Resolve DNS " + hostname, "Resolve Domain Name " + hostname, true);
    inject.setTags(tags);
    InjectUtils.attachToScenario(inject, scenario);
    inject.setAssetGroups(assetGroups);
    // Add hostname in arguments of the inject to be set and used at execution on payload
    inject.setContent(inject.getContent().put(DYNAMIC_DNS_RESOLUTION_HOSTNAME_KEY, hostname));
    return inject;
  }

  /**
   * Create all injects by injector contract linked to a payload
   *
   * @param payload to find linked injector contracts
   * @param assetsFromGroupMap to set on inject
   * @param scenario to link injects on
   */
  private void createInjectsByInjectorContracts(
      TxCtx ctx,
      Payload payload,
      Map<AssetGroup, List<Endpoint>> assetsFromGroupMap,
      Scenario scenario) {
    if (isNotRunnable(payload)) {
      return;
    }
    Optional<InjectorContract> injectorContract =
        injectorContractRepository.findInjectorContractByPayload(payload);
    if (injectorContract.isEmpty()) {
      return;
    }

    Set<Tag> tags =
        tagService.findOrCreateTagsFromNames(ctx, new HashSet<>(Set.of(OPENCTI_TAG_NAME)));

    Inject injectToCreate =
        createInjectAndAssociateToScenario(
            payload.getName(),
            payload.getDescription(),
            injectorContract.get(),
            new ArrayList<>(assetsFromGroupMap.keySet()),
            scenario,
            tags);

    scenario.getInjects().add(injectToCreate);
    injectRepository.save(injectToCreate);
  }
}
