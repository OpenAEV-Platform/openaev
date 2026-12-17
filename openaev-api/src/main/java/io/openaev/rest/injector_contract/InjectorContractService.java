package io.openaev.rest.injector_contract;

import static io.openaev.database.criteria.GenericCriteria.countQuery;
import static io.openaev.database.model.InjectorContract.*;
import static io.openaev.database.specification.InjectorContractSpecification.withLatestInstalledPayload;
import static io.openaev.helper.StreamHelper.fromIterable;
import static io.openaev.helper.StreamHelper.iterableToSet;
import static io.openaev.utils.FilterUtilsJpa.computeFilterGroupJpa;
import static io.openaev.utils.JpaUtils.*;
import static io.openaev.utils.pagination.SearchUtilsJpa.computeSearchJpa;
import static io.openaev.utils.pagination.SortUtilsCriteriaBuilder.toSortCriteriaBuilder;
import static org.apache.commons.collections4.ListUtils.emptyIfNull;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.api.threat_arsenal.dto.ThreatArsenalAction;
import io.openaev.api.threat_arsenal.dto.ThreatArsenalActionWithContentOutput;
import io.openaev.config.OpenAEVAnonymous;
import io.openaev.config.SessionHelper;
import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.database.raw.RawContractTenant;
import io.openaev.database.raw.RawInjectorsContracts;
import io.openaev.database.repository.AttackPatternRepository;
import io.openaev.database.repository.InjectorContractRepository;
import io.openaev.database.repository.InjectorRepository;
import io.openaev.database.repository.StepRepository;
import io.openaev.database.repository.TagRepository;
import io.openaev.database.specification.InjectorContractSpecification;
import io.openaev.injector_contract.Contract;
import io.openaev.injectors.challenge.ChallengeContract;
import io.openaev.injectors.channel.ChannelContract;
import io.openaev.injectors.email.EmailContract;
import io.openaev.injectors.manual.ManualContract;
import io.openaev.injectors.opencti.OpenCTIContract;
import io.openaev.injectors.ovh.OvhSmsContract;
import io.openaev.multitenancy.DependenciesManager;
import io.openaev.multitenancy.DependenciesManagerException;
import io.openaev.rest.attack_pattern.service.AttackPatternService;
import io.openaev.rest.domain.DomainService;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.inject.service.InjectIndexCleanupService;
import io.openaev.rest.injector_contract.form.*;
import io.openaev.rest.injector_contract.output.InjectorContractAuthorCountOutput;
import io.openaev.rest.injector_contract.output.InjectorContractBaseOutput;
import io.openaev.rest.injector_contract.output.InjectorContractDomainCountOutput;
import io.openaev.rest.injector_contract.output.InjectorContractFullOutput;
import io.openaev.rest.payload.output.PayloadSimple;
import io.openaev.rest.vulnerability.service.VulnerabilityService;
import io.openaev.service.AuthorService;
import io.openaev.service.InjectorService;
import io.openaev.service.UserService;
import io.openaev.service.chaining.ChainingStepCleanupService;
import io.openaev.service.chaining.WorkflowOwnerScope;
import io.openaev.service.organization.OrganizationService;
import io.openaev.service.threat_arsenal.ProvidingFilterSpecificationBuilder;
import io.openaev.utils.TargetType;
import io.openaev.utils.TriVoid;
import io.openaev.utils.TxCtxScopeUtils;
import io.openaev.utils.author.AuthorJoins;
import io.openaev.utils.pagination.SearchPaginationInput;
import jakarta.annotation.Nullable;
import jakarta.annotation.Resource;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.Tuple;
import jakarta.persistence.TypedQuery;
import jakarta.persistence.criteria.*;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

/**
 * Service for managing injector contracts.
 *
 * <p>Provides CRUD operations, search functionality, and mapping management for injector contracts.
 * Injector contracts define the interface between injects and injectors, specifying input fields,
 * target types, and associated attack patterns.
 *
 * @see io.openaev.database.model.InjectorContract
 * @see io.openaev.database.model.Injector
 */
@RequiredArgsConstructor
@Service
@Slf4j
public class InjectorContractService implements DependenciesManager {

  @PersistenceContext private EntityManager entityManager;
  @Resource private ObjectMapper mapper;

  private final InjectorContractRepository injectorContractRepository;
  private final AttackPatternService attackPatternService;
  private final VulnerabilityService vulnerabilityService;
  private final DomainService domainService;
  private final InjectorRepository injectorRepository;
  private final UserService userService;
  private final AuthorService authorService;
  private final AttackPatternRepository attackPatternRepository;
  private final TagRepository tagRepository;
  private final InjectorService injectorService;
  private final OrganizationService organizationService;
  private final InjectIndexCleanupService injectIndexCleanupService;
  private final StepRepository stepRepository;
  private final ChainingStepCleanupService chainingStepCleanupService;
  private final WorkflowOwnerScope workflowOwnerScope;
  private final ProvidingFilterSpecificationBuilder providingFilterSpecificationBuilder;

  /**
   * Built-in contracts whose injectors start with the platform through an autostart instance, so
   * the default tenant always holds them.
   */
  private static final List<String> REQUIRED_DEFAULT_CONTRACTS =
      List.of(
          EmailContract.EMAIL_GLOBAL,
          EmailContract.EMAIL_DEFAULT,
          ChallengeContract.CHALLENGE_PUBLISH,
          ManualContract.MANUAL_DEFAULT,
          ChannelContract.CHANNEL_PUBLISH);

  /** Built-in contracts the default tenant holds only once their connector is configured there. */
  private static final List<String> OPTIONAL_DEFAULT_CONTRACTS =
      List.of(
          OvhSmsContract.OVH_DEFAULT,
          OpenCTIContract.OPENCTI_CREATE_CASE,
          OpenCTIContract.OPENCTI_CREATE_REPORT);

  private final List<String> listDefaultInjectorContract =
      Stream.concat(REQUIRED_DEFAULT_CONTRACTS.stream(), OPTIONAL_DEFAULT_CONTRACTS.stream())
          .toList();

  /** Configuration flag for enabling email import from XLS files. */
  @Value("${openaev.xls.import.mail.enable}")
  private boolean mailImportEnabled;

  /** Configuration flag for enabling SMS import from XLS files. */
  @Value("${openaev.xls.import.sms.enable}")
  private boolean smsImportEnabled;

  // -- CRUD --

  /** The contract of a payload; every payload has exactly one. */
  public Optional<InjectorContract> findOptionalByPayload(@NotNull final Payload payload) {
    return injectorContractRepository.findInjectorContractByPayload(payload);
  }

  public InjectorContract findByPayload(@NotNull final Payload payload) {
    return injectorContractRepository
        .findInjectorContractByPayload(payload)
        .orElseThrow(
            () -> new ElementNotFoundException("No contract for payload " + payload.getId()));
  }

  /**
   * Retrieves an injector contract by ID or external ID.
   *
   * @param id the injector contract ID or external ID
   * @return the injector contract
   * @throws ElementNotFoundException if not found
   */
  public InjectorContract injectorContract(@NotBlank final String id) {
    return injectorContractRepository
        .findByIdOrExternalId(id, id)
        // User-facing wording: the entity is exposed as "threat arsenal item" everywhere.
        .orElseThrow(() -> new ElementNotFoundException("Threat arsenal item not found"));
  }

  /** The contracts running these payload versions in the tenant, by payload id. */
  public Map<String, InjectorContract> injectorContractsOfPayloads(
      @NotBlank final String tenantId, final Collection<String> payloadIds) {
    return injectorContractRepository.findAllByTenantIdAndPayloadIdIn(tenantId, payloadIds).stream()
        .collect(Collectors.toMap(contract -> contract.getPayload().getId(), Function.identity()));
  }

  /**
   * Retrieves an injector contract by ID or external ID, constrained to a known parent's tenant (an
   * exercise or a scenario the caller already resolved in scope). A built-in contract id repeats
   * across tenants (#8485), so a lookup that relies on the request's own scope can match more than
   * one tenant's copy; this stays inside the parent's tenant regardless.
   *
   * @param id the injector contract ID or external ID
   * @param tenantId the parent row's tenant
   * @return the injector contract
   * @throws ElementNotFoundException if not found in that tenant
   */
  public InjectorContract injectorContractInTenant(
      @NotBlank final String id, @NotBlank final String tenantId) {
    return injectorContractRepository
        .findByIdOrExternalIdAndTenant(id, id, tenantId)
        // User-facing wording: the entity is exposed as "threat arsenal item" everywhere.
        .orElseThrow(() -> new ElementNotFoundException("Threat arsenal item not found"));
  }

  /**
   * Looks a contract up by its ID alone in one tenant, leaving the caller to decide what a missing
   * contract means. A built-in contract id repeats across tenants (#8485), so the tenant of the
   * parent row the contract is written into is passed explicitly.
   *
   * @param id the injector contract ID, not its external ID
   * @param tenantId the tenant of the row the contract is used by
   * @return the contract of that tenant, empty when it has none under that ID
   */
  public Optional<InjectorContract> injectorContractByIdInTenant(
      @NotBlank final String id, @NotBlank final String tenantId) {
    return injectorContractRepository.findByContractIdAndTenant(id, tenantId);
  }

  /**
   * Retrieves an injector contract by ID, only if it is referenced by one of the given workflow's
   * steps.
   *
   * <p>Chaining steps do not persist their inject before execution (the inject is serialized into
   * {@code step_data}), so contracts used by a chaining simulation/scenario cannot be resolved
   * through the injects of the parent simulation or scenario. This workflow-scoped lookup covers
   * both chaining contexts, and the caller's permission is checked on the workflow's parent
   * simulation or scenario.
   *
   * @param ctx the request's scope: a workflow outside it is not found
   * @param injectorContractId the injector contract ID
   * @param workflowId the ID of the workflow the contract must be referenced by
   * @return the injector contract
   * @throws ElementNotFoundException if not found or not referenced by the workflow
   */
  public InjectorContract injectorContractForWorkflow(
      @NotNull final TxCtx ctx,
      @NotBlank final String injectorContractId,
      @NotBlank final String workflowId) {
    // Resolved in the workflow's own tenant, not the request's ambient scope: a built-in contract
    // id repeats across tenants (#8485), and the caller's scope can legitimately span several.
    String tenantId =
        stepRepository
            .findWorkflowTenantIdIfReferencesInjectorContract(
                workflowId, injectorContractId, TxCtxScopeUtils.tenantIdsFromHTTPCtx(ctx))
            .orElseThrow(() -> new ElementNotFoundException("Threat arsenal item not found"));
    return injectorContractInTenant(injectorContractId, tenantId);
  }

  // -- LIST --

  /**
   * The contracts of the request scope that the user may see through {@link
   * InjectorContractSpecification#hasAccessToInjectorContract}, every copy of a contract id.
   */
  @Transactional(readOnly = true)
  public List<InjectorContract> findAllVisibleTo(@NotNull final User user) {
    return injectorContractRepository.findAll(
        InjectorContractSpecification.hasAccessToInjectorContract(user));
  }

  /**
   * The contracts of an attack pattern that the user may see through {@link
   * InjectorContractSpecification#hasAccessToInjectorContract}, every copy of a contract id.
   *
   * @throws ElementNotFoundException if the attack pattern is not in the request scope
   */
  @Transactional(readOnly = true)
  public List<InjectorContract> findAllOfAttackPatternVisibleTo(
      @NotNull final User user, @NotBlank final String attackPatternId) {
    attackPatternService.findById(attackPatternId);
    return injectorContractRepository.findAll(
        InjectorContractSpecification.fromAttackPattern(attackPatternId)
            .and(InjectorContractSpecification.hasAccessToInjectorContract(user)));
  }

  /**
   * The contracts of an injector that the user may see through {@link
   * InjectorContractSpecification#hasAccessToInjectorContract}.
   *
   * @throws ElementNotFoundException if the injector is not in the request scope
   */
  @Transactional(readOnly = true)
  public List<InjectorContract> findAllOfInjectorVisibleTo(
      @NotNull final User user, @NotBlank final String injectorId) {
    Injector injector = injectorService.injector(injectorId);
    return injectorContractRepository.findAll(
        InjectorContractSpecification.fromInjector(injector)
            .and(InjectorContractSpecification.hasAccessToInjectorContract(user)));
  }

  // -- OTHERS --

  @Setter
  @Getter
  private class QuerySetup {
    private TypedQuery<Tuple> query;
    private Long total;
  }

  private QuerySetup setupQuery(
      @Nullable final Specification<InjectorContract> specification,
      @Nullable final Specification<InjectorContract> specificationCount,
      @NotNull final Pageable pageable,
      @NotNull TriVoid<CriteriaBuilder, CriteriaQuery<Tuple>, Root<InjectorContract>> selector,
      boolean byPrimaryDomain) {
    CriteriaBuilder cb = this.entityManager.getCriteriaBuilder();

    CriteriaQuery<Tuple> cq = cb.createTupleQuery();
    Root<InjectorContract> injectorContractRoot = cq.from(InjectorContract.class);
    selector.apply(cb, cq, injectorContractRoot);

    // Always apply access spec, and read a contract id repeated across the scope's tenants once,
    // through its best-ranked copy that matches the request (specificationCount carries no join
    // shared with the page query, so it can also run on the competing copies)
    Specification<InjectorContract> visible =
        InjectorContractSpecification.hasAccessToInjectorContract(userService.currentUser());
    Specification<InjectorContract> accessSpec =
        visible.and(
            InjectorContractSpecification.onePerContractId(
                specificationCount == null ? visible : specificationCount.and(visible)));

    Specification<InjectorContract> combinedSpec =
        (specification == null ? accessSpec : specification.and(accessSpec));

    // -- Text Search and Filters --
    if (specification != null) {
      Predicate predicate = combinedSpec.toPredicate(injectorContractRoot, cq, cb);
      if (predicate != null) {
        cq.where(predicate);
      }
    }

    // -- Sorting --
    List<Order> orders = new ArrayList<>();
    if (byPrimaryDomain) {
      orders.add(cb.asc(primaryDomainName(cb, cq, injectorContractRoot)));
    }
    orders.addAll(toSortCriteriaBuilder(cb, injectorContractRoot, pageable.getSort()));
    cq.orderBy(orders);

    // Type Query
    TypedQuery<Tuple> query = this.entityManager.createQuery(cq);

    // -- Pagination --
    query.setFirstResult((int) pageable.getOffset());
    query.setMaxResults(pageable.getPageSize());

    // -- Count Query --
    Specification<InjectorContract> combinedSpecCount =
        (specificationCount == null ? accessSpec : specificationCount.and(accessSpec));
    Long total = countQuery(cb, this.entityManager, InjectorContract.class, combinedSpecCount);

    QuerySetup qs = new QuerySetup();
    qs.setQuery(query);
    qs.setTotal(total);
    return qs;
  }

  /** First domain name in alphabetical order, "To classify" left out: the section of the action. */
  private static Expression<String> primaryDomainName(
      CriteriaBuilder cb, CriteriaQuery<Tuple> cq, Root<InjectorContract> root) {
    Subquery<String> subquery = cq.subquery(String.class);
    Root<InjectorContract> correlated = subquery.correlate(root);
    Join<InjectorContract, Domain> domain = correlated.join("domains");
    return subquery
        .select(cb.least(domain.<String>get("name")))
        .where(cb.notEqual(domain.get("name"), DomainService.TO_CLASSIFY));
  }

  public Iterable<RawInjectorsContracts> getAllRawInjectContracts() {
    User currentUser = userService.currentUser();
    if (currentUser.isAdmin()) {
      return injectorContractRepository.getAllRawInjectorsContracts();
    }
    return injectorContractRepository.getAllRawInjectorsContractsVisible(currentUser.getId());
  }

  /**
   * Creates a new custom injector contract.
   *
   * <p>Custom contracts are user-defined and can be modified or deleted. Sets up attack pattern
   * mappings, vulnerabilities, and domain associations.
   *
   * @param input the creation input
   * @return the created injector contract
   */
  @Transactional(rollbackFor = Exception.class)
  public InjectorContract createNewInjectorContract(InjectorContractAddInput input) {
    InjectorContract injectorContract = new InjectorContract();
    injectorContract.setCustom(true);
    injectorContract.setUpdateAttributes(input);

    // Resolve the injector specified in the input: its tenant is the tenant of the contract, in
    // which the attack patterns named by the input resolve.
    Injector injector = injectorService.injector(input.getInjectorId());

    List<AttackPattern> aps = new ArrayList<>();
    if (!input.getAttackPatternsExternalIds().isEmpty()) {
      aps =
          attackPatternService.getAttackPatternsByExternalIdsThrowIfMissing(
              new HashSet<>(input.getAttackPatternsExternalIds()));
    } else if (!input.getAttackPatternsIds().isEmpty()) {
      aps =
          attackPatternService.findAllByInternalIdsThrowIfMissing(
              new HashSet<>(input.getAttackPatternsIds()), injector.getTenantId());
    }
    injectorContract.setAttackPatterns(aps);
    setVulnerabilitiesFromExternalOrInternalIds(
        input.getVulnerabilityExternalIds(), input.getVulnerabilityIds(), injectorContract);

    // Link the contract to the specified injector only.
    // Custom contracts are user-defined for a specific instance —
    // sharing across instances of the same type is only done for builtin contracts
    // during registration (InjectorService.registerBuiltinInjector).
    injectorContract.addInjector(injector);

    // A contract lives in its injector's tenant, and InjectorContract has no listener that stamps
    // one, so the tenant is set here from the injector. The injector lookup above follows the
    // request's TxCtx: a header-selected tenant takes the injector's tenant.
    injectorContract.setTenant(new Tenant(injector.getTenantId()));

    // Authorship is a function of the creation's provenance (machine sync vs interactive),
    // never of which credentials happened to authenticate the HTTP call.
    if (isMachineProvenance(injectorContract, injector)) {
      attributeToPublisher(injectorContract, injector);
    } else {
      attributeToCreatingUser(injectorContract);
    }

    injectorContract.setDomains(
        injector != null && !injector.isPayloads()
            ? this.domainService.upserts(input.getDomains(), injector.getTenantId())
            : new HashSet<>());
    InjectorContract saved = injectorContractRepository.save(injectorContract);
    // The join row is persisted through the contract's cascade over the join entity (addInjector)
    injectorRepository.save(injector);
    return saved;
  }

  public InjectorContract createBuiltinInjectorContract(
      Contract source, Injector injector, boolean isPayloads) {
    InjectorContract target = new InjectorContract();
    target.setId(source.getId());
    // Set the tenant before linking so the cross-tenant guard in the join-entity constructor is
    // active here, then link the injector on the contract's owning side (injectorLinks). The join
    // row is persisted by the cascade when the contract is saved.
    target.setTenant(new Tenant(injector.getTenantId()));
    if (injector != null) {
      target.addInjector(injector);
    }

    applyBuiltinContractData(target, source, isPayloads, injector);
    return target;
  }

  public void updateBuiltInInjectorContract(
      InjectorContract target, Contract source, boolean isPayloads, Injector injector) {
    applyBuiltinContractData(target, source, isPayloads, injector);
  }

  private void applyBuiltinContractData(
      InjectorContract target, Contract source, boolean isPayloads, Injector injector) {
    target.setManual(source.isManual());
    target.setAtomicTesting(source.isAtomicTesting());
    target.setPlatforms(source.getPlatforms().toArray(new Endpoint.PLATFORM_TYPE[0]));
    target.setNeedsExecutor(source.isNeedsExecutor());

    Map<String, String> labels =
        source.getLabel().entrySet().stream()
            .collect(Collectors.toMap(e -> e.getKey().toString(), Map.Entry::getValue));
    target.setLabels(labels);

    // Update attack patterns if not overridden
    if (target.getAttackPatterns().isEmpty() && !source.getAttackPatternsExternalIds().isEmpty()) {
      List<AttackPattern> attackPatterns =
          fromIterable(
              attackPatternRepository.findAllByExternalIdInIgnoreCaseAndTenantId(
                  source.getAttackPatternsExternalIds(), injector.getTenantId()));
      target.setAttackPatterns(attackPatterns);
    } else {
      target.setAttackPatterns(new ArrayList<>());
    }

    try {
      target.setContent(mapper.writeValueAsString(source));
    } catch (JsonProcessingException e) {
      throw new IllegalStateException(
          "Failed to serialize contract content for: " + target.getId(), e);
    }

    if (!isPayloads && injector != null) {
      Set<Domain> currentDomains =
          this.domainService.upsertDomainEntities(target.getDomains(), injector.getTenantId());
      Set<Domain> domainsToAdd =
          this.domainService.upsertDomainEntities(source.getDomains(), injector.getTenantId());
      target.setDomains(
          this.domainService.mergeDomains(
              currentDomains, domainsToAdd, new Tenant(injector.getTenantId())));
    }
    setupImportAvailable(target);
  }

  private void setupImportAvailable(InjectorContract injectorContract) {
    if (Arrays.asList(EmailContract.EMAIL_GLOBAL, EmailContract.EMAIL_DEFAULT)
        .contains(injectorContract.getId())) {
      injectorContract.setImportAvailable(mailImportEnabled);
    }
    if (OvhSmsContract.OVH_DEFAULT.equals(injectorContract.getId())) {
      injectorContract.setImportAvailable(smsImportEnabled);
    }
  }

  /**
   * Updates an existing injector contract.
   *
   * @param injectorContractId the contract ID to update
   * @param input the update input
   * @return the updated injector contract
   * @throws ElementNotFoundException if not found
   */
  public InjectorContract updateInjectorContract(
      String injectorContractId, InjectorContractUpdateInput input) {
    InjectorContract injectorContract =
        injectorContractRepository
            .findByIdOrExternalId(injectorContractId, injectorContractId)
            .orElseThrow(ElementNotFoundException::new);
    // The content of an action backed by a payload is generated from the payload, whose approval
    // covers what runs: it cannot be changed here, only by editing the payload.
    if (injectorContract.getPayload() != null
        && input.getContent() != null
        && !input.getContent().equals(injectorContract.getContent())) {
      throw new BadRequestException(
          "The content of an action backed by a payload is generated from its payload: edit the"
              + " payload instead.");
    }
    injectorContract.setUpdateAttributes(input);
    injectorContract.setAttackPatterns(
        attackPatternService.findAllByInternalIdsThrowIfMissing(
            new HashSet<>(input.getAttackPatternsIds()), injectorContract.getTenant().getId()));
    setVulnerabilitiesFromExternalOrInternalIds(
        input.getVulnerabilityExternalIds(), input.getVulnerabilityIds(), injectorContract);
    // The domains live in the contract's tenant, whatever tenant the selector chose.
    injectorContract.setDomains(
        this.domainService.upserts(input.getDomains(), injectorContract.getTenant().getId()));

    reconcileExternalInjectorAuthorship(injectorContract);

    return injectorContractRepository.save(injectorContract);
  }

  // -- CONTRACT AUTHORSHIP --
  //
  // Authorship is derived from the provenance of the data, never from the HTTP session:
  //
  //   machine provenance  -> the injector's publisher organization (e.g. "Nuclei")
  //   interactive         -> the human creating the contract through the UI / ad-hoc API
  //
  // The session user MUST NOT be used as the discriminator: external injector sync loops
  // (Nuclei per-CVE contracts, nmap...) authenticate their background API calls with the
  // registering user's token, so a real session user is present during machine syncs. The
  // reliable provenance marker is the external contract id: sync loops always send
  // `external_contract_id`, interactive creations never do.

  /**
   * A creation has machine provenance when it targets an external injector with a payload-less
   * contract and either carries an injector-generated external id (all sync loops send one) or
   * arrives anonymously (fallback for machine callers that predate external ids).
   */
  private boolean isMachineProvenance(InjectorContract contract, Injector injector) {
    boolean externalPayloadless =
        injector != null && injector.isExternal() && contract.getPayload() == null;
    return externalPayloadless
        && (StringUtils.hasText(contract.getExternalId())
            || SessionHelper.currentUser() instanceof OpenAEVAnonymous);
  }

  /**
   * Attributes a machine-synced contract to its publisher organization. Deliberately never reads
   * the session: whichever token authenticated the background call is irrelevant to authorship.
   */
  private void attributeToPublisher(InjectorContract contract, Injector injector) {
    contract.setAuthorUser(null);
    contract.setAuthorOrganization(
        organizationService.findOrCreateByName(injector.getName(), injector.getTenantId()));
  }

  /** Attributes an interactively created contract to the authenticated human creating it. */
  private void attributeToCreatingUser(InjectorContract contract) {
    authorService.authorByCurrentUser(contract);
  }

  /**
   * Reconciles authorship of external-injector contracts on update. The Nuclei/nmap maintenance
   * loops call {@code updateInjectorContract} on every existing contract each sync cycle, so two
   * legacy cases self-repair to the publisher organization without any migration:
   *
   * <ul>
   *   <li>contracts created before authorship existed (all author FKs null);
   *   <li>machine-synced contracts wrongly stamped with a human author-user by the old
   *       session-based logic (recognizable by their injector-generated external id - interactively
   *       created contracts never carry one).
   * </ul>
   *
   * <p>Payload-based contracts and contracts with a deliberate organization author are never
   * touched.
   */
  private void reconcileExternalInjectorAuthorship(InjectorContract contract) {
    if (contract.getPayload() != null) {
      return;
    }
    boolean authorless =
        contract.getAuthorUser() == null && contract.getAuthorOrganization() == null;
    boolean misattributedSync =
        contract.getAuthorUser() != null && StringUtils.hasText(contract.getExternalId());
    if (!authorless && !misattributedSync) {
      return;
    }
    contract.getInjectors().stream()
        .filter(Injector::isExternal)
        .findFirst()
        .ifPresent(injector -> attributeToPublisher(contract, injector));
  }

  private void setVulnerabilitiesFromExternalOrInternalIds(
      List<String> externalIds, List<String> internalIds, InjectorContract injectorContract) {
    Set<Vulnerability> vulns = new HashSet<>();
    if (!externalIds.isEmpty()) {
      vulns =
          vulnerabilityService.findAllByExternalIdsAndAlertIfMissing(new HashSet<>(externalIds));
    } else if (!internalIds.isEmpty()) {
      vulns = vulnerabilityService.findAllByIdsOrThrowIfMissing(new HashSet<>(internalIds));
    }
    injectorContract.setVulnerabilities(vulns);
  }

  /**
   * Updates the attack patterns, domains and tags mappings for a contract.
   *
   * @param injectorContractId the contract ID to update
   * @param input the mapping update input
   * @return the updated injector contract
   * @throws ElementNotFoundException if not found
   */
  public InjectorContract updateInjectorContractTTPDomainsAndTags(
      String injectorContractId, InjectorContractUpdateMappingInput input) {
    InjectorContract injectorContract =
        injectorContractRepository
            .findByIdOrExternalId(injectorContractId, injectorContractId)
            .orElseThrow(ElementNotFoundException::new);
    return updateInjectorContractTTPDomainsAndTags(injectorContract, input);
  }

  public InjectorContract updateInjectorContractTTPDomainsAndTags(
      InjectorContract injectorContract, InjectorContractUpdateMappingInput input) {
    // Callers converting threat arsenal action inputs can carry null id collections
    // (the action DTO fields are nullable); treat an absent collection as "no associations"
    // instead of failing on new HashSet<>(null) / findAllById(null).
    String tenantId = injectorContract.getTenant().getId();
    injectorContract.setAttackPatterns(
        attackPatternService.findAllByInternalIdsThrowIfMissing(
            new HashSet<>(emptyIfNull(input.getAttackPatternsIds())), tenantId));
    injectorContract.setTags(
        iterableToSet(tagRepository.findAllByIdInTenant(emptyIfNull(input.getTagIds()), tenantId)));
    injectorContract.setDomains(
        iterableToSet(
            domainService.findAllByIdInTenant(emptyIfNull(input.getDomainIds()), tenantId)));
    injectorContract.setUpdatedAt(Instant.now());
    return injectorContractRepository.save(injectorContract);
  }

  /**
   * Deletes an injector contract.
   *
   * <p>Only custom contracts (user-created) or payload-based contracts can be deleted. Built-in,
   * non-payload contracts cannot be removed. When a payload-based contract is deleted, the
   * associated {@link Payload} is automatically removed via JPA cascade ({@code
   * CascadeType.REMOVE}).
   *
   * @param injectorContractId the contract ID to delete
   * @throws ElementNotFoundException if not found
   * @throws IllegalArgumentException if the contract is neither custom nor payload-based
   */
  @Transactional(rollbackFor = Exception.class)
  public void deleteInjectorContract(final String injectorContractId) {
    InjectorContract injectorContract =
        this.injectorContractRepository
            .findByIdOrExternalId(injectorContractId, injectorContractId)
            .orElseThrow(
                () ->
                    new ElementNotFoundException(
                        "Threat arsenal item not found: " + injectorContractId));
    if (!injectorContract.getCustom()) {
      throw new IllegalArgumentException(
          "This threat arsenal item can't be removed because it is not a custom one: "
              + injectorContractId);
    }
    deleteInjectorContract(injectorContract);
  }

  // Deliberately NOT annotated @Transactional: this overload is only reached through the
  // transactional deleteInjectorContract(String) and deleteInjectorContractById entry points, and
  // annotating it would create a proxy-bypassing intra-class call
  // (TenantBackgroundTransactionArchTest no_transactional_self_invocation). The entry point's
  // transaction makes the contract delete and the chaining step sweep commit or roll back together.
  public void deleteInjectorContract(InjectorContract injectorContract) {
    // The injects FK on injectors_contracts is ON DELETE CASCADE, so the injects (and, one hop
    // further, their expectations and findings) vanish at the database level without a single JPA
    // lifecycle event. The engine cascade is single-hop: the contract delete event alone would
    // never reach the expectation and finding documents, which reference the INJECT id in their
    // dependencies - they would keep feeding every engine-backed statistic (dashboards, KPIs) after
    // the contract is gone.
    String tenantId =
        Objects.requireNonNull(injectorContract.getTenant(), "a loaded contract carries its tenant")
            .getId();
    List<String> cascadeDeletedInjectIds =
        injectIndexCleanupService.injectIdsByContractIds(
            List.of(injectorContract.getId()), tenantId);
    this.injectorContractRepository.delete(injectorContract);
    injectIndexCleanupService.notifyEngineOfDeletedInjects(cascadeDeletedInjectIds);
    // Chaining steps reference the contract only through a JSON snapshot in step_data (no FK to
    // cascade on), so sweep the orphaned step templates explicitly, mirroring the inject de-index.
    // The sweep is tenant-scoped: default contracts share their ids across tenants, so an unscoped
    // sweep would wipe other tenants' authored logic-map nodes. The contract was loaded through
    // the statement inspector, in the request's tenant scope, so the tenant it carries is one that
    // scope holds; the sweep runs in that tenant, read from the loaded contract.
    workflowOwnerScope.run(
        injectorContract,
        () ->
            chainingStepCleanupService.deleteTemplateStepsByInjectorContractIds(
                List.of(injectorContract.getId()), tenantId));
  }

  /**
   * Returns the injector contract ids backed by the given payload, grouped by tenant - the service
   * pass-through for {@code InjectorContractRepository#findContractTenantPairsByPayloadId} so
   * consumers outside this service (the payload-delete path) never touch the repository directly.
   *
   * <p>The result covers the tenants the caller's scope can read, each swept with its own
   * tenant-scoped call. {@code injector_contract_payload_unique} allows one contract per payload
   * per tenant, so the map normally holds one entry. A contract of another tenant referencing the
   * same payload, which the schema does not prevent yet, is removed by the database cascade but its
   * steps are not swept.
   *
   * @param payloadId the payload whose contract ids are resolved
   * @return contract ids grouped by tenant id, empty when the payload backs no contract
   */
  @Transactional(readOnly = true)
  public Map<String, List<String>> findContractIdsByPayloadIdPerTenant(String payloadId) {
    return this.injectorContractRepository.findContractTenantPairsByPayloadId(payloadId).stream()
        .collect(
            Collectors.groupingBy(
                RawContractTenant::getTenant_id,
                Collectors.mapping(
                    RawContractTenant::getInjector_contract_id, Collectors.toList())));
  }

  /**
   * Deletes the copy of an injector contract held by the request's tenant, if there is one, with
   * the same cleanup as {@link #deleteInjectorContract(InjectorContract)}: the step templates that
   * reference it are swept in that contract's own tenant.
   *
   * @param injectorContractId the contract ID to delete
   * @param tenantId the tenant of the contract copy to delete: a built-in id exists in every
   *     tenant, so the id alone does not name the row
   */
  @Transactional(rollbackFor = Exception.class)
  public void deleteInjectorContractById(String injectorContractId, String tenantId) {
    this.injectorContractRepository
        .findById(new InjectorContractId(injectorContractId, tenantId))
        .ifPresent(this::deleteInjectorContract);
  }

  /**
   * Checks if an injector contract supports a specific target type.
   *
   * <p>Analyzes the contract's field definitions to determine which target types are supported.
   *
   * @param injectorContract the contract to check
   * @param targetType the target type to verify support for
   * @return true if the contract supports the target type
   */
  public boolean checkTargetSupport(InjectorContract injectorContract, TargetType targetType) {
    JsonNode fieldsNode = injectorContract.getConvertedContent().get(CONTRACT_CONTENT_FIELDS);
    Set<TargetType> supportedTargetTypes = new HashSet<>();
    for (JsonNode field : fieldsNode) {
      String type = field.path(CONTRACT_ELEMENT_CONTENT_TYPE).asText();
      switch (type) {
        case CONTRACT_ELEMENT_CONTENT_TYPE_ASSET_GROUP ->
            supportedTargetTypes.add(TargetType.ASSETS_GROUPS);
        case CONTRACT_ELEMENT_CONTENT_TYPE_ASSET -> supportedTargetTypes.add(TargetType.ASSETS);
        case CONTRACT_ELEMENT_CONTENT_TYPE_TEAM -> supportedTargetTypes.add(TargetType.TEAMS);
        default -> {
          // ignore other types: expectations, text, textarea
        }
      }
    }

    return supportedTargetTypes.contains(targetType);
  }

  // -- CRITERIA BUILDER --
  private record OutputModeConfig(
      TriVoid<CriteriaBuilder, CriteriaQuery<Tuple>, Root<InjectorContract>> selector,
      Function<Tuple, ? extends InjectorContractBaseOutput> mapper) {}

  /** Maps each output mode to its criteria selector and tuple mapper. */
  public enum OutputMode {
    FULL,
    THREAT_ARSENAL,
    THREAT_ARSENAL_CONTENT,
    BASE
  }

  private final Map<OutputMode, OutputModeConfig> CONFIGS =
      Map.of(
          OutputMode.FULL,
          new OutputModeConfig(this::selectForInjectorContractFull, this::mapFull),
          OutputMode.BASE,
          new OutputModeConfig(this::selectForInjectorContractBase, this::mapBase),
          OutputMode.THREAT_ARSENAL,
          new OutputModeConfig(
              this::selectForInjectorContractThreatArsenal, this::mapThreatArsenal),
          OutputMode.THREAT_ARSENAL_CONTENT,
          new OutputModeConfig(
              this::selectForInjectorContractThreatArsenalContent, this::mapThreatArsenalContent));

  /**
   * Returns a page of injector contracts using the requested output mode.
   *
   * @param specification filtering/search specification for returned items
   * @param specificationCount specification used to compute total count
   * @param pageable pagination and sorting information
   * @param mode output mode (defaults to FULL when null)
   * @param idsToIgnore ids to exclude from research
   * @param idsToProcess ids to include on research
   * @return page of contracts mapped to the selected output format
   */
  public PageImpl<? extends InjectorContractBaseOutput> getSinglePage(
      Specification<InjectorContract> specification,
      Specification<InjectorContract> specificationCount,
      Pageable pageable,
      OutputMode mode,
      List<String> idsToIgnore,
      List<String> idsToProcess,
      boolean byPrimaryDomain) {
    return getSinglePage(
        specification,
        specificationCount,
        pageable,
        mode,
        idsToIgnore,
        idsToProcess,
        byPrimaryDomain,
        withLatestInstalledPayload());
  }

  /**
   * Same, showing the version of each payload that {@code versionScope} keeps instead of the latest
   * installed one (e.g. the latest approved version in a picker of approved actions).
   */
  public PageImpl<? extends InjectorContractBaseOutput> getSinglePage(
      Specification<InjectorContract> specification,
      Specification<InjectorContract> specificationCount,
      Pageable pageable,
      OutputMode mode,
      List<String> idsToIgnore,
      List<String> idsToProcess,
      boolean byPrimaryDomain,
      Specification<InjectorContract> versionScope) {
    OutputMode safeMode = (mode == null) ? OutputMode.FULL : mode;
    OutputModeConfig config = CONFIGS.get(safeMode);
    specification = specification.and(versionScope);
    specificationCount = specificationCount.and(versionScope);

    if (!CollectionUtils.isEmpty(idsToIgnore)) {
      specification =
          specification.and(
              (root, query, cb) ->
                  cb.not(
                      root.get(InjectorContract.COMPOSITE_ID_FIELD_NAME)
                          .get(InjectorContract.ID_FIELD_NAME)
                          .in(idsToIgnore)));
    }
    if (!CollectionUtils.isEmpty(idsToProcess)) {
      specification =
          specification.and(
              (root, query, cb) ->
                  root.get(InjectorContract.COMPOSITE_ID_FIELD_NAME)
                      .get(InjectorContract.ID_FIELD_NAME)
                      .in(idsToProcess));
    }

    QuerySetup qs =
        setupQuery(specification, specificationCount, pageable, config.selector(), byPrimaryDomain);

    List<? extends InjectorContractBaseOutput> results =
        qs.query.getResultList().stream().map(config.mapper()).toList();

    return new PageImpl<>(results, pageable, qs.total);
  }

  private record InjectorContractQueryContext(
      Join<InjectorContract, Payload> payloadJoin,
      Join<Payload, ?> payloadIdentityJoin,
      Join<?, CollectorType> payloadCollectorTypeJoin,
      Join<?, Injector> injectorJoin,
      Expression<String[]> injectorIdsExpression,
      Expression<String[]> injectorNamesExpression,
      Expression<String[]> injectorContractDomainsIdsExpression,
      Expression<String[]> attackPatternIdsExpression,
      Expression<String[]> tagsIdsExpression) {}

  private InjectorContractQueryContext buildCommonInjectorContractContext(
      CriteriaBuilder cb, CriteriaQuery<Tuple> cq, Root<InjectorContract> injectorContractRoot) {
    Join<InjectorContract, Payload> payloadJoin = createLeftJoin(injectorContractRoot, "payload");
    Join<Payload, ?> payloadIdentityJoin = payloadJoin.join("identity", JoinType.LEFT);
    Join<?, CollectorType> payloadCollectorTypeJoin =
        payloadIdentityJoin.join("collectorType", JoinType.LEFT);
    Join<?, Injector> injectorContractInjectorJoin =
        injectorContractRoot.join("injectorLinks", JoinType.LEFT).join("injector", JoinType.LEFT);

    Expression<String[]> injectorContractDomainsIdsExpression =
        collectionIds(cb, cq, injectorContractRoot, "domains");

    Expression<String[]> attackPatternIdsExpression =
        collectionIds(cb, cq, injectorContractRoot, "attackPatterns");

    Expression<String[]> tagsIdsExpression = collectionIds(cb, cq, injectorContractRoot, "tags");

    Expression<String[]> injectorIdsExpression =
        arrayAggOnId((HibernateCriteriaBuilder) cb, injectorContractInjectorJoin);

    HibernateCriteriaBuilder hcb = (HibernateCriteriaBuilder) cb;
    Expression<String> injectorNameNull = hcb.nullLiteral(String.class);

    Expression<String[]> injectorNamesRaw =
        hcb.arrayAgg(null, injectorContractInjectorJoin.get("name"));

    Expression<String[]> injectorNamesExpression =
        hcb.<String>arrayRemove(injectorNamesRaw, (Expression<String>) injectorNameNull);

    return new InjectorContractQueryContext(
        payloadJoin,
        payloadIdentityJoin,
        payloadCollectorTypeJoin,
        injectorContractInjectorJoin,
        injectorIdsExpression,
        injectorNamesExpression,
        injectorContractDomainsIdsExpression,
        attackPatternIdsExpression,
        tagsIdsExpression);
  }

  private void selectForInjectorContractFull(
      @NotNull final CriteriaBuilder cb,
      @NotNull final CriteriaQuery<Tuple> cq,
      @NotNull final Root<InjectorContract> injectorContractRoot) {

    InjectorContractQueryContext ctx =
        buildCommonInjectorContractContext(cb, cq, injectorContractRoot);

    // SELECT
    cq.multiselect(
        injectorContractRoot.get("compositeId").get("id").alias("injector_contract_id"),
        injectorContractRoot.get("externalId").alias("injector_contract_external_id"),
        injectorContractRoot.get("labels").alias("injector_contract_labels"),
        injectorContractRoot.get("content").alias(INJECTOR_CONTRACT_CONTENT),
        injectorContractRoot.get("platforms").alias("injector_contract_platforms"),
        ctx.payloadJoin().get("type").alias("payload_type"),
        ctx.payloadCollectorTypeJoin().get("name").alias("collector_type"),
        cb.least(ctx.injectorJoin().<String>get("type")).alias("injector_contract_injector_type"),
        ctx.attackPatternIdsExpression().alias("injector_contract_attack_patterns"),
        ctx.tagsIdsExpression().alias("injector_contract_tags"),
        ctx.injectorContractDomainsIdsExpression().alias("injector_contract_domains"),
        injectorContractRoot.get("updatedAt").alias("injector_contract_updated_at"),
        ctx.payloadJoin().get("executionArch").alias("payload_execution_arch"),
        ctx.injectorIdsExpression().alias("injector_contract_injector_ids"),
        ctx.injectorNamesExpression().alias("injector_contract_injector_names"),
        injectorContractRoot.get("custom").alias("injector_contract_custom"));

    // GROUP BY
    cq.groupBy(getCommonGroupBy(injectorContractRoot, ctx));
  }

  private InjectorContractFullOutput mapFull(Tuple tuple) {
    String[] injectorIdsArray = tuple.get("injector_contract_injector_ids", String[].class);
    String[] injectorNamesArray = tuple.get("injector_contract_injector_names", String[].class);
    Map<String, String> injectorNames = buildInjectorNamesMap(injectorIdsArray, injectorNamesArray);
    return new InjectorContractFullOutput(
        tuple.get("injector_contract_id", String.class),
        tuple.get("injector_contract_external_id", String.class),
        tuple.get("injector_contract_labels", Map.class),
        tuple.get(INJECTOR_CONTRACT_CONTENT, String.class),
        tuple.get("injector_contract_platforms", Endpoint.PLATFORM_TYPE[].class),
        tuple.get("payload_type", String.class),
        tuple.get("collector_type", String.class),
        tuple.get("injector_contract_injector_type", String.class),
        orEmpty(tuple.get("injector_contract_attack_patterns", String[].class)),
        orEmpty(tuple.get("injector_contract_tags", String[].class)),
        orEmpty(tuple.get("injector_contract_domains", String[].class)),
        tuple.get("injector_contract_updated_at", Instant.class),
        tuple.get("payload_execution_arch", Payload.PAYLOAD_EXECUTION_ARCH.class),
        injectorNames,
        tuple.get("injector_contract_custom", Boolean.class));
  }

  /** array_agg over no row gives null, the outputs expect an empty list. */
  private static String[] orEmpty(String[] values) {
    return values == null ? new String[0] : values;
  }

  /**
   * Builds a map of injector ID → injector name from parallel arrays returned by array_agg. Both
   * arrays are in the same order because they come from the same GROUP BY aggregation.
   */
  private Map<String, String> buildInjectorNamesMap(
      String[] injectorIdsArray, String[] injectorNamesArray) {
    if (injectorIdsArray == null || injectorNamesArray == null) {
      return new LinkedHashMap<>();
    }
    Map<String, String> map = new LinkedHashMap<>();
    int len = Math.min(injectorIdsArray.length, injectorNamesArray.length);
    for (int i = 0; i < len; i++) {
      if (injectorIdsArray[i] != null) {
        map.put(injectorIdsArray[i], injectorNamesArray[i]);
      }
    }
    return map;
  }

  /**
   * Common GROUP BY for the tuple projections: one group (hence one row) per contract. Only the
   * selected scalar keys are grouped; the injector join is deliberately excluded because it is
   * either aggregated in the projection (least(type), array_agg(id/name)) or added explicitly by
   * the selector ({@code selectForInjectorContractThreatArsenalContent} groups by the selected
   * injector type and name). Grouping by the unselected injector id would split a contract linked
   * to several injectors into one identical projected row per link, making page content disagree
   * with the distinct count.
   *
   * <p>{@code payloads} and {@code collector_types} are both tenant-active tables, so {@code
   * TenantStatementInspector} wraps each joined table in a filtered derived table. A derived table
   * carries no primary key, so PostgreSQL cannot infer that a projected column is functionally
   * dependent on the grouped {@code id} the way it can for a real base table; every column a
   * selector projects off either join (FULL, THREAT_ARSENAL, THREAT_ARSENAL_CONTENT) must be
   * grouped explicitly or the statement fails with "column must appear in the GROUP BY clause".
   * That is why the list below groups the three {@code payloads} columns and {@code
   * collector_types.name} on top of the two ids: dropping any one of them turns {@code
   * injector_contracts/search} and {@code threat_arsenals/search} into a 500.
   */
  private List<Expression<?>> getCommonGroupBy(
      @NotNull final Root<InjectorContract> injectorContractRoot,
      @NotNull InjectorContractQueryContext ctx) {
    return Arrays.asList(
        injectorContractRoot.get("compositeId"),
        ctx.payloadJoin().get("id"),
        ctx.payloadJoin().get("type"),
        ctx.payloadJoin().get("status"),
        ctx.payloadJoin().get("approvalStatus"),
        ctx.payloadJoin().get("executionArch"),
        ctx.payloadCollectorTypeJoin().get("id"),
        ctx.payloadCollectorTypeJoin().get("name"));
  }

  /**
   * Display label for a user author, mirroring {@link User#getNameOrEmail()}: "Firstname Lastname"
   * when both are set and non-blank, the email otherwise. Evaluates to NULL when the (left-joined)
   * user is absent, so outer coalesces fall through to the next author kind.
   */
  private void selectForInjectorContractThreatArsenal(
      @NotNull final CriteriaBuilder cb,
      @NotNull final CriteriaQuery<Tuple> cq,
      @NotNull final Root<InjectorContract> injectorContractRoot) {
    InjectorContractQueryContext ctx =
        buildCommonInjectorContractContext(cb, cq, injectorContractRoot);

    // The author is polymorphic (user / organization) and stored both on
    // the contract (built-in => Filigran, custom => creator) and, for payload
    // contracts, on the payload. Resolve the id, a display label and a type by
    // coalescing contract-level author first, then payload-level author, so the
    // Threat Arsenal shows and filters by author in a single field.
    Join<?, User> cAuthorUserJoin =
        injectorContractRoot.join("author", JoinType.LEFT).join("user", JoinType.LEFT);
    Join<?, Organization> cAuthorOrgJoin =
        injectorContractRoot.join("author", JoinType.LEFT).join("organization", JoinType.LEFT);
    Join<?, User> authorUserJoin =
        ctx.payloadJoin().join("author", JoinType.LEFT).join("user", JoinType.LEFT);
    Join<?, Organization> authorOrgJoin =
        ctx.payloadJoin().join("author", JoinType.LEFT).join("organization", JoinType.LEFT);

    Expression<String> authorId =
        cb.<String>coalesce()
            .value(cAuthorUserJoin.get("id"))
            .value(cAuthorOrgJoin.get("id"))
            .value(authorUserJoin.get("id"))
            .value(authorOrgJoin.get("id"));
    Expression<String> authorName =
        cb.<String>coalesce()
            .value(AuthorJoins.userName(cb, cAuthorUserJoin))
            .value(cAuthorOrgJoin.get("name"))
            .value(AuthorJoins.userName(cb, authorUserJoin))
            .value(authorOrgJoin.get("name"));
    Expression<String> authorType =
        cb.<String>selectCase()
            .when(cb.isNotNull(cAuthorUserJoin.get("id")), cb.literal("user"))
            .when(cb.isNotNull(cAuthorOrgJoin.get("id")), cb.literal("organization"))
            .when(cb.isNotNull(authorUserJoin.get("id")), cb.literal("user"))
            .when(cb.isNotNull(authorOrgJoin.get("id")), cb.literal("organization"))
            .otherwise(cb.nullLiteral(String.class));
    Expression<String> payloadIdentityId = ctx.payloadJoin().get("identity").<String>get("id");
    // The foreign key itself: no join on payloads.
    Expression<String> payloadBaseId = ctx.payloadJoin().get("base").<String>get("id");

    cq.multiselect(
        injectorContractRoot.get("compositeId").get("id").alias("injector_contract_id"),
        injectorContractRoot.get("externalId").alias("injector_contract_external_id"),
        injectorContractRoot.get("labels").alias("injector_contract_labels"),
        injectorContractRoot.get("platforms").alias("injector_contract_platforms"),
        ctx.payloadJoin().get("type").alias("payload_type"),
        ctx.payloadCollectorTypeJoin().get("name").alias("collector_type"),
        cb.least(ctx.injectorJoin().<String>get("type")).alias("injector_contract_injector_type"),
        ctx.tagsIdsExpression().alias("injector_contract_tags"),
        ctx.injectorContractDomainsIdsExpression().alias("injector_contract_domains"),
        ctx.payloadJoin().get("status").alias("payload_status"),
        ctx.payloadJoin().get("approvalStatus").alias("payload_approval_status"),
        ctx.payloadJoin().get("id").alias("payload_id"),
        ctx.payloadJoin().get("version").alias("payload_version"),
        ctx.payloadIdentityJoin().get("repository").alias("payload_repository"),
        ctx.payloadJoin().get("revoked").alias("payload_revoked"),
        payloadBaseId.alias("payload_base"),
        ctx.attackPatternIdsExpression().alias("injector_contract_attack_patterns"),
        injectorContractRoot.get("updatedAt").alias("injector_contract_updated_at"),
        authorId.alias("injector_contract_payload_author"),
        authorName.alias("injector_contract_payload_author_name"),
        authorType.alias("injector_contract_payload_author_type"),
        cb.coalesce(payloadIdentityId, injectorContractRoot.get("compositeId").<String>get("id"))
            .alias("injector_contract_grant_resource_id"));

    List<Expression<?>> groupBy = new ArrayList<>(getCommonGroupBy(injectorContractRoot, ctx));
    groupBy.add(payloadIdentityId);
    groupBy.add(payloadBaseId);
    groupBy.add(ctx.payloadJoin().get("version"));
    groupBy.add(ctx.payloadIdentityJoin().get("repository"));
    groupBy.add(cAuthorUserJoin.get("id"));
    groupBy.add(cAuthorUserJoin.get("email"));
    groupBy.add(cAuthorUserJoin.get("firstname"));
    groupBy.add(cAuthorUserJoin.get("lastname"));
    groupBy.add(cAuthorOrgJoin.get("id"));
    groupBy.add(cAuthorOrgJoin.get("name"));
    groupBy.add(authorUserJoin.get("id"));
    groupBy.add(authorUserJoin.get("email"));
    groupBy.add(authorUserJoin.get("firstname"));
    groupBy.add(authorUserJoin.get("lastname"));
    groupBy.add(authorOrgJoin.get("id"));
    groupBy.add(authorOrgJoin.get("name"));
    cq.groupBy(groupBy);
  }

  private void selectForInjectorContractThreatArsenalContent(
      @NotNull final CriteriaBuilder cb,
      @NotNull final CriteriaQuery<Tuple> cq,
      @NotNull final Root<InjectorContract> injectorContractRoot) {
    InjectorContractQueryContext ctx =
        buildCommonInjectorContractContext(cb, cq, injectorContractRoot);

    cq.multiselect(
        injectorContractRoot.get("compositeId").get("id").alias("injector_contract_id"),
        ctx.payloadJoin().get("id").alias("payload_id"),
        ctx.payloadJoin().get("type").alias("payload_type"),
        ctx.payloadJoin().get("status").alias("payload_status"),
        ctx.injectorJoin().get("type").alias("injector_type"),
        ctx.injectorJoin().get("name").alias("injector_name"),
        injectorContractRoot.get("labels").alias("injector_contract_labels"),
        ctx.payloadJoin().get("executionArch").alias("payload_execution_arch"),
        injectorContractRoot.get("platforms").alias("injector_contract_platforms"),
        injectorContractRoot.get("content").alias(INJECTOR_CONTRACT_CONTENT));

    List<Expression<?>> groupBy = new ArrayList<>(getCommonGroupBy(injectorContractRoot, ctx));
    groupBy.add(ctx.injectorJoin().get("type"));
    groupBy.add(ctx.injectorJoin().get("name"));
    cq.groupBy(groupBy);
  }

  private ThreatArsenalAction mapThreatArsenal(Tuple tuple) {
    String payloadId = tuple.get("payload_id", String.class);
    PayloadSimple payload =
        payloadId != null
            ? new PayloadSimple(
                payloadId,
                tuple.get("payload_type", String.class),
                tuple.get("collector_type", String.class),
                tuple.get("payload_status", Payload.PAYLOAD_STATUS.class),
                tuple.get("payload_approval_status", Payload.PAYLOAD_APPROVAL_STATUS.class))
            : null;

    return new ThreatArsenalAction(
        tuple.get("injector_contract_id", String.class),
        tuple.get("injector_contract_external_id", String.class),
        tuple.get("injector_contract_updated_at", Instant.class),
        tuple.get("injector_contract_labels", Map.class),
        tuple.get("injector_contract_injector_type", String.class),
        orEmpty(tuple.get("injector_contract_domains", String[].class)),
        tuple.get("injector_contract_platforms", Endpoint.PLATFORM_TYPE[].class),
        orEmpty(tuple.get("injector_contract_tags", String[].class)),
        payload,
        tuple.get("payload_version", String.class),
        payloadId != null ? tuple.get("payload_repository", String.class) != null : null,
        payloadId != null ? tuple.get("payload_revoked", Boolean.class) : null,
        payloadId != null ? tuple.get("payload_base", String.class) != null : null,
        orEmpty(tuple.get("injector_contract_attack_patterns", String[].class)),
        tuple.get("injector_contract_payload_author", String.class),
        tuple.get("injector_contract_payload_author_name", String.class),
        tuple.get("injector_contract_payload_author_type", String.class),
        tuple.get("injector_contract_grant_resource_id", String.class));
  }

  private ThreatArsenalActionWithContentOutput mapThreatArsenalContent(Tuple tuple) {
    return new ThreatArsenalActionWithContentOutput(
        tuple.get("injector_contract_id", String.class),
        tuple.get("payload_type", String.class),
        tuple.get("injector_type", String.class),
        tuple.get("injector_name", String.class),
        tuple.get("injector_contract_labels", Map.class),
        tuple.get("payload_execution_arch", Payload.PAYLOAD_EXECUTION_ARCH.class),
        tuple.get("injector_contract_platforms", Endpoint.PLATFORM_TYPE[].class),
        tuple.get(INJECTOR_CONTRACT_CONTENT, String.class));
  }

  private void selectForInjectorContractBase(
      @NotNull final CriteriaBuilder cb,
      @NotNull final CriteriaQuery<Tuple> cq,
      @NotNull final Root<InjectorContract> injectorContractRoot) {
    // SELECT
    cq.multiselect(
        injectorContractRoot.get("compositeId").get("id").alias("injector_contract_id"),
        injectorContractRoot.get("externalId").alias("injector_contract_external_id"),
        injectorContractRoot.get("updatedAt").alias("injector_contract_updated_at"));
  }

  private InjectorContractBaseOutput mapBase(Tuple tuple) {
    return new InjectorContractBaseOutput(
        tuple.get("injector_contract_id", String.class),
        tuple.get("injector_contract_external_id", String.class),
        tuple.get("injector_contract_updated_at", Instant.class));
  }

  /**
   * Converts input data to an injector contract entity.
   *
   * <p>Used during injector registration to create contract entities from input definitions.
   *
   * @param in the contract input data
   * @param injector the parent injector
   * @return the created injector contract (not yet persisted)
   */
  // TODO JRI => REFACTOR TO RELY ON INJECTOR SERVICE
  public InjectorContract convertInjectorFromInput(InjectorContractInput in, Injector injector) {
    InjectorContract injectorContract = new InjectorContract();
    injectorContract.setId(in.getId());
    injectorContract.setManual(in.isManual());
    injectorContract.setLabels(in.getLabels());
    injectorContract.addInjector(injector);
    injectorContract.setTenant(new Tenant(injector.getTenantId()));
    injectorContract.setContent(in.getContent());
    injectorContract.setAtomicTesting(in.isAtomicTesting());
    injectorContract.setPlatforms(in.getPlatforms());
    injectorContract.setExecutionThresholdMinutes(in.getExecutionThresholdMinutes());
    if (!in.getAttackPatternsExternalIds().isEmpty()) {
      List<AttackPattern> attackPatterns =
          fromIterable(
              attackPatternRepository.findAllByExternalIdInIgnoreCaseAndTenantId(
                  in.getAttackPatternsExternalIds(), injector.getTenantId()));
      injectorContract.setAttackPatterns(attackPatterns);
    } else {
      injectorContract.setAttackPatterns(new ArrayList<>());
    }
    if (!injector.isPayloads() && in.getDomains() != null) {
      injectorContract.setDomains(
          this.domainService.upserts(in.getDomains(), injector.getTenantId()));
    }
    return injectorContract;
  }

  /**
   * Shared base specification for the facet-count aggregations: current filters + text search +
   * access control, exactly like the search route.
   */
  private Specification<InjectorContract> facetBaseSpec(SearchPaginationInput input) {
    return facetBaseSpec(input, withLatestInstalledPayload());
  }

  /**
   * Same, keeping the version of each payload that {@code versionScope} keeps instead of the latest
   * installed one. A picker passes the same scope as its list search (e.g. approved payloads only)
   * so each count equals what the list shows.
   */
  private Specification<InjectorContract> facetBaseSpec(
      SearchPaginationInput input, Specification<InjectorContract> versionScope) {
    // The providing filter is matched by its dedicated builder, as on the search route. The
    // builder strips it from the filter group it reads, so it reads a copy: the facet endpoints
    // call this method several times on the same input.
    SearchPaginationInput copy = new SearchPaginationInput();
    copy.setTextSearch(input.getTextSearch());
    if (input.getFilterGroup() != null) {
      Filters.FilterGroup group = new Filters.FilterGroup();
      group.setMode(input.getFilterGroup().getMode());
      group.setFilters(
          input.getFilterGroup().getFilters() == null
              ? null
              : new ArrayList<>(input.getFilterGroup().getFilters()));
      copy.setFilterGroup(group);
    }
    ProvidingFilterSpecificationBuilder.ProvidingFilterContext providing =
        providingFilterSpecificationBuilder.extractProvidingFilter(copy);
    Specification<InjectorContract> searchSpec = computeSearchJpa(input.getTextSearch());
    Specification<InjectorContract> filterSpec =
        providingFilterSpecificationBuilder.combine(
            computeFilterGroupJpa(providing.searchInput().getFilterGroup()), providing, searchSpec);
    Specification<InjectorContract> visible =
        InjectorContractSpecification.hasAccessToInjectorContract(userService.currentUser());
    Specification<InjectorContract> accessSpec =
        visible.and(
            InjectorContractSpecification.onePerContractId(
                filterSpec.and(searchSpec).and(visible)));
    return Specification.<InjectorContract>unrestricted()
        .and(filterSpec)
        .and(searchSpec)
        .and(accessSpec)
        .and(versionScope);
  }

  /**
   * Computes the count of injector contracts grouped by domain.
   *
   * @param input the search and filtering criteria
   * @return the list of domain counts derived from effective contract associations
   */
  public List<InjectorContractDomainCountOutput> getDomainCounts(SearchPaginationInput input) {
    return getDomainCounts(input, withLatestInstalledPayload());
  }

  /** Same, for the versions {@code versionScope} keeps (see {@link #facetBaseSpec}). */
  public List<InjectorContractDomainCountOutput> getDomainCounts(
      SearchPaginationInput input, Specification<InjectorContract> versionScope) {
    CriteriaBuilder cb = entityManager.getCriteriaBuilder();
    Specification<InjectorContract> baseSpec = facetBaseSpec(input, versionScope);

    CriteriaQuery<InjectorContractDomainCountOutput> qDirect =
        cb.createQuery(InjectorContractDomainCountOutput.class);
    Root<InjectorContract> root = qDirect.from(InjectorContract.class);
    Join<InjectorContract, Domain> domainsJoin = root.join("domains", JoinType.INNER);

    Predicate predicate = baseSpec.toPredicate(root, qDirect, cb);
    if (predicate != null) {
      qDirect.where(predicate);
    }

    qDirect.multiselect(domainsJoin.get("id"), cb.countDistinct(root));
    qDirect.groupBy(domainsJoin.get("id"));

    return entityManager.createQuery(qDirect).getResultList();
  }

  /**
   * Distinct authors (with per-author contract counts) matching the given filters, resolving the
   * polymorphic author contract-first then payload (same coalesce as the Threat Arsenal
   * projection). Authorless contracts are excluded here - the UI exposes them via a dedicated "No
   * author" facet.
   */
  public List<InjectorContractAuthorCountOutput> getAuthorCounts(SearchPaginationInput input) {
    return getAuthorCounts(input, withLatestInstalledPayload());
  }

  /** Same, for the versions {@code versionScope} keeps (see {@link #facetBaseSpec}). */
  public List<InjectorContractAuthorCountOutput> getAuthorCounts(
      SearchPaginationInput input, Specification<InjectorContract> versionScope) {
    CriteriaBuilder cb = entityManager.getCriteriaBuilder();
    Specification<InjectorContract> baseSpec = facetBaseSpec(input, versionScope);

    CriteriaQuery<InjectorContractAuthorCountOutput> q =
        cb.createQuery(InjectorContractAuthorCountOutput.class);
    Root<InjectorContract> root = q.from(InjectorContract.class);
    Join<?, User> cAuthorUserJoin = root.join("author", JoinType.LEFT).join("user", JoinType.LEFT);
    Join<?, Organization> cAuthorOrgJoin =
        root.join("author", JoinType.LEFT).join("organization", JoinType.LEFT);
    Join<InjectorContract, Payload> payloadJoin = root.join("payload", JoinType.LEFT);
    Join<?, User> pAuthorUserJoin =
        payloadJoin.join("author", JoinType.LEFT).join("user", JoinType.LEFT);
    Join<?, Organization> pAuthorOrgJoin =
        payloadJoin.join("author", JoinType.LEFT).join("organization", JoinType.LEFT);

    Expression<String> authorId =
        cb.<String>coalesce()
            .value(cAuthorUserJoin.get("id"))
            .value(cAuthorOrgJoin.get("id"))
            .value(pAuthorUserJoin.get("id"))
            .value(pAuthorOrgJoin.get("id"));
    Expression<String> authorName =
        cb.<String>coalesce()
            .value(AuthorJoins.userName(cb, cAuthorUserJoin))
            .value(cAuthorOrgJoin.get("name"))
            .value(AuthorJoins.userName(cb, pAuthorUserJoin))
            .value(pAuthorOrgJoin.get("name"));
    Expression<String> authorType =
        cb.<String>selectCase()
            .when(cb.isNotNull(cAuthorUserJoin.get("id")), cb.literal("user"))
            .when(cb.isNotNull(cAuthorOrgJoin.get("id")), cb.literal("organization"))
            .when(cb.isNotNull(pAuthorUserJoin.get("id")), cb.literal("user"))
            .when(cb.isNotNull(pAuthorOrgJoin.get("id")), cb.literal("organization"))
            .otherwise(cb.nullLiteral(String.class));

    Predicate predicate = baseSpec.toPredicate(root, q, cb);
    Predicate hasAuthor = cb.isNotNull(authorId);
    q.where(predicate != null ? cb.and(predicate, hasAuthor) : hasAuthor);
    q.multiselect(authorId, authorName, authorType, cb.countDistinct(root));
    q.groupBy(authorId, authorName, authorType);

    return entityManager.createQuery(q).getResultList();
  }

  /**
   * Number of contracts per platform under the given filters. JPA criteria cannot group by the
   * {@code text[]} platforms column, so one query reads each matching contract's platforms and they
   * are counted here.
   */
  public Map<String, Long> getPlatformCounts(SearchPaginationInput input) {
    return getPlatformCounts(input, withLatestInstalledPayload());
  }

  /** Same, for the versions {@code versionScope} keeps (see {@link #facetBaseSpec}). */
  public Map<String, Long> getPlatformCounts(
      SearchPaginationInput input, Specification<InjectorContract> versionScope) {
    CriteriaBuilder cb = entityManager.getCriteriaBuilder();
    Specification<InjectorContract> baseSpec = facetBaseSpec(input, versionScope);

    CriteriaQuery<Tuple> q = cb.createTupleQuery();
    Root<InjectorContract> root = q.from(InjectorContract.class);
    Predicate predicate = baseSpec.toPredicate(root, q, cb);
    if (predicate != null) {
      q.where(predicate);
    }
    q.multiselect(root.get("compositeId"), root.get("platforms")).distinct(true);

    Map<String, Long> counts = new LinkedHashMap<>();
    for (Endpoint.PLATFORM_TYPE platform : Endpoint.PLATFORM_TYPE.values()) {
      counts.put(platform.name(), 0L);
    }
    for (Tuple tuple : entityManager.createQuery(q).getResultList()) {
      Endpoint.PLATFORM_TYPE[] platforms = (Endpoint.PLATFORM_TYPE[]) tuple.get(1);
      if (platforms != null) {
        Arrays.stream(platforms).distinct().forEach(p -> counts.merge(p.name(), 1L, Long::sum));
      }
    }
    return counts;
  }

  /**
   * Number of contracts per payload status under the given filters. Contracts without a payload
   * carry no status and are excluded (like the author facet excludes authorless contracts).
   */
  public Map<String, Long> getStatusCounts(SearchPaginationInput input) {
    return getStatusCounts(input, withLatestInstalledPayload());
  }

  /** Same, for the versions {@code versionScope} keeps (see {@link #facetBaseSpec}). */
  public Map<String, Long> getStatusCounts(
      SearchPaginationInput input, Specification<InjectorContract> versionScope) {
    CriteriaBuilder cb = entityManager.getCriteriaBuilder();
    Specification<InjectorContract> baseSpec = facetBaseSpec(input, versionScope);

    CriteriaQuery<Tuple> q = cb.createTupleQuery();
    Root<InjectorContract> root = q.from(InjectorContract.class);
    Join<InjectorContract, Payload> payloadJoin = root.join("payload", JoinType.LEFT);
    Path<Payload.PAYLOAD_STATUS> status = payloadJoin.get("status");

    Predicate predicate = baseSpec.toPredicate(root, q, cb);
    Predicate hasStatus = cb.isNotNull(status);
    q.where(predicate != null ? cb.and(predicate, hasStatus) : hasStatus);
    q.multiselect(status, cb.countDistinct(root));
    q.groupBy(status);

    Map<String, Long> counts = new LinkedHashMap<>();
    for (Tuple tuple : entityManager.createQuery(q).getResultList()) {
      counts.put(String.valueOf(tuple.get(0)), (Long) tuple.get(1));
    }
    return counts;
  }

  /** How many contracts the filters, search and access keep within {@code versionScope}. */
  public long countWithin(
      SearchPaginationInput input, Specification<InjectorContract> versionScope) {
    CriteriaBuilder cb = entityManager.getCriteriaBuilder();
    CriteriaQuery<Long> q = cb.createQuery(Long.class);
    Root<InjectorContract> root = q.from(InjectorContract.class);
    Predicate predicate = facetBaseSpec(input, versionScope).toPredicate(root, q, cb);
    if (predicate != null) {
      q.where(predicate);
    }
    q.select(cb.countDistinct(root));
    return entityManager.createQuery(q).getSingleResult();
  }

  /**
   * Number of contracts per payload approval status under the given filters, so the Threat Arsenal
   * sidebar can display live counts on its approval facet. Payload-less contracts are not counted:
   * they need no approval.
   */
  public Map<String, Long> getApprovalStatusCounts(
      SearchPaginationInput input, Specification<InjectorContract> versionScope) {
    CriteriaBuilder cb = entityManager.getCriteriaBuilder();
    Specification<InjectorContract> baseSpec = facetBaseSpec(input, versionScope);

    CriteriaQuery<Tuple> q = cb.createTupleQuery();
    Root<InjectorContract> root = q.from(InjectorContract.class);
    Join<InjectorContract, Payload> payloadJoin = root.join("payload", JoinType.INNER);
    // The status of the version each row shows (the latest one in the Threat Arsenal).
    Path<Payload.PAYLOAD_APPROVAL_STATUS> status = payloadJoin.get("approvalStatus");

    Predicate predicate = baseSpec.toPredicate(root, q, cb);
    if (predicate != null) {
      q.where(predicate);
    }
    q.multiselect(status, cb.countDistinct(root));
    q.groupBy(status);

    Map<String, Long> counts = new LinkedHashMap<>();
    for (Tuple tuple : entityManager.createQuery(q).getResultList()) {
      counts.put(String.valueOf(tuple.get(0)), (Long) tuple.get(1));
    }
    return counts;
  }

  /**
   * Number of contracts per kill chain phase under the given filters (through the attack pattern
   * relation), so the inject-contract picker sidebar can display live counts on its kill chain
   * facets like the domain and platform ones.
   */
  public Map<String, Long> getKillChainPhaseCounts(SearchPaginationInput input) {
    return getKillChainPhaseCounts(input, withLatestInstalledPayload());
  }

  /** Same, for the versions {@code versionScope} keeps (see {@link #facetBaseSpec}). */
  public Map<String, Long> getKillChainPhaseCounts(
      SearchPaginationInput input, Specification<InjectorContract> versionScope) {
    CriteriaBuilder cb = entityManager.getCriteriaBuilder();
    Specification<InjectorContract> baseSpec = facetBaseSpec(input, versionScope);

    CriteriaQuery<Tuple> q = cb.createTupleQuery();
    Root<InjectorContract> root = q.from(InjectorContract.class);
    Join<InjectorContract, AttackPattern> attackPatternJoin =
        root.join("attackPatterns", JoinType.INNER);
    Join<AttackPattern, KillChainPhase> phaseJoin =
        attackPatternJoin.join("killChainPhases", JoinType.INNER);

    Predicate predicate = baseSpec.toPredicate(root, q, cb);
    if (predicate != null) {
      q.where(predicate);
    }
    q.multiselect(phaseJoin.get("id"), cb.countDistinct(root));
    q.groupBy(phaseJoin.get("id"));

    Map<String, Long> counts = new LinkedHashMap<>();
    for (Tuple tuple : entityManager.createQuery(q).getResultList()) {
      counts.put(String.valueOf(tuple.get(0)), (Long) tuple.get(1));
    }
    return counts;
  }

  /**
   * The built-in contracts are NOT copied from the default tenant. A tenant's own built-in
   * injectors register them from their code declarations later in the same onboarding, through
   * {@code ManagerFactory}, which declares this manager as a prerequisite. The optional ones (OVH,
   * OpenCTI) appear once their connector is configured for that tenant, which is what they mean.
   *
   * <p>Copying them instead read the default tenant's rows across the tenant boundary and carried
   * its link ids into the new tenant. No data pack consumes a contract between the two steps, so
   * there is nothing to bridge.
   */
  @Override
  public void createDependencyForTenant(Tenant tenant) {
    // Nothing to provision: see the javadoc above.
  }

  @Override
  public List<Class<? extends DependenciesManager>> getPrerequisite() {
    // Nothing to order against: this manager provisions no contract. The dependency on
    // DomainService existed only so the copies could relink to the new tenant's domains.
    return List.of();
  }

  @Override
  public void deleteDependencyForTenant(String tenantId) throws DependenciesManagerException {
    try {
      for (String injectorContractId : listDefaultInjectorContract) {
        injectorContractRepository.deleteById(new InjectorContractId(injectorContractId, tenantId));
      }

    } catch (Exception e) {
      log.error(
          "Failed to create default injector contracts for tenant {}: {}",
          tenantId,
          e.getMessage());
      throw new DependenciesManagerException(
          "Failed to create default injector contracts for tenant " + tenantId, e);
    }
  }
}
