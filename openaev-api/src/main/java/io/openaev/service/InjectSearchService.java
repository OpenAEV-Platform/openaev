package io.openaev.service;

import static io.openaev.database.criteria.GenericCriteria.countQuery;
import static io.openaev.database.model.InjectorContract.INJECTOR_CONTRACT_CONTENT;
import static io.openaev.utils.JpaUtils.createJoinArrayAggOnId;
import static io.openaev.utils.JpaUtils.createJoinArrayAggOnIdForJoin;
import static io.openaev.utils.pagination.PaginationUtils.buildPaginationCriteriaBuilder;
import static io.openaev.utils.pagination.SortUtilsCriteriaBuilder.toSortCriteriaBuilder;
import static java.util.Collections.emptyList;
import static java.util.Optional.ofNullable;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.database.raw.RawInjectExpectationIndexing;
import io.openaev.database.repository.AiTargetRepository;
import io.openaev.database.repository.AssetGroupRepository;
import io.openaev.database.repository.AssetRepository;
import io.openaev.database.repository.CommunicationRepository;
import io.openaev.database.repository.CommunicationRepository.InjectCommunicationsCount;
import io.openaev.database.repository.InjectExpectationRepository;
import io.openaev.database.repository.TeamRepository;
import io.openaev.database.specification.InjectSpecification;
import io.openaev.database.specification.SpecificationUtils;
import io.openaev.healthcheck.utils.HealthCheckUtils;
import io.openaev.rest.atomic_testing.form.InjectResultOutput;
import io.openaev.rest.atomic_testing.form.InjectStatusSimple;
import io.openaev.rest.atomic_testing.form.InjectorContractSimple;
import io.openaev.rest.atomic_testing.form.TargetSimple;
import io.openaev.rest.inject.output.InjectOutput;
import io.openaev.rest.payload.output.PayloadSimple;
import io.openaev.service.InjectVisibleStatusService.StoredStatus;
import io.openaev.utils.InjectContentUtils;
import io.openaev.utils.InjectExpectationResultUtils;
import io.openaev.utils.TargetType;
import io.openaev.utils.mapper.InjectExpectationMapper;
import io.openaev.utils.mapper.InjectMapper;
import io.openaev.utils.pagination.SearchPaginationInput;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.Tuple;
import jakarta.persistence.TypedQuery;
import jakarta.persistence.criteria.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;

@RequiredArgsConstructor
@Service
@Slf4j
public class InjectSearchService {

  private final InjectExpectationRepository injectExpectationRepository;
  private final TeamRepository teamRepository;
  private final UserService userService;
  // Lazy: PermissionService is built from the inject services.
  private final ObjectProvider<PermissionService> permissionServiceProvider;
  private final AssetRepository assetRepository;
  private final AssetGroupRepository assetGroupRepository;
  private final AiTargetRepository aiTargetRepository;
  private final CommunicationRepository communicationRepository;
  private final InjectVisibleStatusService injectVisibleStatusService;

  private final InjectMapper injectMapper;
  private final InjectExpectationMapper injectExpectationMapper;

  private final HealthCheckUtils healthCheckUtils;

  @PersistenceContext private EntityManager entityManager;

  // -- LIST INJECTOUTPUT --

  public List<InjectOutput> injects(Specification<Inject> specification) {
    CriteriaBuilder cb = this.entityManager.getCriteriaBuilder();

    CriteriaQuery<Tuple> cq = cb.createTupleQuery();
    Root<Inject> injectRoot = cq.from(Inject.class);
    selectForInject(cb, cq, injectRoot, new HashMap<>());

    // -- Text Search and Filters --
    if (specification != null) {
      Predicate predicate = specification.toPredicate(injectRoot, cq, cb);
      if (predicate != null) {
        cq.where(predicate);
      }
    }

    // -- Sorting --
    cq.orderBy(cb.asc(injectRoot.get("dependsDuration")));

    // Type Query
    TypedQuery<Tuple> query = this.entityManager.createQuery(cq);

    // -- EXECUTION --
    return execInject(query);
  }

  // -- PAGE INJECT OUTPUT --
  public Page<InjectOutput> injects(
      Specification<Inject> specification,
      Specification<Inject> specificationCount,
      Pageable pageable,
      Map<String, Join<Base, Base>> joinMap) {
    CriteriaBuilder cb = this.entityManager.getCriteriaBuilder();

    CriteriaQuery<Tuple> cq = cb.createTupleQuery();
    Root<Inject> injectRoot = cq.from(Inject.class);
    selectForInject(cb, cq, injectRoot, joinMap);

    // -- Text Search and Filters --
    if (specification != null) {
      Predicate predicate = specification.toPredicate(injectRoot, cq, cb);
      if (predicate != null) {
        cq.where(predicate);
      }
    }

    // -- Sorting --
    List<Order> orders = toSortCriteriaBuilder(cb, injectRoot, pageable.getSort());
    cq.orderBy(orders);

    // Type Query
    TypedQuery<Tuple> query = this.entityManager.createQuery(cq);

    // -- Pagination --
    query.setFirstResult((int) pageable.getOffset());
    query.setMaxResults(pageable.getPageSize());

    // -- EXECUTION --
    List<InjectOutput> injects = execInject(query);

    // -- Count Query --
    Long total = countQuery(cb, this.entityManager, Inject.class, specificationCount);

    return new PageImpl<>(injects, pageable, total);
  }

  private void selectForInject(
      CriteriaBuilder cb,
      CriteriaQuery<Tuple> cq,
      Root<Inject> injectRoot,
      Map<String, Join<Base, Base>> joinMap) {
    // Joins
    Join<Base, Base> injectExerciseJoin = injectRoot.join("exercise", JoinType.LEFT);
    joinMap.put("exercise", injectExerciseJoin);

    Join<Base, Base> injectScenarioJoin = injectRoot.join("scenario", JoinType.LEFT);
    joinMap.put("scenario", injectScenarioJoin);

    Join<Base, Base> injectorContractJoin = injectRoot.join("injectorContract", JoinType.LEFT);
    joinMap.put("injectorContract", injectorContractJoin);

    Join<Base, Base> payloadJoin = injectorContractJoin.join("payload", JoinType.LEFT);
    joinMap.put("payload", payloadJoin);

    Join<Base, Base> injectorJoin =
        injectorContractJoin.join("injectorLinks", JoinType.LEFT).join("injector", JoinType.LEFT);
    joinMap.put("injector", injectorJoin);

    Join<Base, Base> injectDependency = injectRoot.join("dependsOn", JoinType.LEFT);
    joinMap.put("dependsOn", injectDependency);

    // Array aggregations
    Expression<String[]> tagIdsExpression = createJoinArrayAggOnId(cb, injectRoot, "tags");
    Expression<String[]> teamIdsExpression = createJoinArrayAggOnId(cb, injectRoot, "teams");
    Expression<String[]> assetIdsExpression = createJoinArrayAggOnId(cb, injectRoot, "assets");
    Expression<String[]> assetGroupIdsExpression =
        createJoinArrayAggOnId(cb, injectRoot, "assetGroups");
    Expression<String[]> secretReferenceIdsExpression =
        createJoinArrayAggOnId(cb, injectRoot, "secretReferences");
    Expression<String[]> domainsContractIdExpression =
        createJoinArrayAggOnIdForJoin(cb, injectorContractJoin, "domains");

    // SELECT
    cq.multiselect(
        injectRoot.get("id").alias("inject_id"),
        injectRoot.get("title").alias("inject_title"),
        injectRoot.get("enabled").alias("inject_enabled"),
        injectRoot.get("updatedAt").alias("inject_updated_at"),
        injectRoot.get("content").alias("inject_content"),
        injectRoot.get("allTeams").alias("inject_all_teams"),
        injectExerciseJoin.get("id").alias("inject_exercise"),
        injectScenarioJoin.get("id").alias("inject_scenario"),
        injectRoot.get("dependsDuration").alias("inject_depends_duration"),
        injectorContractJoin.alias("inject_injector_contract"),
        tagIdsExpression.alias("inject_tags"),
        teamIdsExpression.alias("inject_teams"),
        assetIdsExpression.alias("inject_assets"),
        assetGroupIdsExpression.alias("inject_asset_groups"),
        secretReferenceIdsExpression.alias("inject_secret_references"),
        injectorJoin.get("type").alias("inject_type"),
        domainsContractIdExpression.alias("injector_contract_domains"),
        injectDependency.alias("inject_depends_on"));

    // GROUP BY: the contract is selected whole, so grouping by the join expands to all its
    // columns. Its primary key alone is not enough once the table is tenant-active, because the
    // inspector then joins a derived table, which carries no key to derive the other columns from.
    cq.groupBy(
        Arrays.asList(
            injectRoot.get("id"),
            injectExerciseJoin.get("id"),
            injectScenarioJoin.get("id"),
            injectorContractJoin,
            injectorJoin.get("id"),
            injectorJoin.get("type"),
            injectDependency.get("id")));
  }

  private List<InjectOutput> execInject(TypedQuery<Tuple> query) {
    List<InjectOutput> injects = mapInjects(query);
    setCommunicationsNumbers(injects);
    return injects;
  }

  private void setCommunicationsNumbers(List<InjectOutput> injects) {
    if (injects.isEmpty()) {
      return;
    }
    Set<String> injectIds = injects.stream().map(InjectOutput::getId).collect(Collectors.toSet());
    Map<String, InjectCommunicationsCount> countsByInject =
        communicationRepository.countByInjectIds(injectIds).stream()
            .collect(Collectors.toMap(InjectCommunicationsCount::getInjectId, count -> count));
    injects.forEach(
        inject -> {
          InjectCommunicationsCount count = countsByInject.get(inject.getId());
          inject.setCommunicationsNumber(count == null ? 0L : count.getCommunicationsNumber());
          inject.setCommunicationsNotAckNumber(
              count == null ? 0L : count.getCommunicationsNotAckNumber());
        });
  }

  private List<InjectOutput> mapInjects(TypedQuery<Tuple> query) {
    return query.getResultList().stream()
        .map(
            tuple -> {
              Inject inject = new Inject();
              inject.setId(tuple.get("inject_id", String.class));
              inject.setTitle(tuple.get("inject_title", String.class));
              inject.setEnabled(tuple.get("inject_enabled", Boolean.class));
              inject.setUpdatedAt(tuple.get("inject_updated_at", Instant.class));
              inject.setContent(tuple.get("inject_content", ObjectNode.class));
              inject.setAllTeams(tuple.get("inject_all_teams", Boolean.class));
              inject.setExercise(
                  ofNullable(tuple.get("inject_exercise", String.class))
                      .map(
                          id -> {
                            Exercise exercise = new Exercise();
                            exercise.setId(id);
                            return exercise;
                          })
                      .orElse(null));
              inject.setScenario(
                  ofNullable(tuple.get("inject_scenario", String.class))
                      .map(
                          id -> {
                            Scenario scenario = new Scenario();
                            scenario.setId(id);
                            return scenario;
                          })
                      .orElse(null));
              inject.setDependsDuration(tuple.get("inject_depends_duration", Long.class));
              inject.setInjectorContract(
                  tuple.get("inject_injector_contract", InjectorContract.class));
              inject.setTags(
                  ofNullable(tuple.get("inject_tags", String[].class))
                      .map(
                          ids ->
                              Arrays.stream(ids)
                                  .map(
                                      id -> {
                                        Tag tag = new Tag();
                                        tag.setId(id);
                                        return tag;
                                      })
                                  .collect(Collectors.toSet()))
                      .orElse(new HashSet<>()));
              inject.setTeams(
                  ofNullable(tuple.get("inject_teams", String[].class))
                      .map(
                          ids ->
                              Arrays.stream(ids)
                                  .map(
                                      id -> {
                                        Team team = new Team();
                                        team.setId(id);
                                        return team;
                                      })
                                  .collect(Collectors.toList()))
                      .orElse(new ArrayList<>()));
              inject.setAssets(
                  ofNullable(tuple.get("inject_assets", String[].class))
                      .map(
                          ids ->
                              Arrays.stream(ids)
                                  .map(
                                      id -> {
                                        Asset asset = new Asset();
                                        asset.setId(id);
                                        return asset;
                                      })
                                  .collect(Collectors.toList()))
                      .orElse(new ArrayList<>()));
              inject.setAssetGroups(
                  ofNullable(tuple.get("inject_asset_groups", String[].class))
                      .map(
                          ids ->
                              Arrays.stream(ids)
                                  .map(
                                      id -> {
                                        AssetGroup assetGroup = new AssetGroup();
                                        assetGroup.setId(id);
                                        return assetGroup;
                                      })
                                  .collect(Collectors.toList()))
                      .orElse(new ArrayList<>()));
              // The timeline sends this light inject back on drag / reconnect: omitting the
              // secret references would wipe them from the inject on the next update.
              inject.setSecretReferences(
                  ofNullable(tuple.get("inject_secret_references", String[].class))
                      .map(
                          ids ->
                              Arrays.stream(ids)
                                  .distinct()
                                  .map(
                                      id -> {
                                        SecretReference secretReference = new SecretReference();
                                        secretReference.setId(id);
                                        return secretReference;
                                      })
                                  .collect(Collectors.toList()))
                      .orElse(new ArrayList<>()));
              inject.setDependsOn(
                  tuple.get("inject_depends_on", InjectDependency.class) != null
                      ? new ArrayList<>(
                          List.of(tuple.get("inject_depends_on", InjectDependency.class)))
                      : null);
              // Check only for content checks because this result is only used to display the
              // inject list on scenario
              return injectMapper.toInjectOutput(inject, healthCheckUtils.runContentChecks(inject));
            })
        .toList();
  }

  // -- PAGE INJECT SEARCH --
  public Page<InjectResultOutput> getPageOfInjectResults(
      String exerciseId, @Valid SearchPaginationInput searchPaginationInput) {
    Map<String, Join<Base, Base>> joinMap = new HashMap<>();

    Specification<Inject> customSpec =
        Specification.<Inject>unrestricted()
            .and(
                (root, query, cb) -> {
                  Predicate predicate = cb.conjunction();
                  predicate =
                      cb.and(predicate, cb.equal(root.get("exercise").get("id"), exerciseId));
                  return predicate;
                });

    return buildPaginationCriteriaBuilder(
        (Specification<Inject> specification,
            Specification<Inject> specificationCount,
            Pageable pageable) ->
            injectResults(
                customSpec.and(specification),
                customSpec.and(specificationCount),
                pageable,
                joinMap),
        searchPaginationInput,
        Inject.class,
        joinMap);
  }

  // -- "INJECTS PLAYED" SEARCHES (entity detail pages) --
  //
  // Search every inject that concerns a given entity, whatever the inject scope (atomic testing
  // or simulation inject) and targeting mode (configured targeting or the execution evidence left
  // by the expectations persisted when the inject was played). Scenario template injects are
  // excluded: they are never played themselves. Each targetsXxx specification covers the same
  // population the posture/expectation KPIs of the page are computed from, keeping the "Injects
  // played" list consistent with the expectation counters. Results are restricted by the caller's
  // grants (OBSERVER or higher).

  public Page<InjectResultOutput> getPageOfInjectResultsForAsset(
      @NotNull final TxCtx ctx,
      @NotBlank final String assetId,
      @Valid SearchPaginationInput searchPaginationInput) {
    return getPageOfInjectResultsForTarget(
        InjectSpecification.targetsAsset(assetId),
        readableInEachTenant(ctx),
        searchPaginationInput);
  }

  public Page<InjectResultOutput> getPageOfInjectResultsForAssetGroup(
      @NotNull final TxCtx ctx,
      @NotBlank final String assetGroupId,
      @Valid SearchPaginationInput searchPaginationInput) {
    return getPageOfInjectResultsForTarget(
        InjectSpecification.targetsAssetGroup(assetGroupId),
        readableInEachTenant(ctx),
        searchPaginationInput);
  }

  public Page<InjectResultOutput> getPageOfInjectResultsForTeam(
      @NotNull final TxCtx ctx,
      @NotBlank final String teamId,
      @Valid SearchPaginationInput searchPaginationInput) {
    return getPageOfInjectResultsForTarget(
        InjectSpecification.targetsTeam(teamId), readableInEachTenant(ctx), searchPaginationInput);
  }

  public Page<InjectResultOutput> getPageOfInjectResultsForPlayer(
      @NotNull final TxCtx ctx,
      @NotBlank final String userId,
      @Valid SearchPaginationInput searchPaginationInput) {
    return getPageOfInjectResultsForTarget(
        InjectSpecification.targetsPlayer(userId),
        readableInEachTenant(ctx),
        searchPaginationInput);
  }

  public Page<InjectResultOutput> getPageOfInjectResultsForOrganization(
      @NotNull final TxCtx ctx,
      @NotBlank final String organizationId,
      @Valid SearchPaginationInput searchPaginationInput) {
    return getPageOfInjectResultsForTarget(
        InjectSpecification.targetsOrganization(organizationId),
        readableInEachTenant(ctx),
        searchPaginationInput);
  }

  /**
   * The injects the caller reads: every inject of a tenant where it holds the access right, and the
   * injects of the resources it holds a grant on.
   */
  private Specification<Inject> readableInEachTenant(TxCtx ctx) {
    User currentUser = userService.currentUser();
    return permissionServiceProvider
        .getObject()
        .filterInEachTenant(
            ctx,
            currentUser,
            InjectSearchService::canAccessEveryInject,
            accessRight ->
                SpecificationUtils.hasGrantAccess(
                    currentUser.getId(), false, accessRight, Grant.GRANT_TYPE.OBSERVER));
  }

  private static boolean canAccessEveryInject(User user) {
    return user.isAdminOrBypass() || user.getCapabilities().contains(Capability.ACCESS_ASSESSMENT);
  }

  private Page<InjectResultOutput> getPageOfInjectResultsForTarget(
      Specification<Inject> targetScope,
      Specification<Inject> readable,
      SearchPaginationInput searchPaginationInput) {
    Map<String, Join<Base, Base>> joinMap = new HashMap<>();

    Specification<Inject> customSpec =
        Specification.<Inject>unrestricted()
            .and((root, query, cb) -> cb.isNull(root.get("scenario")))
            .and(targetScope)
            .and(readable);

    return buildPaginationCriteriaBuilder(
        (Specification<Inject> specification,
            Specification<Inject> specificationCount,
            Pageable pageable) ->
            injectResults(
                customSpec.and(specification),
                customSpec.and(specificationCount),
                pageable,
                joinMap),
        searchPaginationInput,
        Inject.class,
        joinMap);
  }

  public Page<InjectResultOutput> injectResults(
      Specification<Inject> specification,
      Specification<Inject> specificationCount,
      Pageable pageable,
      Map<String, Join<Base, Base>> joinMap) {

    // Prepare query and execute
    CriteriaBuilder cb = entityManager.getCriteriaBuilder();
    List<InjectResultOutput> injects = executeInjectQuery(cb, specification, pageable, joinMap);

    // Fetch related data for injects
    setComputedAttribute(injects);

    long totalCount = countQuery(cb, entityManager, Inject.class, specificationCount);
    return new PageImpl<>(injects, pageable, totalCount);
  }

  // -- LIST INJECTRESUTLOUTPUT --
  public List<InjectResultOutput> getListOfInjectResults(String exerciseId) {
    // Create specification for filtering by exerciseId
    Specification<Inject> specification =
        Specification.<Inject>unrestricted()
            .and((root, query, cb) -> cb.equal(root.get("exercise").get("id"), exerciseId));

    // Prepare query and execute
    CriteriaBuilder cb = entityManager.getCriteriaBuilder();
    Sort sort = Sort.by(Sort.Order.desc("updatedAt"));
    Pageable pageable = PageRequest.of(0, Integer.MAX_VALUE, sort);
    List<InjectResultOutput> injects =
        executeInjectQuery(cb, specification, pageable, new HashMap<>());

    setComputedAttribute(injects);
    return injects;
  }

  // -- UTILS --
  private List<InjectResultOutput> executeInjectQuery(
      CriteriaBuilder cb,
      Specification<Inject> specification,
      Pageable pageable,
      Map<String, Join<Base, Base>> joinMap) {
    CriteriaQuery<Tuple> cq = cb.createTupleQuery();
    Root<Inject> injectRoot = cq.from(Inject.class);

    // Select the injects with possible joins
    selectForInjects(cb, cq, injectRoot, joinMap);

    // Apply filters if any
    if (specification != null) {
      Predicate predicate = specification.toPredicate(injectRoot, cq, cb);
      if (predicate != null) {
        cq.where(predicate);
      }
    }

    // Apply sorting based on Pageable
    List<Order> orders = toSortCriteriaBuilder(cb, injectRoot, pageable.getSort());
    cq.orderBy(orders);

    // Execute the query with pagination
    TypedQuery<Tuple> query = entityManager.createQuery(cq);
    query.setFirstResult((int) pageable.getOffset());
    query.setMaxResults(pageable.getPageSize());

    return execInjects(query);
  }

  private void setComputedAttribute(List<InjectResultOutput> injects) {
    // Fetch related data for injects
    Set<String> injectIds =
        injects.stream()
            .map(InjectResultOutput::getId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());

    if (!injectIds.isEmpty()) {
      Map<String, List<Object[]>> teamMap = fetchRelatedTargets(injectIds, "teams");
      Map<String, List<Object[]>> assetMap = fetchRelatedTargets(injectIds, "assets");
      Map<String, List<Object[]>> assetGroupMap = fetchRelatedTargets(injectIds, "assetGroups");
      Map<String, List<Object[]>> manualMap = buildManualTargetMap(injects);
      Map<String, List<Object[]>> aiTargetMap = buildAiTargetMap(injects);
      Map<String, List<RawInjectExpectationIndexing>> expectationMap = fetchExpectations(injectIds);

      // Map results to InjectResultOutput and set targets
      mapResultsToInjects(
          injects, teamMap, assetMap, assetGroupMap, manualMap, aiTargetMap, expectationMap);
      applyVisibleStatuses(injects);
    }
  }

  /** The status read from the status row is over every agent: show the reader's instead. */
  private void applyVisibleStatuses(List<InjectResultOutput> injects) {
    Map<String, StoredStatus> storedByInjectId = new HashMap<>();
    for (InjectResultOutput inject : injects) {
      InjectStatusSimple status = inject.getStatus();
      if (status != null && status.getId() != null) {
        storedByInjectId.put(
            inject.getId(),
            new StoredStatus(
                ExecutionStatus.fromName(status.getName()), status.getExpectedAgentCount()));
      }
    }
    Map<String, ExecutionStatus> visibleByInjectId =
        injectVisibleStatusService.visibleStatuses(storedByInjectId);
    for (InjectResultOutput inject : injects) {
      ExecutionStatus visible = visibleByInjectId.get(inject.getId());
      if (visible != null) {
        inject.getStatus().setName(visible.name());
      }
    }
  }

  public Map<String, List<Object[]>> fetchRelatedTargets(Set<String> injectIds, String targetType) {
    if (injectIds == null || injectIds.isEmpty()) {
      return new HashMap<>();
    }

    Optional<List<Object[]>> data;
    switch (targetType) {
      case "teams":
        data = ofNullable(teamRepository.teamsByInjectIds(injectIds));
        break;
      case "assets":
        data = ofNullable(assetRepository.assetsByInjectIds(injectIds));
        break;
      case "assetGroups":
        data = ofNullable(assetGroupRepository.assetGroupsByInjectIds(injectIds));
        break;
      default:
        throw new IllegalArgumentException("Unknown data type: " + targetType);
    }
    if (data.isEmpty()) {
      return new HashMap<>();
    }

    return data.orElse(emptyList()).stream()
        .filter(Objects::nonNull)
        .filter(row -> 0 < row.length && row[0] != null) // [0]: id
        .collect(Collectors.groupingBy(row -> (String) row[0]));
  }

  private Map<String, List<RawInjectExpectationIndexing>> fetchExpectations(Set<String> injectIds) {
    if (injectIds == null || injectIds.isEmpty()) {
      return new HashMap<>();
    }

    return ofNullable(injectExpectationRepository.rawForComputeGlobalByInjectIds(injectIds))
        .orElse(emptyList())
        .stream()
        .filter(Objects::nonNull)
        .collect(Collectors.groupingBy(RawInjectExpectationIndexing::getInject_id));
  }

  private Map<String, List<Object[]>> buildManualTargetMap(List<InjectResultOutput> injects) {
    Map<String, List<Object[]>> result = new HashMap<>();
    for (InjectResultOutput inject : injects) {
      if (inject.getId() == null || inject.getContent() == null) {
        continue;
      }
      // Key parsing shared with ExerciseMapper#contentTargetsByExerciseIds via InjectContentUtils.
      InjectContentUtils.contentManualTarget(inject.getContent())
          .ifPresent(
              value ->
                  result.put(
                      inject.getId(),
                      List.<Object[]>of(new Object[] {inject.getId(), value, value})));
    }
    return result;
  }

  /**
   * Resolve the AI target referenced from each inject's content ({@code ai_target} key) into a
   * target row {@code [injectId, assetId, assetName]}. AI targets are not a JPA relation on the
   * inject (unlike endpoints / asset groups which live in {@code injects_assets}); they are a
   * content reference, so the plain {@code assetsByInjectIds} join never surfaces them and the list
   * "Target" column would otherwise stay empty for AI-target injects. Mirrors {@link
   * AiTargetSearchAdaptor} which powers the atomic-testing detail "AI targets" panel. Asset-group
   * mode AI targets already surface through the asset-group chip, so only the direct content
   * reference is resolved here.
   */
  private Map<String, List<Object[]>> buildAiTargetMap(List<InjectResultOutput> injects) {
    // injectId -> referenced AI target id (from content)
    Map<String, String> injectToAiTargetId = new HashMap<>();
    for (InjectResultOutput inject : injects) {
      if (inject.getId() == null || inject.getContent() == null) {
        continue;
      }
      InjectContentUtils.contentAiTargetId(inject.getContent())
          .ifPresent(aiTargetId -> injectToAiTargetId.put(inject.getId(), aiTargetId));
    }
    if (injectToAiTargetId.isEmpty()) {
      return new HashMap<>();
    }

    // Single category-scoped lookup for every referenced AI target, then map id -> name.
    Map<String, String> aiTargetNameById =
        aiTargetRepository
            .findAiTargetsByIds(List.copyOf(new HashSet<>(injectToAiTargetId.values())))
            .stream()
            .collect(Collectors.toMap(Asset::getId, Asset::getName));

    Map<String, List<Object[]>> result = new HashMap<>();
    injectToAiTargetId.forEach(
        (injectId, aiTargetId) -> {
          String name = aiTargetNameById.get(aiTargetId);
          if (name != null) {
            result.put(
                injectId,
                List.<Object[]>of(
                    new Object[] {injectId, aiTargetId, name, AssetCategory.AI_TARGET.name()}));
          }
        });
    return result;
  }

  private void mapResultsToInjects(
      List<InjectResultOutput> injects,
      Map<String, List<Object[]>> teamMap,
      Map<String, List<Object[]>> assetMap,
      Map<String, List<Object[]>> assetGroupMap,
      Map<String, List<Object[]>> manualMap,
      Map<String, List<Object[]>> aiTargetMap,
      Map<String, List<RawInjectExpectationIndexing>> expectationMap) {

    for (InjectResultOutput inject : injects) {
      if (inject.getId() != null) {
        // Set global score (expectations)
        inject.setExpectationResultByTypes(
            injectExpectationMapper.extractExpectationResults(
                inject.getContent(),
                expectationMap.getOrDefault(inject.getId(), emptyList()),
                InjectExpectationResultUtils::getScoresFromRaw));

        // Set targets (teams, assets, asset groups, manual IP/hostname and AI target from content)
        List<TargetSimple> allTargets =
            Stream.of(
                    injectMapper.toTargetSimple(
                        teamMap.getOrDefault(inject.getId(), emptyList()), TargetType.TEAMS),
                    injectMapper.toTargetSimple(
                        assetMap.getOrDefault(inject.getId(), emptyList()), TargetType.ASSETS),
                    injectMapper.toTargetSimple(
                        assetGroupMap.getOrDefault(inject.getId(), emptyList()),
                        TargetType.ASSETS_GROUPS),
                    injectMapper.toTargetSimple(
                        manualMap.getOrDefault(inject.getId(), emptyList()), TargetType.MANUAL),
                    injectMapper.toTargetSimple(
                        aiTargetMap.getOrDefault(inject.getId(), emptyList()),
                        TargetType.AI_TARGETS))
                .flatMap(List::stream)
                .toList();

        inject.getTargets().addAll(allTargets);
      }
    }
  }

  private void selectForInjects(
      CriteriaBuilder cb,
      CriteriaQuery<Tuple> cq,
      Root<Inject> injectRoot,
      Map<String, Join<Base, Base>> joinMap) {
    // Joins
    Join<Base, Base> injectorContractJoin = injectRoot.join("injectorContract", JoinType.LEFT);
    joinMap.put("injectorContract", injectorContractJoin);

    Join<Base, Base> injectorJoin =
        injectorContractJoin.join("injectorLinks", JoinType.LEFT).join("injector", JoinType.LEFT);
    joinMap.put("injector", injectorJoin);

    Join<Base, Base> payloadJoin = injectorContractJoin.join("payload", JoinType.LEFT);
    joinMap.put("payload", payloadJoin);

    Join<Base, Base> collectorTypeJoin =
        payloadJoin.join("identity", JoinType.LEFT).join("collectorType", JoinType.LEFT);
    joinMap.put("collectorType", collectorTypeJoin);

    Join<Base, Base> statusJoin = injectRoot.join("status", JoinType.LEFT);
    joinMap.put("status", statusJoin);

    Join<Base, Base> exerciseJoin = injectRoot.join("exercise", JoinType.LEFT);
    joinMap.put("exercise", exerciseJoin);

    // Array aggregations
    Expression<String[]> teamIdsExpression = createJoinArrayAggOnId(cb, injectRoot, "teams");
    Expression<String[]> assetIdsExpression = createJoinArrayAggOnId(cb, injectRoot, "assets");
    Expression<String[]> assetGroupIdsExpression =
        createJoinArrayAggOnId(cb, injectRoot, "assetGroups");
    Expression<String[]> domainsContractIdExpression =
        createJoinArrayAggOnIdForJoin(cb, injectorContractJoin, "domains");

    // SELECT
    cq.multiselect(
        injectRoot.get("id").alias("inject_id"),
        injectRoot.get("title").alias("inject_title"),
        injectRoot.get("enabled").alias("inject_enabled"),
        injectRoot.get("updatedAt").alias("inject_updated_at"),
        injectRoot.get("content").alias("inject_content"),
        injectorJoin.get("type").alias("inject_type"),
        injectorContractJoin.get("compositeId").get("id").alias("injector_contract_id"),
        injectorContractJoin.get("content").alias(INJECTOR_CONTRACT_CONTENT),
        injectorContractJoin.get("convertedContent").alias("convertedContent"),
        injectorContractJoin.get("platforms").alias("injector_contract_platforms"),
        injectorContractJoin.get("labels").alias("injector_contract_labels"),
        payloadJoin.get("id").alias("payload_id"),
        payloadJoin.get("type").alias("payload_type"),
        collectorTypeJoin.get("name").alias("payload_collector_type"),
        statusJoin.get("id").alias("status_id"),
        statusJoin.get("name").alias("status_name"),
        statusJoin.get("trackingSentDate").alias("status_tracking_sent_date"),
        statusJoin.get("expectedAgentCount").alias("status_expected_agent_count"),
        exerciseJoin.get("id").alias("inject_exercise_id"),
        teamIdsExpression.alias("inject_teams"),
        assetIdsExpression.alias("inject_assets"),
        domainsContractIdExpression.alias("injector_contract_domains"),
        assetGroupIdsExpression.alias("inject_asset_groups"));

    // GROUP BY: every projected contract column is grouped, not only the primary key, because
    // once the table is tenant-active the inspector joins a derived table, which carries no key
    // to derive the other columns from.
    cq.groupBy(
        Arrays.asList(
            injectRoot.get("id"),
            injectorContractJoin.get("compositeId"),
            injectorContractJoin.get("content"),
            injectorContractJoin.get("platforms"),
            injectorContractJoin.get("labels"),
            injectorJoin.get("id"),
            injectorJoin.get("type"),
            payloadJoin.get("id"),
            payloadJoin.get("type"),
            collectorTypeJoin.get("name"),
            statusJoin.get("id"),
            exerciseJoin.get("id")));
  }

  private List<InjectResultOutput> execInjects(TypedQuery<Tuple> query) {
    return query.getResultList().stream()
        .map(
            tuple -> {
              InjectStatusSimple injectStatus = null;
              ExecutionStatus status = tuple.get("status_name", ExecutionStatus.class);
              if (status != null) {
                injectStatus =
                    InjectStatusSimple.builder()
                        .id(tuple.get("status_id", String.class))
                        .name(status.name())
                        .trackingSentDate(tuple.get("status_tracking_sent_date", Instant.class))
                        .expectedAgentCount(tuple.get("status_expected_agent_count", Integer.class))
                        .build();
              } else {
                injectStatus = InjectStatusSimple.builder().build();
              }

              PayloadSimple payloadSimple = null;
              String payloadId = tuple.get("payload_id", String.class);
              if (payloadId != null) {
                payloadSimple =
                    PayloadSimple.builder()
                        .id(payloadId)
                        .type(tuple.get("payload_type", String.class))
                        .collectorType(tuple.get("payload_collector_type", String.class))
                        .build();
              }

              InjectorContractSimple injectorContractSimple = null;
              String injectorContractId = tuple.get("injector_contract_id", String.class);
              if (injectorContractId != null) {
                injectorContractSimple =
                    InjectorContractSimple.builder()
                        .id(injectorContractId)
                        .content(tuple.get(INJECTOR_CONTRACT_CONTENT, String.class))
                        .convertedContent(tuple.get("convertedContent", ObjectNode.class))
                        .platforms(
                            tuple.get(
                                "injector_contract_platforms", Endpoint.PLATFORM_TYPE[].class))
                        .payload(payloadSimple)
                        .domains(tuple.get("injector_contract_domains", String[].class))
                        .labels(tuple.get("injector_contract_labels", Map.class))
                        .build();
              }

              InjectResultOutput injectResultOutput = new InjectResultOutput();
              injectResultOutput.setId(tuple.get("inject_id", String.class));
              injectResultOutput.setTitle(tuple.get("inject_title", String.class));
              injectResultOutput.setEnabled(tuple.get("inject_enabled", Boolean.class));
              injectResultOutput.setContent(tuple.get("inject_content", ObjectNode.class));
              injectResultOutput.setUpdatedAt(tuple.get("inject_updated_at", Instant.class));
              injectResultOutput.setInjectType(tuple.get("inject_type", String.class));
              injectResultOutput.setInjectorContract(injectorContractSimple);
              injectResultOutput.setStatus(injectStatus);
              injectResultOutput.setTeamIds(tuple.get("inject_teams", String[].class));
              injectResultOutput.setAssetIds(tuple.get("inject_assets", String[].class));
              injectResultOutput.setAssetGroupIds(tuple.get("inject_asset_groups", String[].class));
              injectResultOutput.setExerciseId(tuple.get("inject_exercise_id", String.class));

              return injectResultOutput;
            })
        .toList();
  }
}
