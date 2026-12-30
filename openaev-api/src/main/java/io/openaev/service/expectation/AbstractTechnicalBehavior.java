package io.openaev.service.expectation;

import static io.openaev.service.InjectExpectationUtils.*;
import static io.openaev.utils.AgentUtils.getActiveAgents;
import static io.openaev.utils.ExpectationSignatureUtils.convertToInjectExpectationSignatures;
import static io.openaev.utils.ExpectationUtils.*;
import static io.openaev.utils.inject_expectation_result.ExpectationResultBuilder.expireEmptyResults;
import static io.openaev.utils.inject_expectation_result.ExpectationResultBuilder.setUpFromCollectors;

import io.openaev.collectors.expectations_expiration_manager.config.ExpectationsExpirationManagerConfig;
import io.openaev.database.model.*;
import io.openaev.database.repository.InjectExpectationRepository;
import io.openaev.database.repository.InjectExpectationResultRepository;
import io.openaev.execution.ExecutableInject;
import io.openaev.expectation.ExpectationPropertiesConfig;
import io.openaev.expectation.ExpectationSignature;
import io.openaev.model.inject.form.Expectation;
import io.openaev.rest.collector.service.CollectorService;
import io.openaev.rest.inject.service.AssetToExecute;
import io.openaev.rest.inject.service.InjectService;
import io.openaev.service.InjectExpectationService;
import io.openaev.utils.ExpectationUtils;
import jakarta.annotation.Nullable;
import jakarta.annotation.Resource;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Shared behavior for technical expectations (detection/prevention/vulnerability). */
public abstract class AbstractTechnicalBehavior
    extends ExpectationBehavior<TechnicalInjectExpectation> {

  @Resource protected ExpectationPropertiesConfig expectationPropertiesConfig;

  protected final CollectorService collectorService;
  protected final InjectService injectService;
  protected final InjectExpectationRepository injectExpectationRepository;

  protected AbstractTechnicalBehavior(
      CollectorService collectorService,
      InjectService injectService,
      InjectExpectationRepository injectExpectationRepository,
      InjectExpectationResultRepository injectExpectationResultRepository) {
    super(injectExpectationResultRepository);
    this.collectorService = collectorService;
    this.injectService = injectService;
    this.injectExpectationRepository = injectExpectationRepository;
  }

  /** Builds the concrete technical expectation instance handled by this behavior. */
  protected abstract TechnicalInjectExpectation newTechnicalExpectation();

  /** {@inheritDoc} Builds an untargeted technical template carrying the expected platform types. */
  @Override
  public TechnicalInjectExpectation convertFormExpectationToBaseInjectExpectation(
      Expectation formExpectation, Exercise exercise, Inject inject) {
    TechnicalInjectExpectation expectation = newTechnicalExpectation();
    setCommonFields(
        expectation, formExpectation, exercise, inject, this.expectationPropertiesConfig);
    expectation.setExpectedSecurityPlatforms(formExpectation.getExpectedSecurityPlatformTypes());
    return expectation;
  }

  // -- INITIALIZE AND SAVE --

  /**
   * Creates and persists expectations for each asset target (agent → asset → asset-group). Results
   * and signatures are set on leaf expectations only (agent, or asset if agentless).
   *
   * <p>/!\ Does not support Caldera.
   */
  @Override
  public void initializeAndSaveInjectExpectationsFromExecutableInject(
      ExecutableInject executableInject,
      TechnicalInjectExpectation expectationTemplate,
      @Nullable String implantType) {

    if (!shouldInitializeExpectation(executableInject)) {
      return;
    }

    Inject inject = executableInject.getInjection().getInject();
    // Detection / prevention expectations can only ever be fulfilled by a security platform
    // collector. When none is able to answer this template's expected platforms, nothing could ever
    // fill the expectation, so instead of leaving it pending forever we still create the full tree
    // but resolve every leaf immediately as a definitive failure (score 0, failure label): nothing
    // can be detected/prevented when nothing is able to observe it. Vulnerability expectations are
    // fulfilled by the assessment injector itself (e.g. Nuclei), not a collector, so they never
    // take
    // this path (see requiresCollectorToInitialize).
    List<Collector> collectors = resolveCollectors(inject.getTenant().getId(), expectationTemplate);
    if (collectors.isEmpty() && skipsCreationWithoutCollector()) {
      return;
    }
    boolean requiresCollectorToInitialize = computeCollectorMissingAtInit(collectors);

    List<TechnicalInjectExpectation> allExpectations = new ArrayList<>();
    // Asset-group parents are created ONCE per distinct group, after every asset of the group has
    // been walked, and only for groups that produced at least one asset expectation. Building the
    // group parent inside the per-asset loop created one parent row per asset of the group (three
    // "Prevention" cards for a three-endpoint group), and every collector update then propagated
    // to all of them.
    Map<String, AssetGroup> assetGroupsToInitialize = new LinkedHashMap<>();

    // Executors pre-cache the resolved assets; direct callers (e.g. atomic testing, chaining)
    // may not, so fall back to resolving them from the inject.
    List<AssetToExecute> assetsToExecute = executableInject.getAssetsToExecute();
    if (assetsToExecute == null) {
      assetsToExecute = injectService.resolveAllAssetsToExecute(inject);
    }

    assetsToExecute.forEach(
        assetToExecute -> {
          List<Agent> activeAgents = getActiveAgents(assetToExecute.asset(), inject);

          if (activeAgents.isEmpty()
              && !isAgentlessAssetExpectationNecessary(assetToExecute.asset(), inject)) {
            return;
          }

          if (assetToExecute.isDirectlyLinkedToInject()) {
            activeAgents.forEach(
                agent -> {
                  allExpectations.add(
                      buildExpectationForTarget(
                          expectationTemplate, null, assetToExecute.asset(), agent));
                });
            allExpectations.add(
                buildExpectationForTarget(expectationTemplate, null, assetToExecute.asset(), null));
          }

          assetToExecute
              .assetGroups()
              .forEach(
                  assetGroup -> {
                    activeAgents.forEach(
                        agent -> {
                          allExpectations.add(
                              buildExpectationForTarget(
                                  expectationTemplate, assetGroup, assetToExecute.asset(), agent));
                        });
                    allExpectations.add(
                        buildExpectationForTarget(
                            expectationTemplate, assetGroup, assetToExecute.asset(), null));
                    assetGroupsToInitialize.putIfAbsent(assetGroup.getId(), assetGroup);
                  });
        });

    assetGroupsToInitialize
        .values()
        .forEach(
            assetGroup ->
                allExpectations.add(
                    buildExpectationForTarget(expectationTemplate, assetGroup, null, null)));

    allExpectations.stream()
        .filter(e -> !isAssetGroupExpectation(e))
        .filter(
            e ->
                isAgentExpectation(e) || isAgentlessAssetExpectationNecessary(e.getAsset(), inject))
        .forEach(
            e -> {
              // Pending per-collector result rows are seeded on AGENT leaves only. An agentless
              // leaf (AI target, endpoint scanned by an assessment injector such as Nuclei) is
              // answered by a single direct verdict written on the row itself: seeding placeholder
              // rows next to it means the first real verdict never completes the row
              // (computeLeafScore waits for every seeded source), while the expiration manager
              // skips agentless rows that already carry a result - so the expectation stays pending
              // forever. The expiration ordering guarantee still applies to an agentless leaf a
              // collector may answer: the expiration manager must stay a fallback that acts only
              // after the expected collectors had their poll cycles. Signatures are computed for
              // every leaf below.
              if (!requiresCollectorToInitialize) {
                if (isAgentExpectation(e)) {
                  initializeResults(e, collectors);
                } else {
                  guaranteeExpirationOrdering(e, collectors);
                }
              }
              String agentId = e.getAgent() != null ? e.getAgent().getId() : null;
              List<ExpectationSignature> expectationSignatures =
                  computeSignatures(
                      implantType,
                      inject.getId(),
                      e.getAsset(),
                      agentId,
                      injectService.getValueTargetedAssetMap(inject));
              e.setSignatures(convertToInjectExpectationSignatures(expectationSignatures, e));
            });
    if (requiresCollectorToInitialize) {
      allExpectations.forEach(
          e -> {
            e.setScore(FAILED_SCORE_VALUE);
            e.setCollectorMissingAtInit(true);
          });
    }
    injectExpectationRepository.saveAll(allExpectations);
  }

  private static TechnicalInjectExpectation buildExpectationForTarget(
      TechnicalInjectExpectation template,
      @Nullable AssetGroup assetGroup,
      Asset asset,
      @Nullable Agent agent) {
    TechnicalInjectExpectation expectation = template.clone();
    expectation.setAssetGroup(assetGroup);
    expectation.setAsset(asset);
    expectation.setAgent(agent);
    return expectation;
  }

  // --------- INITIALIZE RESULTS

  /** {@inheritDoc} Sets default results from collectors on leaf expectations. */
  @Override
  public void initializeResults(BaseInjectExpectation expectation) {
    initializeResults(
        expectation,
        filterCollectorsSupportingType(
            collectorService.securityPlatformCollectors(
                expectation.getInject().getTenant().getId()),
            expectation.getType()));
  }

  /** Batch-friendly variant reusing tenant collectors already loaded by the caller. */
  protected void initializeResults(BaseInjectExpectation expectation, List<Collector> collectors) {
    List<InjectExpectationResult> defaults = buildDefaultResults(expectation, collectors);
    if (!defaults.isEmpty()) {
      expectation.setResults(defaults);
    }
  }

  private List<Collector> resolveCollectors(
      String tenantId, TechnicalInjectExpectation expectation) {
    List<Collector> tenantCollectors =
        filterCollectorsSupportingType(
            collectorService.securityPlatformCollectors(tenantId), expectation.getType());
    return filterCollectorsForExpectation(
        tenantCollectors, expectation.getExpectedSecurityPlatforms());
  }

  private boolean computeCollectorMissingAtInit(List<Collector> resolvedCollectors) {
    return requiresCollectorToInitialize() && resolvedCollectors.isEmpty();
  }

  /**
   * Whether a security platform collector is required for this behavior to create expectations.
   * Detection / prevention are collector-fulfilled, so with no matching collector no expectation is
   * created. Vulnerability expectations are fulfilled by the assessment injector itself and
   * override this to {@code false}.
   */
  protected boolean requiresCollectorToInitialize() {
    return true;
  }

  /**
   * Whether no expectation is created when no collector can answer this template. Detection and
   * prevention fail instead (see {@link #requiresCollectorToInitialize()}).
   */
  protected boolean skipsCreationWithoutCollector() {
    return false;
  }

  /**
   * Provides the default result entries for leaf expectations: pending rows restricted to the
   * collectors matching the expectation's expected security platform types (empty/null = every
   * connected security platform), with the expiration floor guaranteeing that the real collectors
   * get to answer before the expiration manager - the same rules the legacy creation path applied.
   */
  protected List<InjectExpectationResult> buildDefaultResults(
      BaseInjectExpectation expectation, List<Collector> collectors) {
    if (!(expectation instanceof TechnicalInjectExpectation tech)) {
      return List.of();
    }
    guaranteeExpirationOrdering(tech, collectors);
    return setUpFromCollectors(collectors);
  }

  /**
   * Expiration ordering guarantee of a collector-fulfilled leaf: the expiration is raised to at
   * least two poll cycles of the collectors expected to answer it, so the expiration manager only
   * ever acts as a fallback. Applied with the pending rows on agent leaves ({@link
   * #buildDefaultResults}) and on its own on agentless leaves, which carry no placeholder.
   * Vulnerability expectations are answered by the assessment injector itself, not by a polling
   * collector, and override this to a no-op.
   */
  protected void guaranteeExpirationOrdering(
      TechnicalInjectExpectation leaf, List<Collector> collectors) {
    applyExpirationOrderingGuarantee(leaf, collectors);
  }

  // ----- END INITIALIZE

  // -- EXPIRATION --

  /**
   * Whether this behavior measures how a security platform reacts to the payload (detection,
   * prevention): a payload that never ran, or ran too late to be observed, then measures nothing
   * and its leaf is untested, not failed.
   */
  protected boolean measuresPayloadExecution() {
    return false;
  }

  /**
   * Whether a leaf is closed as untested at its expiration instead of receiving the expiration
   * verdict: nothing tested it, so the silence of its sources is no outcome. Read from {@link
   * TargetExecutionProof}.
   */
  protected boolean isUntestedAtExpiration(BaseInjectExpectation leaf) {
    return neverRanOnTarget(leaf)
        || (measuresPayloadExecution() && TargetExecutionProof.startedTooLate(leaf));
  }

  private boolean neverRanOnTarget(BaseInjectExpectation leaf) {
    return measuresPayloadExecution() && TargetExecutionProof.neverRanOnTarget(leaf);
  }

  /**
   * {@inheritDoc} A leaf {@link #isUntestedAtExpiration} names is closed as untested: no score,
   * status UNKNOWN, a result line naming why, left out of the parent rollup. The other leaves
   * receive the expiration verdict; one closed as untested earlier gets its untested lines back to
   * pending first, so the verdict replaces them. Untested is never final: called again once a proof
   * arrives, the leaf is scored.
   */
  @Override
  public List<? extends BaseInjectExpectation> expireLeaves(
      List<? extends BaseInjectExpectation> expectations, Collector collector) {
    List<BaseInjectExpectation> tested = new ArrayList<>();
    List<BaseInjectExpectation> untested = new ArrayList<>();
    expectations.stream()
        .filter(this::isLeaf)
        .forEach(leaf -> (isUntestedAtExpiration(leaf) ? untested : tested).add(leaf));
    tested.forEach(TargetExecutionProof::reopenUntestedResults);
    List<BaseInjectExpectation> expired = new ArrayList<>(super.expireLeaves(tested, collector));
    for (BaseInjectExpectation leaf : untested) {
      boolean neverRan = neverRanOnTarget(leaf);
      String reason =
          measuresPayloadExecution() && !neverRan
              ? BaseInjectExpectation.UNTESTED_RAN_TOO_LATE
              : TargetExecutionProof.untestedReason(leaf);
      if (neverRan) {
        TargetExecutionProof.withdrawNegativeAnswers(leaf, reason);
      }
      expireEmptyResults(leaf.getResults(), null, reason);
      addResultToLeaf(leaf, ExpectationVerdict.fromCollector(collector, null), reason);
      leaf.setScore(computeLeafScore(leaf));
      expired.add(leaf);
    }
    return expired;
  }

  /**
   * {@inheritDoc} The negative answers of the collectors become untested lines, so the leaf loses
   * its failed score and is left out of the parent rollup. A positive answer keeps the leaf as is,
   * and one received later scores it.
   */
  @Override
  public List<? extends BaseInjectExpectation> closeLeavesThatNeverRan(
      List<? extends BaseInjectExpectation> expectations) {
    List<BaseInjectExpectation> closed = new ArrayList<>();
    expectations.stream()
        .filter(this::isLeaf)
        .filter(this::neverRanOnTarget)
        .forEach(
            leaf -> {
              String reason = TargetExecutionProof.untestedReason(leaf);
              if (TargetExecutionProof.withdrawNegativeAnswers(leaf, reason)) {
                leaf.setScore(computeLeafScore(leaf));
                closed.add(leaf);
              }
            });
    return closed;
  }

  // -- END EXPIRATION

  /** {@inheritDoc} Rejects update on asset-group expectations level. */
  @Override
  public void throwIfCannotUpdateThisExpectation(BaseInjectExpectation expectation) {
    if (!(expectation instanceof TechnicalInjectExpectation tech)) {
      throw new IllegalArgumentException(
          "Cannot update expectation of type " + expectation.getClass().getSimpleName());
    }
    if (isAssetGroupExpectation(tech)) {
      throw new IllegalArgumentException("Not possible to update Asset Group directly");
    }
  }

  /** {@inheritDoc} Resolves to agent expectations, or the asset itself if agentless. */
  @Override
  public List<? extends BaseInjectExpectation> getLeaves(BaseInjectExpectation expectation) {
    if (!(expectation instanceof TechnicalInjectExpectation tech)) {
      return List.of();
    }
    if (isAgentExpectation(tech)) {
      return List.of(tech);
    }
    if (isAssetGroupExpectation(tech)) {
      return getAssetsExpectationsOfAssetGroup(tech).stream()
          .flatMap(asset -> getLeafExpectationsForAsset(asset).stream())
          .toList();
    }
    if (isAssetExpectation(tech)) {
      return getLeafExpectationsForAsset(tech);
    }
    return List.of();
  }

  /** Returns agent expectations for the asset, or the asset itself if agentless. */
  private List<TechnicalInjectExpectation> getLeafExpectationsForAsset(
      TechnicalInjectExpectation assetExpectation) {
    List<TechnicalInjectExpectation> agentExpectations =
        getAgentsExpectationsForAsset(assetExpectation);
    return agentExpectations.isEmpty() ? List.of(assetExpectation) : agentExpectations;
  }

  // -- RECOMPUTE PARENT SCORE --

  /**
   * The affected parents are the assets the expectations belong to (every row of an asset, one per
   * asset group it is targeted through), then the asset groups of those assets. A given asset group
   * recomputes all its assets, as its leaves are all affected.
   */
  @Override
  public List<TechnicalInjectExpectation> recomputeAffectedParents(
      Inject inject,
      BaseInjectExpectation.EXPECTATION_TYPE type,
      List<TechnicalInjectExpectation> expectations) {
    List<TechnicalInjectExpectation> expectationsOfInjectWithSameType =
        inject.getExpectations().stream()
            .filter(TechnicalInjectExpectation.class::isInstance)
            .map(TechnicalInjectExpectation.class::cast)
            .filter(e -> type.equals(e.getType()))
            .toList();

    // Affected assets: the asset of each agent or asset, every asset of each asset group
    Set<String> givenAssetGroupIds =
        expectations.stream()
            .filter(ExpectationUtils::isAssetGroupExpectation)
            .map(e -> e.getAssetGroup().getId())
            .collect(Collectors.toSet());
    Set<String> affectedAssetIds =
        Stream.concat(
                expectations.stream()
                    .filter(e -> e.getAsset() != null)
                    .map(e -> e.getAsset().getId()),
                expectationsOfInjectWithSameType.stream()
                    .filter(ExpectationUtils::isAssetExpectation)
                    .filter(
                        e ->
                            e.getAssetGroup() != null
                                && givenAssetGroupIds.contains(e.getAssetGroup().getId()))
                    .map(e -> e.getAsset().getId()))
            .collect(Collectors.toSet());

    // Affected asset groups: the given ones and those the affected assets are targeted through. An
    // asset targeted directly has no asset group
    Set<String> affectedAssetGroupIds =
        Stream.concat(
                givenAssetGroupIds.stream(),
                expectationsOfInjectWithSameType.stream()
                    .filter(ExpectationUtils::isAssetExpectation)
                    .filter(e -> e.getAssetGroup() != null)
                    .filter(e -> affectedAssetIds.contains(e.getAsset().getId()))
                    .map(e -> e.getAssetGroup().getId()))
            .collect(Collectors.toSet());

    Map<String, List<TechnicalInjectExpectation>> agentsByAssetId =
        expectationsOfInjectWithSameType.stream()
            .filter(ExpectationUtils::isAgentExpectation)
            .filter(e -> e.getAsset() != null)
            .collect(Collectors.groupingBy(e -> e.getAsset().getId()));
    Map<String, List<TechnicalInjectExpectation>> assetsByAssetGroupId =
        expectationsOfInjectWithSameType.stream()
            .filter(ExpectationUtils::isAssetExpectation)
            .filter(e -> e.getAssetGroup() != null)
            .collect(Collectors.groupingBy(e -> e.getAssetGroup().getId()));

    List<TechnicalInjectExpectation> updatedParents = new ArrayList<>();
    // Assets first: an asset group reads the scores of its assets
    expectationsOfInjectWithSameType.stream()
        .filter(ExpectationUtils::isAssetExpectation)
        .filter(asset -> affectedAssetIds.contains(asset.getAsset().getId()))
        .forEach(
            asset ->
                recomputeParent(
                        asset, agentsByAssetId.getOrDefault(asset.getAsset().getId(), List.of()))
                    .ifPresent(updatedParents::add));
    expectationsOfInjectWithSameType.stream()
        .filter(ExpectationUtils::isAssetGroupExpectation)
        .filter(group -> affectedAssetGroupIds.contains(group.getAssetGroup().getId()))
        .forEach(
            group ->
                recomputeParent(
                        group,
                        assetsByAssetGroupId.getOrDefault(group.getAssetGroup().getId(), List.of()))
                    .ifPresent(updatedParents::add));
    return updatedParents;
  }

  private Optional<TechnicalInjectExpectation> recomputeParent(
      TechnicalInjectExpectation parent, List<TechnicalInjectExpectation> children) {
    if (children.isEmpty()) {
      return Optional.empty();
    }
    // An untested child (a vulnerability leaf closed without proof that a test completed on its
    // target, or a detection or prevention leaf whose payload never ran) has no outcome:
    // the rollup reads the tested children only, and a parent whose children are all untested is
    // untested too, never "Not vulnerable" nor failed
    List<TechnicalInjectExpectation> testedChildren =
        children.stream().filter(child -> !child.isUntested()).toList();
    parent
        .getResults()
        .removeIf(
            r ->
                ExpectationsExpirationManagerConfig.COLLECTOR_ID.equals(r.getSourceId())
                    && BaseInjectExpectation.isUntestedResult(r.getResult()));
    if (testedChildren.isEmpty()) {
      parent.addResult(
          InjectExpectationResult.builder()
              .sourceId(ExpectationsExpirationManagerConfig.COLLECTOR_ID)
              .sourceType(InjectExpectationService.COLLECTOR)
              .sourceName(UNTESTED_SOURCE_NAME)
              .result(BaseInjectExpectation.UNTESTED_NO_TARGET_TESTED)
              .date(Instant.now())
              .build());
    }
    Double score =
        computeChildrenScore(
            parent.isExpectationGroup(), parent.getExpectedScore(), testedChildren);
    // A direct VULNERABLE verdict on the parent row comes from legacy data only (assessment
    // injectors such as Nuclei used to answer the asset / asset-group row itself): it must survive
    // the children rollup.
    parent.setScore(reconcileWithDirectVulnerableVerdict(parent, score));
    return Optional.of(parent);
  }

  private static final String UNTESTED_SOURCE_NAME = "Expectations Expiration Manager";

  // -- END RECOMPUTE PARENT SCORE

}
