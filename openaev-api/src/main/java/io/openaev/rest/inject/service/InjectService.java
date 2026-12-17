package io.openaev.rest.inject.service;

import static io.openaev.database.model.CollectExecutionStatus.COLLECTING;
import static io.openaev.database.model.ExecutionStatus.*;
import static io.openaev.database.model.Filters.isEmptyFilterGroup;
import static io.openaev.database.model.InjectorContract.CONTRACT_ELEMENT_CONTENT_KEY_ASSETS;
import static io.openaev.database.model.InjectorContract.CONTRACT_ELEMENT_CONTENT_KEY_ASSET_GROUPS;
import static io.openaev.database.model.InjectorContract.CONTRACT_ELEMENT_CONTENT_KEY_TARGETED_PROPERTY;
import static io.openaev.database.model.Payload.PAYLOAD_EXECUTION_ARCH.*;
import static io.openaev.database.specification.InjectSpecification.*;
import static io.openaev.helper.CryptoHelper.hashWithSHA256;
import static io.openaev.helper.StreamHelper.fromIterable;
import static io.openaev.helper.StreamHelper.iterableToSet;
import static io.openaev.injectors.channel.ChannelContract.CHANNEL_PUBLISH;
import static io.openaev.rest.exception.CredentialResolutionException.ErrorCode.CREDENTIAL_ACCESS_DENIED;
import static io.openaev.rest.exception.CredentialResolutionException.ErrorCode.CREDENTIAL_INACTIVE;
import static io.openaev.rest.exception.CredentialResolutionException.ErrorCode.CREDENTIAL_NOT_FOUND;
import static io.openaev.service.InjectExpectationUtils.extractAssetIdsFromInjectExpectationsResults;
import static io.openaev.utils.AgentUtils.isPrimaryAgent;
import static io.openaev.utils.FilterUtilsJpa.computeFilterGroupJpa;
import static io.openaev.utils.InjectUtils.extractInjectExpectationsFromInjects;
import static io.openaev.utils.MarkingUtils.markingIds;
import static io.openaev.utils.StringUtils.duplicateString;
import static io.openaev.utils.mapper.InjectStatusMapper.toExecutionTracesOutput;
import static io.openaev.utils.pagination.SearchUtilsJpa.computeSearchJpa;
import static java.time.Instant.now;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.config.cache.LicenseCacheManager;
import io.openaev.config.cache.MarkingClearanceCacheManager;
import io.openaev.context.MarkingCtx;
import io.openaev.context.TxCtx;
import io.openaev.database.audit.BaseEvent;
import io.openaev.database.audit.IndexEvent;
import io.openaev.database.audit.ModelBaseListener;
import io.openaev.database.model.*;
import io.openaev.database.repository.*;
import io.openaev.database.specification.InjectSpecification;
import io.openaev.database.specification.SpecificationUtils;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.execution.ExecutableInject;
import io.openaev.healthcheck.dto.HealthCheck;
import io.openaev.healthcheck.enums.ExternalServiceDependency;
import io.openaev.healthcheck.utils.HealthCheckUtils;
import io.openaev.injector_contract.ContractTargetedProperty;
import io.openaev.injector_contract.fields.ContractFieldType;
import io.openaev.injectors.email.service.ImapService;
import io.openaev.injectors.email.service.SmtpService;
import io.openaev.rest.atomic_testing.form.ExecutionTraceOutput;
import io.openaev.rest.atomic_testing.form.InjectResultOverviewOutput;
import io.openaev.rest.atomic_testing.form.InjectStatusOutput;
import io.openaev.rest.collector.service.CollectorService;
import io.openaev.rest.document.DocumentService;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.CredentialResolutionException;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.exception.ForbiddenException;
import io.openaev.rest.exception.LicenseRestrictionException;
import io.openaev.rest.inject.InjectLinksInitializer;
import io.openaev.rest.inject.form.*;
import io.openaev.rest.inject.output.AgentsAndAssetsAgentless;
import io.openaev.rest.injector_contract.InjectorContractService;
import io.openaev.rest.injector_contract.input.InjectorContractSearchPaginationInput;
import io.openaev.rest.injector_contract.output.InjectorContractBaseOutput;
import io.openaev.rest.injector_contract.output.InjectorContractFullOutput;
import io.openaev.rest.kill_chain_phase.KillChainPhaseInitializer;
import io.openaev.rest.security.SecurityExpression;
import io.openaev.rest.security.SecurityExpressionHandler;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.rest.tag.TagService;
import io.openaev.secrets.service.SecretReferenceService;
import io.openaev.service.*;
import io.openaev.service.finding.FindingOccurrenceService;
import io.openaev.service.payload_approval.PayloadApprovalGate;
import io.openaev.service.threat_arsenal.ThreatArsenalService;
import io.openaev.service.utils.BulkOperationMonitor;
import io.openaev.telemetry.metric_collectors.CredentialMetricCollector;
import io.openaev.utils.FilterUtilsJpa;
import io.openaev.utils.InjectContentUtils;
import io.openaev.utils.InjectUtils;
import io.openaev.utils.JpaUtils;
import io.openaev.utils.TargetType;
import io.openaev.utils.TxCtxScopeUtils;
import io.openaev.utils.injector_contract.InjectorContractContentUtils;
import io.openaev.utils.mapper.InjectMapper;
import io.openaev.utils.mapper.InjectStatusMapper;
import jakarta.annotation.Nullable;
import jakarta.annotation.Resource;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Subquery;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.*;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Triple;
import org.hibernate.Hibernate;
import org.hibernate.LazyInitializationException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.expression.method.MethodSecurityExpressionHandler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;

@RequiredArgsConstructor
@Service
@Slf4j
public class InjectService {
  static final String AGENT_ACCESS_DENIED = "Agent is not allowed to act on this inject";
  private static final int LOGGED_ID_MAX_LENGTH = 64;

  private final TeamRepository teamRepository;
  private final SecretReferenceService secretReferenceService;
  private final ExecutionTraceRepository executionTraceRepository;
  private final AssetService assetService;
  private final AssetGroupService assetGroupService;
  private final InjectAgentResolverService injectAgentResolverService;
  private final MarkingClearanceCacheManager markingClearanceCacheManager;
  private final PreviewFeatureService previewFeatureService;
  private final PayloadApprovalGate payloadApprovalGate;
  private final AiTargetRepository aiTargetRepository;
  private final CollectorService collectorService;
  private final EnterpriseEditionService enterpriseEditionService;
  private final EndpointService endpointService;
  private final InjectRepository injectRepository;
  private final InjectAuthorisationRepository injectAuthorisationRepository;
  private final InjectDocumentRepository injectDocumentRepository;
  private final GrantRepository grantRepository;
  private final InjectorService injectorService;
  private final InjectStatusRepository injectStatusRepository;
  private final InjectMapper injectMapper;
  private final MethodSecurityExpressionHandler methodSecurityExpressionHandler;
  private final UserService userService;
  // Lazy: PermissionService is built from this service.
  private final ObjectProvider<PermissionService> permissionServiceProvider;
  private final InjectorContractService injectorContractService;
  private final TagRuleService tagRuleService;
  private final TagService tagService;
  private final DocumentService documentService;
  private final InjectStatusMapper injectStatusMapper;
  private final TagRepository tagRepository;
  private final PayloadRepository payloadRepository;
  private final AgentService agentService;
  private final SmtpService smtpService;
  private final ImapService imapService;
  private final HealthCheckUtils healthCheckUtils;
  private final InjectorContractContentUtils injectorContractContentUtils;
  private final InjectUtils injectUtils;
  private final ThreatArsenalService threatArsenalService;
  private final ApplicationEventPublisher eventPublisher;
  private final BulkOperationMonitor bulkOperationMonitor;
  private final InjectStatusService injectStatusService;
  private final FindingOccurrenceService findingOccurrenceService;
  private final CredentialMetricCollector credentialMetricCollector;

  private final LicenseCacheManager licenseCacheManager;
  @Resource protected ObjectMapper mapper;

  private static final int INJECTOR_CONTRACT_PAGE_SIZE = 100;

  private SecurityExpression getAmbientSecurityExpression() {
    return ((SecurityExpressionHandler) methodSecurityExpressionHandler).getSecurityExpression();
  }

  // -- CRUD --

  public Inject createAndSaveInject(
      @NotNull final TxCtx ctx,
      @Nullable final Exercise exercise,
      @Nullable final Scenario scenario,
      @NotNull final InjectInput input) {
    Inject inject = buildInject(ctx, exercise, scenario, input);
    Inject savedInject = injectRepository.save(inject);
    credentialMetricCollector.addNewlyAttachedCredentialsToInjectMetric(inject, Set.of());
    return savedInject;
  }

  public List<Inject> createAndSaveInjectList(
      @NotNull final TxCtx ctx,
      @Nullable final Exercise exercise,
      @Nullable final Scenario scenario,
      List<InjectInput> injectInputs) {

    List<Inject> injects = new ArrayList<>();
    injectInputs.forEach(
        injectInput -> injects.add(buildInject(ctx, exercise, scenario, injectInput)));
    List<Inject> savedInjects = injectRepository.saveAll(injects);
    injects.forEach(
        inject ->
            credentialMetricCollector.addNewlyAttachedCredentialsToInjectMetric(inject, Set.of()));
    return savedInjects;
  }

  private Inject buildInject(
      @NotNull final TxCtx ctx,
      @Nullable final Exercise exercise,
      @Nullable final Scenario scenario,
      @NotNull final InjectInput input) {
    if (exercise == null && scenario == null || exercise != null && scenario != null) {
      throw new IllegalArgumentException("Exactly one of exercise or scenario should be present");
    }

    // Resolved in the parent's own tenant, not the request's ambient scope: a built-in contract id
    // repeats across tenants (#8485), and a caller creating this inject can belong to several.
    String parentTenantId =
        exercise != null ? exercise.getTenant().getId() : scenario.getTenant().getId();
    InjectorContract injectorContract =
        this.injectorContractService.injectorContractInTenant(
            input.getInjectorContract(), parentTenantId);
    // Only an approved payload can be picked for an inject (payload-less actions always can).
    payloadApprovalGate.requireApproved(
        "Adding this action to an inject",
        injectorContract.getPayload(),
        ResourceType.INJECT,
        null);

    if (injectorContract.getConvertedContent() == null) {
      injectorContract.setConvertedContent(convertContent(injectorContract.getContent()));
    }

    // Get common attributes
    Injector injector = injectUtils.resolveInjector(input.getInjectorId(), injectorContract);
    Inject inject =
        input.toInject(
            exercise != null ? exercise.getTenant() : scenario.getTenant(),
            injectorContract,
            injector);
    inject.setUser(this.userService.currentUser());
    inject.setTeams(
        fromIterable(teamRepository.findAllByIdInTenant(input.getTeams(), parentTenantId)));
    inject.setAssets(fromIterable(assetService.assets(input.getAssets(), parentTenantId)));
    inject.setSecretReferences(
        secretReferenceService.secretReferences(input.getSecretReferences(), parentTenantId));
    inject.setTags(tagService.tagSet(input.getTagIds(), parentTenantId));
    List<InjectDocument> injectDocuments =
        input.getDocuments().stream()
            .map(
                i ->
                    i.toDocument(
                        documentService.documentInTenant(i.getDocumentId(), parentTenantId),
                        inject))
            .toList();
    inject.setDocuments(injectDocuments);
    // Set dependencies
    if (input.getDependsOn() != null) {
      inject
          .getDependsOn()
          .addAll(
              input.getDependsOn().stream()
                  .map(
                      injectDependencyInput ->
                          injectDependencyInput.toInjectDependency(
                              inject,
                              injectInScope(
                                  ctx,
                                  injectDependencyInput.getRelationship().getInjectParentId())))
                  .toList());
    }

    Set<Tag> tags = new HashSet<>();
    // EXERCISE
    if (exercise != null) {
      tags = exercise.getTags();
      InjectUtils.attachToExercise(inject, exercise);
      // Linked documents directly to the exercise
      inject
          .getDocuments()
          .forEach(
              document -> {
                if (!document.getDocument().getExercises().contains(exercise)) {
                  exercise.getDocuments().add(document.getDocument());
                }
              });
    }
    // SCENARIO
    if (scenario != null) {
      tags = scenario.getTags();
      InjectUtils.attachToScenario(inject, scenario);
      // Linked documents directly to the scenario
      inject
          .getDocuments()
          .forEach(
              document -> {
                if (!document.getDocument().getScenarios().contains(scenario)) {
                  scenario.getDocuments().add(document.getDocument());
                }
              });
    }

    // verify if inject is not manual/sms/emails...
    if (this.canApplyTargetType(inject, TargetType.ASSETS_GROUPS)) {
      // add default asset groups
      inject.setAssetGroups(
          this.tagRuleService.applyTagRuleToInjectCreation(
              tags.stream().map(Tag::getId).toList(),
              assetGroupService.assetGroups(input.getAssetGroups(), parentTenantId)));
    }

    // if inject content is null we add the defaults from the injector contract
    // this is the case when creating an inject from OpenCti
    if (inject.getContent() == null || inject.getContent().isEmpty()) {
      inject.setContent(
          injectorContractContentUtils.getDynamicInjectorContractFieldsForInject(injectorContract));
    }
    injectorContractContentUtils.unwrapSingleChoiceValues(injectorContract, inject.getContent());
    checkAssetGroupReferences(injectorContract, inject.getContent(), parentTenantId);

    return inject;
  }

  /**
   * Refuses an inject content whose asset group reference fields name a group that is not an asset
   * group of the inject's tenant: an unknown id and a group of another tenant are answered alike.
   * The form only offers the tenant's groups; this holds the same rule for an API write.
   *
   * @throws BadRequestException naming the field and the ids not found
   */
  void checkAssetGroupReferences(
      @Nullable final InjectorContract injectorContract,
      @Nullable final JsonNode content,
      @NotBlank final String tenantId) {
    for (String key :
        injectorContractContentUtils.fieldKeysOfType(
            injectorContract, ContractFieldType.AssetGroupReference)) {
      List<String> ids = InjectorContractContentUtils.idsOf(content, key);
      if (ids.isEmpty()) {
        continue;
      }
      Set<String> found =
          assetGroupService.assetGroups(ids, tenantId).stream()
              .map(AssetGroup::getId)
              .collect(Collectors.toSet());
      List<String> missing = ids.stream().filter(id -> !found.contains(id)).distinct().toList();
      if (!missing.isEmpty()) {
        throw new BadRequestException(
            "Field " + key + ": asset group not found: " + String.join(", ", missing));
      }
    }
  }

  /**
   * The tenant of each given inject, as {@code [inject_id, tenant_id]} rows read from the inject's
   * own column, in the caller's tenant scope. For the callers that resolve an inject's owner before
   * acting in its tenant; an unknown inject and an inject outside the scope are absent from the
   * result.
   */
  public List<Object[]> findTenantIdsByInjectIds(Collection<String> injectIds) {
    return injectRepository.findTenantIdsByInjectIds(injectIds);
  }

  /**
   * Loads an inject by primary key, in no request scope. For background work and for a row the
   * caller has just created or already guarded; a request that receives the id uses {@link
   * #inject(TxCtx, String)}.
   */
  public Inject inject(@NotBlank final String injectId) {
    return this.injectRepository
        .findById(injectId)
        .orElseThrow(() -> new ElementNotFoundException("Inject not found with id: " + injectId));
  }

  /**
   * Looks an inject up by id inside the request's tenant scope: the path tenant on the tenant
   * route, the {@code X-Tenant-Ids} selector or the caller's memberships on the non-prefixed route.
   * The by-id load runs under the transaction's tenant scope, and the row is kept only when its
   * tenant lies in the request's scope.
   *
   * <p>Carries its own read-only transaction so the request's tenant scope reaches the lookup even
   * when the caller runs under {@code Propagation.SUPPORTS} with no transaction already open: the
   * guard then opens a short one of its own instead of running unscoped.
   */
  @Transactional(readOnly = true)
  public Optional<Inject> findInScope(@NotNull final TxCtx ctx, @NotBlank final String injectId) {
    return doFindInScope(ctx, injectId);
  }

  /** Loads an inject inside the request's tenant scope. Throws if not found there. */
  @Transactional(readOnly = true)
  public Inject inject(@NotNull final TxCtx ctx, @NotBlank final String injectId) {
    return injectInScope(ctx, injectId);
  }

  /** Validates that the inject exists inside the request's tenant scope. Throws if not. */
  @Transactional(readOnly = true)
  public void existsInScope(@NotNull final TxCtx ctx, @NotBlank final String injectId) {
    if (doFindInScope(ctx, injectId).isEmpty()) {
      throw new ElementNotFoundException("Inject not found with id: " + injectId);
    }
  }

  /**
   * Body of {@link #inject(TxCtx, String)}, for the callers of this class that already run inside
   * the request's transaction.
   */
  private Inject injectInScope(final TxCtx ctx, final String injectId) {
    return doFindInScope(ctx, injectId)
        .orElseThrow(() -> new ElementNotFoundException("Inject not found with id: " + injectId));
  }

  /**
   * Body of {@link #findInScope}. Kept un-annotated so {@link #inject(TxCtx, String)} and {@link
   * #existsInScope} can reuse it without the intra-class {@code @Transactional} self-invocation
   * trap (a same-class call bypasses the Spring proxy). Must be called inside a transaction; each
   * of the three public entry points above carries its own.
   */
  private Optional<Inject> doFindInScope(final TxCtx ctx, final String injectId) {
    Set<String> scope = TxCtxScopeUtils.tenantIdsFromHTTPCtx(ctx);
    return this.injectRepository
        .findById(injectId)
        .filter(inject -> scope.contains(inject.getTenant().getId()));
  }

  /**
   * Find an inject or return null value
   *
   * @param injectId inject ID to search
   * @return the inject found or null if none matched the ID
   */
  public Inject findInjectOrNull(@NotBlank final String injectId) {
    if (injectId == null) {
      return null;
    }
    return this.injectRepository.findById(injectId).orElse(null);
  }

  /**
   * Tenant gate of the implant endpoints, run before {@link #checkAgentTargetsInject} and {@link
   * #checkAgentMayReportOnInject}: the inject must belong to a tenant of the request's scope. Reads
   * the inject's tenant column only, by primary key, then compares it with the scope in Java, the
   * test {@link #findInScope} applies, without loading the inject: it runs on every implant
   * callback, under the per-inject lock. The read itself is narrowed to the request's scope, so an
   * inject of another tenant is not found and is refused like an unknown one.
   *
   * <p>An unknown inject and an inject of another tenant are refused alike (403, the message of the
   * agent checks), so the implant endpoints do not reveal whether an inject id exists.
   *
   * @param ctx the request's tenant scope
   * @param injectId the inject the implant is acting on
   * @return the tenant of the inject
   * @throws ForbiddenException if the inject does not exist or is not in the request's scope
   */
  @Transactional(readOnly = true)
  public String requireInScopeForAgent(@NotNull final TxCtx ctx, final String injectId) {
    Set<String> scope = TxCtxScopeUtils.tenantIdsFromHTTPCtx(ctx);
    Optional<String> injectTenant =
        injectId == null
            ? Optional.empty()
            : injectRepository.findTenantIdsByInjectIds(List.of(injectId)).stream()
                .map(row -> (String) row[1])
                .filter(scope::contains)
                .findFirst();
    if (injectTenant.isEmpty()) {
      log.warn(
          "Agent access to inject denied: inject {} is not in the request's scope",
          forLog(injectId));
      throw new ForbiddenException(AGENT_ACCESS_DENIED);
    }
    return injectTenant.get();
  }

  /** A path variable the caller chose: no line break, bounded, so it stays on one log line. */
  private static String forLog(final String injectId) {
    if (injectId == null) {
      return null;
    }
    String oneLine = injectId.replace("\r", "").replace("\n", "");
    return oneLine.length() > LOGGED_ID_MAX_LENGTH
        ? oneLine.substring(0, LOGGED_ID_MAX_LENGTH)
        : oneLine;
  }

  /**
   * Object-level authorization gate shared by the implant endpoints (executable payload retrieval
   * and execution callback). The service-account bearer token carrying AGENT_RUNTIME_ACCESS is
   * shared across every agent, so the {@code @AccessControl} capability check alone does not prove
   * the caller is entitled to act on a specific inject for a specific agent. Reject the request
   * (403) unless the given primary agent's asset is targeted by the inject, either directly or
   * through one of its asset groups (static or dynamic membership).
   *
   * <p>Runs on every implant callback, under the per-inject lock: only ids are read, the inject and
   * the agent are never loaded. The cheapest check (direct and static-group targets) runs first;
   * the inject's asset groups and the agent's asset are only loaded when it fails.
   *
   * <p>Every failure (unknown inject, unknown or non-primary agent, agent without asset, agent not
   * targeted) maps to the same 403 and message, so the endpoints do not reveal whether an inject or
   * agent id exists.
   *
   * @param injectId the inject the agent is acting on
   * @param agentId the agent reported by the implant
   * @throws ForbiddenException if the agent is not a target of the inject
   */
  public void checkAgentTargetsInject(String injectId, String agentId) {
    if (injectId == null || agentId == null || !isInjectTarget(injectId, agentId)) {
      denyAgentAccess(injectId, agentId);
    }
  }

  /**
   * Object-level authorization gate of the implant execution callback. Same contract as {@link
   * #checkAgentTargetsInject}, except that an agent granted the inject at launch keeps the right to
   * report on it: its outputs and its final COMPLETE must not be lost, nor the inject left pending,
   * because the inject's targets were edited (or a dynamic group stopped matching) mid-execution.
   * The agent is accepted when it holds an expectation or an execution trace on the inject, or when
   * it is currently a target. The payload retrieval keeps the strict {@link
   * #checkAgentTargetsInject}: nothing was granted yet at that point.
   *
   * @param injectId the inject the agent is reporting on
   * @param agentId the agent reported by the implant
   * @throws ForbiddenException if the agent was neither granted nor targeted by the inject
   */
  public void checkAgentMayReportOnInject(String injectId, String agentId) {
    if (injectId == null
        || agentId == null
        || !(agentService.isPrimaryAgentGrantedInject(agentId, injectId)
            || isInjectTarget(injectId, agentId))) {
      denyAgentAccess(injectId, agentId);
    }
  }

  private void denyAgentAccess(String injectId, String agentId) {
    log.warn("Agent access to inject denied: inject {}, agent {}", injectId, agentId);
    throw new ForbiddenException(AGENT_ACCESS_DENIED);
  }

  private boolean isInjectTarget(String injectId, String agentId) {
    if (agentService.isPrimaryAgentAssetStaticallyTargetedByInject(agentId, injectId)) {
      return true;
    }
    // Dynamic membership costs one id-constrained query per dynamic group, so the (potentially
    // large) dynamic member lists are never materialized.
    List<AssetGroup> dynamicGroups =
        assetGroupService.assetGroupsOfInject(injectId).stream()
            .filter(group -> !isEmptyFilterGroup(group.getDynamicFilter()))
            .toList();
    if (dynamicGroups.isEmpty()) {
      return false;
    }
    return agentService
        .findPrimaryAgentAsset(agentId)
        .map(
            asset ->
                dynamicGroups.stream()
                    .anyMatch(group -> assetGroupService.isAssetInDynamicGroup(asset, group)))
        .orElse(false);
  }

  /**
   * Builds an Inject object based on the provided InjectorContract, title, description and enabled
   *
   * @param injectorContract the InjectorContract associated with the Inject
   * @param title the title of the Inject
   * @param description the description of the Inject
   * @param enabled indicates whether the Inject is enabled or not
   * @return the inject object built
   */
  public Inject buildInject(
      InjectorContract injectorContract, String title, String description, Boolean enabled) {
    Inject inject = new Inject();
    inject.setTitle(title);
    inject.setDescription(description);
    inject.setInjectorContract(injectorContract);
    inject.setInjector(injectUtils.resolveInjector(null, injectorContract));
    inject.setDependsDuration(0L);
    inject.setEnabled(enabled);
    inject.setContent(
        injectorContractContentUtils.getDynamicInjectorContractFieldsForInject(injectorContract));
    return inject;
  }

  /**
   * Builds a technical Inject object from the provided InjectorContract and AttackPattern.
   *
   * @param injectorContract the InjectorContract to build the Inject from
   * @param identifier the AttackPattern or Vulnerability associated with the Inject
   * @param name the AttackPattern or Vulnerability associated with the Inject; when blank (a
   *     vulnerability with no CISA name) the title carries the identifier and the contract label
   *     only, never {@code null}
   * @return the built Inject object
   */
  public Inject buildTechnicalInject(
      InjectorContract injectorContract, String identifier, String name) {
    return buildInject(
        injectorContract, technicalInjectTitle(injectorContract, identifier, name), null, true);
  }

  /** The title of a technical inject: {@code [identifier] name - contract label}, no blank part. */
  static String technicalInjectTitle(
      InjectorContract injectorContract, String identifier, String name) {
    String contractLabel =
        injectorContract.getLabels() == null ? null : injectorContract.getLabels().get("en");
    StringBuilder title = new StringBuilder();
    if (identifier != null && !identifier.isBlank()) {
      title.append('[').append(identifier.trim()).append(']');
    }
    for (String part : new String[] {name, contractLabel}) {
      if (part == null || part.isBlank()) {
        continue;
      }
      if (!title.isEmpty()) {
        title.append(title.charAt(title.length() - 1) == ']' ? " " : " - ");
      }
      title.append(part.trim());
    }
    return title.toString();
  }

  /** Deletes the given injects. */
  @Transactional(rollbackFor = Exception.class)
  public void deleteAllByIds(TxCtx ctx, List<String> injectIds) {
    deleteInjects(injectIds);
  }

  // Non-transactional body shared by both @Transactional entry points (no self-invocation).
  private void deleteInjects(List<String> injectIds) {
    if (!CollectionUtils.isEmpty(injectIds)) {
      injectRepository.deleteByAllIdsNative(injectIds);
      // Native delete: no JPA lifecycle event fires, notify the search engine explicitly so the
      // inject docs (and their expectation/finding docs via dependency cascade) are removed.
      injectIds.forEach(
          id -> eventPublisher.publishEvent(new IndexEvent(ModelBaseListener.DATA_DELETE, id)));
    }
  }

  /**
   * Delete all injects given as params
   *
   * @param injects the injects to delete
   */
  @Transactional(rollbackFor = Exception.class)
  public void deleteAll(List<Inject> injects) {
    if (!CollectionUtils.isEmpty(injects)) {
      injectRepository.deleteAll(injects);
    }
  }

  /**
   * Find all injects belonging to the given simulation.
   *
   * @param simulationId the simulation ID
   * @return the list of injects for this simulation
   */
  public List<Inject> findBySimulationId(String simulationId) {
    return injectRepository.findByExerciseId(simulationId);
  }

  /**
   * Save all injects given as params
   *
   * @param injects the injects to save
   */
  @Transactional(rollbackFor = Exception.class)
  public List<Inject> saveAll(List<Inject> injects) {
    if (!CollectionUtils.isEmpty(injects)) {
      return injectRepository.saveAll(injects);
    }
    // empty collection
    return injects;
  }

  // -- SPECIFIC GETTER --

  public Set<Inject> findByScenarioId(String scenarioId) {
    return injectRepository.findByScenarioId(scenarioId);
  }

  @Transactional(readOnly = true)
  public List<Inject> findChannelPublishBySimulationId(String simulationId) {
    return injectRepository.findAll(
        fromSimulation(simulationId).and(fromContract(CHANNEL_PUBLISH)));
  }

  @Transactional(readOnly = true)
  public List<Inject> findChannelPublishByScenarioId(String scenarioId) {
    return injectRepository.findAll(fromScenario(scenarioId).and(fromContract(CHANNEL_PUBLISH)));
  }

  /**
   * The executed injects of running simulations that still collect although nothing is left to
   * collect, as id and tenant only. Cross-tenant: its caller runs it under {@code
   * TxCtx.allTenants()}.
   */
  public List<InjectRepository.InjectTenantRef> findFinishedCollections() {
    return this.injectRepository.findTenantRefsOfFinishedCollections(
        List.of(EXECUTED, ERROR, MAYBE_PREVENTED, PARTIAL, MAYBE_PARTIAL_PREVENTED),
        COLLECTING,
        ExerciseStatus.RUNNING);
  }

  // -- ASSETS --
  public List<AssetToExecute> resolveAllAssetsToExecute(@NotNull final Inject inject) {
    return resolveAssetsToExecuteByClearance(inject).cleared();
  }

  /**
   * Resolves the targets once and splits them by {@link #resolveLaunchedByClearance}'s
   * <b>current</b> result for this inject - partial/scoped execution. A null/zero clearance means
   * every marked target is dropped, nothing throws, nothing runs. The dropped targets are returned
   * too, so the dispatch can trace them as not targeted without resolving the targets again.
   */
  public ResolvedAssetsToExecute resolveAssetsToExecuteByClearance(@NotNull final Inject inject) {
    java.util.function.Predicate<Asset> launchable = launchableUnderClearance(inject);
    Map<Boolean, List<AssetToExecute>> byClearance =
        resolveAllTargetedAssets(inject).stream()
            .collect(Collectors.partitioningBy(target -> launchable.test(target.asset())));
    return new ResolvedAssetsToExecute(
        byClearance.get(true),
        byClearance.get(false).stream().map(AssetToExecute::asset).collect(Collectors.toSet()));
  }

  private List<AssetToExecute> resolveAllTargetedAssets(Inject inject) {
    return resolveAllTargetedAssets(inject, this.assetGroupService::assetsFromAssetGroup);
  }

  private List<AssetToExecute> resolveAllTargetedAssets(
      Inject inject, Function<String, List<Asset>> assetsOfGroup) {
    List<AssetToExecute> assetToExecutes = new ArrayList<>();

    inject.getAssets().forEach(asset -> assetToExecutes.add(new AssetToExecute(asset)));

    inject
        .getAssetGroups()
        .forEach(
            assetGroup -> {
              List<Asset> assetsFromGroup = assetsOfGroup.apply(assetGroup.getId());

              assetsFromGroup.forEach(
                  asset -> {
                    AssetToExecute existingAssetToExecute =
                        assetToExecutes.stream()
                            .filter(as -> as.asset().getId().equals(asset.getId()))
                            .findFirst()
                            .orElse(null);

                    if (existingAssetToExecute != null) {
                      existingAssetToExecute.assetGroups().add(assetGroup);
                    } else {
                      AssetToExecute newAssetToExecute =
                          new AssetToExecute(asset, false, new ArrayList<>());
                      newAssetToExecute.assetGroups().add(assetGroup);
                      assetToExecutes.add(newAssetToExecute);
                    }
                  });
            });

    // AI targets are referenced from the inject content ("ai_target" key), not as an asset relation
    // on the inject (see AiTargetSearchAdaptor). Resolve that reference here so the agentless
    // asset-level DETECTION / PREVENTION expectations get created at execution, exactly like any
    // other directly-targeted asset - otherwise an AI Red Team atomic testing / simulation produces
    // zero expectation rows ("No expectation for ...") and the collector has nothing to match. AI
    // targets reached through an asset group are already resolved by the group loop above.
    resolveContentAiTarget(inject)
        .ifPresent(
            aiTarget -> {
              boolean alreadyResolved =
                  assetToExecutes.stream()
                      .anyMatch(as -> as.asset().getId().equals(aiTarget.getId()));
              if (!alreadyResolved) {
                assetToExecutes.add(new AssetToExecute(aiTarget));
              }
            });

    return assetToExecutes;
  }

  /** Resolve feature flag MARKING */
  private java.util.function.Predicate<Asset> launchableUnderClearance(Inject inject) {
    if (!previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING)) {
      return asset -> true;
    }
    MarkingCtx clearance = resolveLaunchedByClearance(inject);
    return asset -> isVisibleUnderClearance(asset, clearance);
  }

  /**
   * Resolves the live, current marking clearance of the actor whose launch/relaunch gates this
   * inject's dispatch - the parent Exercise's {@code launchedBy} for a scenario-linked inject, or
   * the inject's own {@code launchedBy} for a root/atomic-testing inject. Never cached on the
   * entity: a group-membership change between launch and dispatch is picked up automatically. A
   * null actor (deleted user, or an old row created before this field existed) resolves to zero
   * clearance.
   *
   * <p>Shared by every independent asset-resolution point that must honor partial/scoped execution
   * (expectation computation, agent-routing dispatch, external-push dispatch) so the rule is
   * implemented once, not reinvented per call site.
   */
  private MarkingCtx resolveLaunchedByClearance(Inject inject) {
    // The dispatch may hold an inject loaded in another session, always load user by its id, do
    // not rely on User associated to Inject by lazy loading association.
    Optional<User> launchedBy =
        launcherIdOf(inject)
            .flatMap(launcherId -> userService.find(List.of(launcherId)).stream().findFirst());
    if (launchedBy.isEmpty()) {
      return MarkingCtx.none();
    }
    return markingClearanceCacheManager.findClearance(
        launchedBy.get().getId(), inject.getTenant().getId());
  }

  /**
   * The id of the launcher of the inject: read from the database, and from the inject itself only
   * when the database does not know it.
   *
   * <p>A chained step creates its inject in the transaction of the run, then records its attack
   * path from an isolated one ({@code REQUIRES_NEW}) that resolves the targets again. The row of
   * the inject is not committed yet, so that transaction does not see it, finds no launcher, and
   * resolves a zero clearance: every marked asset reads as a target the launcher is not cleared
   * for, and no attack-path row is written for it (an empty Attack Path tab, whoever reads it).
   */
  private Optional<String> launcherIdOf(Inject inject) {
    Optional<String> persisted = injectRepository.findLauncherId(inject.getId());
    return persisted.isPresent() ? persisted : launcherIdOfLoadedInject(inject);
  }

  private static Optional<String> launcherIdOfLoadedInject(Inject inject) {
    try {
      Exercise simulation = inject.getExercise();
      User launcher = simulation != null ? simulation.getLaunchedBy() : inject.getLaunchedBy();
      return Optional.ofNullable(launcher).map(User::getId);
    } catch (LazyInitializationException e) {
      // Loaded by a session that is closed: nothing more can be read from it.
      return Optional.empty();
    }
  }

  /**
   * An asset with no marking is visible to everyone (Task 3). A marked asset is visible only when
   * the clearance covers <b>every</b> marking it carries (STIX AND-of-markings reading, not OR).
   */
  private boolean isVisibleUnderClearance(Asset asset, MarkingCtx clearance) {
    return clearance.allows(markingIds(asset));
  }

  /**
   * Assets of the inject's tenant with one of these hostnames that both the caller and the inject's
   * launcher may see: the read runs in the caller's request scope (the statement inspector applies
   * the caller's clearance on {@code assets}), then {@link #launchableUnderClearance} applies the
   * launcher's.
   *
   * <p>The launcher's clearance applies only with the MARKING preview feature on; with it off,
   * {@code launchableUnderClearance} keeps every asset, so the answer is the caller's view, as the
   * asset search answered before.
   */
  public List<Asset> matchHostnamesForLauncher(
      @NotNull final Inject inject, @NotNull final Collection<String> hostnames) {
    Set<String> keys =
        hostnames.stream()
            .filter(Objects::nonNull)
            .map(hostname -> hostname.trim().toLowerCase(Locale.ROOT))
            .filter(hostname -> !hostname.isEmpty())
            .collect(Collectors.toSet());
    if (keys.isEmpty()) {
      return List.of();
    }
    return assetService.findAllByTenantIdAndHostnameIn(inject.getTenant().getId(), keys).stream()
        .filter(asset -> !AssetType.Values.SECURITY_PLATFORM_TYPE.equals(asset.getType()))
        .filter(launchableUnderClearance(inject))
        .toList();
  }

  /**
   * Resolve the AI target ({@link Asset} with {@code category = AI_TARGET}) referenced from the
   * inject content, if any. The key parsing is shared with {@code AiTargetSearchAdaptor} (via
   * {@link InjectContentUtils}) so display and execution agree on which AI target the inject
   * targets.
   */
  private Optional<Asset> resolveContentAiTarget(Inject inject) {
    return InjectContentUtils.contentAiTargetId(inject.getContent())
        .flatMap(aiTargetRepository::findAiTargetById);
  }

  public void cleanInjectsDocExercise(String exerciseId, String documentId) {
    // Delete document from all exercise injects
    List<Inject> exerciseInjects =
        injectRepository.findAllForExerciseAndDoc(exerciseId, documentId);
    List<InjectDocument> updatedInjects =
        exerciseInjects.stream()
            .flatMap(
                inject -> {
                  @SuppressWarnings("UnnecessaryLocalVariable")
                  Stream<InjectDocument> filterDocuments =
                      inject.getDocuments().stream()
                          .filter(document -> document.getDocument().getId().equals(documentId));
                  return filterDocuments;
                })
            .toList();
    injectDocumentRepository.deleteAll(updatedInjects);
  }

  public <T> T convertInjectContent(@NotNull final Inject inject, @NotNull final Class<T> converter)
      throws Exception {
    ObjectNode content = inject.getContent();
    return this.mapper.treeToValue(content, converter);
  }

  public void cleanInjectsDocScenario(String scenarioId, String documentId) {
    // Delete document from all scenario injects
    List<Inject> scenarioInjects =
        injectRepository.findAllForScenarioAndDoc(scenarioId, documentId);
    List<InjectDocument> updatedInjects =
        scenarioInjects.stream()
            .flatMap(
                inject -> {
                  @SuppressWarnings("UnnecessaryLocalVariable")
                  Stream<InjectDocument> filterDocuments =
                      inject.getDocuments().stream()
                          .filter(document -> document.getDocument().getId().equals(documentId));
                  return filterDocuments;
                })
            .toList();
    injectDocumentRepository.deleteAll(updatedInjects);
  }

  @Transactional
  public InjectResultOverviewOutput duplicate(String id) {
    Inject duplicatedInject = findAndDuplicateInject(id);
    duplicatedInject.setTitle(duplicateString(duplicatedInject.getTitle()));
    Inject savedInject = injectRepository.save(duplicatedInject);
    credentialMetricCollector.addNewlyAttachedCredentialsToInjectMetric(duplicatedInject, Set.of());
    return injectMapper.toInjectResultOverviewOutput(savedInject);
  }

  public void throwIfInjectNotLaunchable(Inject inject) {
    if (enterpriseEditionService.isLicenseActive(licenseCacheManager.getEnterpriseEditionInfo())) {
      return;
    }
    List<Agent> agents = injectAgentResolverService.getAgentsByInject(inject);
    List<String> eeExecutors = enterpriseEditionService.detectEEExecutors(agents);

    if (!eeExecutors.isEmpty()) {
      throw new LicenseRestrictionException(
          "Some asset will be executed through " + String.join(" and ", eeExecutors));
    }
  }

  /**
   * Payload approval, like a revocation: a launch is not blocked, but injects whose action version
   * is not approved fail when they run. A disabled inject never runs, so only enabled ones count.
   */
  public List<HealthCheck> runApprovalChecks(Collection<Inject> injects) {
    List<Inject> enabled = injects.stream().filter(Inject::isEnabled).toList();
    return payloadApprovalGate.blockedPayloads(enabled).isEmpty()
        ? List.of()
        : List.of(notApprovedHealthCheck());
  }

  private static HealthCheck notApprovedHealthCheck() {
    return new HealthCheck(
        HealthCheck.Type.PAYLOAD_APPROVAL,
        HealthCheck.Detail.NOT_APPROVED,
        HealthCheck.Status.ERROR,
        now());
  }

  /**
   * Like a revoked payload: an inject run on its own (atomic testing) whose action version is not
   * approved is refused, whatever the license. In a scenario or a simulation, it fails at run time.
   */
  public void throwIfPayloadNotApproved(Inject inject) {
    payloadApprovalGate.requireApproved(
        "Launching \"" + inject.getTitle() + "\"",
        inject.getInjectorContract().map(InjectorContract::getPayload).orElse(null),
        ResourceType.INJECT,
        inject.getId());
  }

  @Transactional
  public InjectResultOverviewOutput launch(String id) {
    Inject inject = injectRepository.findById(id).orElseThrow(ElementNotFoundException::new);
    this.throwIfPayloadNotApproved(inject);
    this.throwIfInjectNotLaunchable(inject);
    findingOccurrenceService.detachFromInject(id);
    inject.clean();
    inject.setUpdatedAt(Instant.now());
    inject.setLaunchedBy(userService.currentUser());
    Inject savedInject = saveInjectAndStatusAsQueuing(inject);
    return injectMapper.toInjectResultOverviewOutput(savedInject);
  }

  @Transactional
  public InjectResultOverviewOutput relaunch(String id) {
    return doRelaunch(id, true);
  }

  /**
   * Relaunch an inject (duplicate + queue new + delete old). Scheduled relaunches pass {@code
   * checkLaunchable = false} to skip the Enterprise executor gate, matching scenario scheduled
   * execution which never re-gates at run time.
   */
  @Transactional
  public InjectResultOverviewOutput relaunch(String id, boolean checkLaunchable) {
    return doRelaunch(id, checkLaunchable);
  }

  // Non-transactional body shared by both @Transactional entry points: an intra-class call to a
  // @Transactional method bypasses the Spring proxy (self-invocation), so the overloads never call
  // each other directly.
  private InjectResultOverviewOutput doRelaunch(String id, boolean checkLaunchable) {
    Inject duplicatedInject = findAndDuplicateInject(id);
    this.throwIfPayloadNotApproved(duplicatedInject);
    if (checkLaunchable) {
      this.throwIfInjectNotLaunchable(duplicatedInject);
    }
    Inject savedInject =
        relaunchCopy(
            id,
            duplicatedInject,
            checkLaunchable ? userService.currentUser() : duplicatedInject.getScheduledBy());
    return injectMapper.toInjectResultOverviewOutput(savedInject);
  }

  /**
   * Relaunches an inject for the current user, whose launch was already checked ({@link
   * #throwIfInjectNotLaunchable}) on what they can see: run in a faithful copy, the duplicate also
   * carries the targets they are not cleared for, which the dispatch will not execute.
   *
   * @return the id of the relaunched inject
   */
  @Transactional
  public String relaunchAsCurrentUser(String id) {
    return relaunchCopy(id, findAndDuplicateInject(id), userService.currentUser()).getId();
  }

  private Inject relaunchCopy(String originId, Inject duplicatedInject, User launchedBy) {
    duplicatedInject.setLaunchedBy(launchedBy);
    Inject savedInject = saveInjectAndStatusAsQueuing(duplicatedInject);
    deleteForRelaunch(originId, savedInject.getId());
    return savedInject;
  }

  /**
   * Deletes an inject. The expectations the delete cascades to have no tenant column: their events
   * take the tenant of the inject, under a scope of several tenants too.
   *
   * @param id the inject to delete
   */
  @Transactional
  public void delete(String id) {
    injectRepository
        .findById(id)
        .ifPresent(
            inject -> {
              BaseEvent.attributeRequestEventsTo(inject.getTenant().getId(), Base.class);
              injectRepository.delete(inject);
            });
  }

  // Only ever runs inside the relaunch transaction: private and non-transactional by design (a
  // public @Transactional variant would only be reachable through self-invocation).
  private void deleteForRelaunch(String oldId, String newId) {
    injectDocumentRepository.updateInjectId(newId, oldId);
    // The grants of an atomic testing move to the relaunched copy BEFORE the old inject is deleted:
    // deleting an inject deletes the grants that name it (trigger trg_delete_inject_grants), so
    // moving them afterwards would find nothing left to move. An inject of a scenario or a
    // simulation holds no ATOMIC_TESTING grant, so this is a no-op for it.
    grantRepository.updateGrantResourceIdAndType(
        oldId, newId, Grant.GRANT_RESOURCE_TYPE.ATOMIC_TESTING);
    injectRepository.deleteByIdNative(oldId);
    // Native delete: notify the search engine so the old inject and its expectation/finding docs
    // don't survive the relaunch (they would double-count against the duplicated inject).
    eventPublisher.publishEvent(new IndexEvent(ModelBaseListener.DATA_DELETE, oldId));
  }

  /**
   * Update an inject with default asset groups
   *
   * @param injectId
   * @param defaultAssetGroupsToAdd
   * @return
   */
  @Transactional
  public Inject applyDefaultAssetGroupsToInject(
      final String injectId, final List<AssetGroup> defaultAssetGroupsToAdd) {

    // fetch the inject
    Inject inject =
        this.injectRepository.findById(injectId).orElseThrow(ElementNotFoundException::new);

    // remove/add default asset groups and remove duplicates
    List<AssetGroup> currentAssetGroups = inject.getAssetGroups();

    Set<String> uniqueAssetGroupIds = new HashSet<>();
    List<AssetGroup> newListOfAssetGroups =
        Stream.concat(currentAssetGroups.stream(), defaultAssetGroupsToAdd.stream())
            .filter(assetGroup -> uniqueAssetGroupIds.add(assetGroup.getId()))
            .collect(Collectors.toList());

    if (new HashSet<>(currentAssetGroups).equals(new HashSet<>(newListOfAssetGroups))) {
      return inject;
    } else {
      inject.setAssetGroups(newListOfAssetGroups);
      return this.injectRepository.save(inject);
    }
  }

  public boolean canApplyTargetType(final Inject inject, TargetType targetType) {
    Optional<InjectorContract> ic = inject.getInjectorContract();
    if (ic.isEmpty()) {
      return false;
    }
    return injectorContractService.checkTargetSupport(ic.get(), targetType);
  }

  public void assignAssetGroup(final Inject inject, List<AssetGroup> assetGroups) {
    if (this.canApplyTargetType(inject, TargetType.ASSETS_GROUPS)) {
      inject.setAssetGroups(assetGroups);
    } else if (this.canApplyTargetType(inject, TargetType.ASSETS)) {
      inject.setAssets(
          assetGroupService.assetsFromAssetGroupMap(assetGroups).values().stream()
              .flatMap(endpoints -> endpoints.stream().map(e -> (Asset) e))
              .collect(Collectors.toSet())
              .stream()
              .toList());
    } else {
      log.warn("Injector contract does not support either Asset Groups or Assets.");
    }
  }

  /**
   * Queues a copy of an inject: same contract, content and targets, the original kept. Used by the
   * finding re-test, which runs again what produced a finding without replacing its history.
   *
   * @return the queued copy
   */
  public Inject duplicateAndQueue(@NotNull final String injectId) {
    return saveInjectAndStatusAsQueuing(findAndDuplicateInject(injectId));
  }

  private Inject findAndDuplicateInject(String id) {
    Inject injectOrigin = injectRepository.findById(id).orElseThrow(ElementNotFoundException::new);
    return InjectUtils.duplicateInject(injectOrigin);
  }

  private Inject saveInjectAndStatusAsQueuing(Inject inject) {
    InjectStatus injectStatus = injectStatusService.createInjectStatusAsQueuing(inject);
    inject.setStatus(injectStatus);
    return injectRepository.save(inject);
  }

  /**
   * Get the inject specification for the search pagination input related where the user has grants
   * (through scenarios or simulations)
   *
   * @param input the search input
   * @param requestedGrantLevel the requested grant level to filter the injects
   * @return the inject specification to search in DB
   * @throws BadRequestException if neither of the searchPaginationInput or injectIDsToSearch is
   *     provided
   */
  public Specification<Inject> getInjectSpecification(
      final TxCtx ctx,
      final InjectBulkProcessingInput input,
      Grant.GRANT_TYPE requestedGrantLevel) {
    if ((CollectionUtils.isEmpty(input.getInjectIDsToProcess())
            && (input.getSearchPaginationInput() == null))
        || (!CollectionUtils.isEmpty(input.getInjectIDsToProcess())
            && (input.getSearchPaginationInput() != null))) {
      throw new BadRequestException(
          "Either inject_ids_to_process or search_pagination_input must be provided, and not both at the same time");
    }
    Specification<Inject> filterSpecifications =
        InjectSpecification.fromScenarioOrSimulation(input.getSimulationOrScenarioId());
    if (input.getSearchPaginationInput() == null) {
      filterSpecifications =
          filterSpecifications.and(
              JpaUtils.computeIn(Inject.ID_FIELD_NAME, input.getInjectIDsToProcess()));
    } else {
      filterSpecifications =
          filterSpecifications.and(
              computeFilterGroupJpa(input.getSearchPaginationInput().getFilterGroup()));
      filterSpecifications =
          filterSpecifications.and(
              computeSearchJpa(input.getSearchPaginationInput().getTextSearch()));
    }
    if (!CollectionUtils.isEmpty(input.getInjectIDsToIgnore())) {
      filterSpecifications =
          filterSpecifications.and(
              JpaUtils.computeNotIn(Inject.ID_FIELD_NAME, input.getInjectIDsToIgnore()));
    }
    // Filter out any injects not related to resources where the user is granted with the
    // appropriate level
    filterSpecifications =
        filterSpecifications.and(hasGrantAccessForInject(ctx, requestedGrantLevel));
    return filterSpecifications;
  }

  /**
   * Update injects in bulk corresponding to the given criteria with a list of operations
   *
   * @param injectsToUpdate list of injects to update
   * @param operations the operations to perform with fields and values to add, remove or replace
   * @return the list of updated injects
   */
  @Transactional(rollbackFor = Exception.class)
  public List<Inject> bulkUpdateInject(
      final TxCtx ctx,
      final List<Inject> injectsToUpdate,
      final List<InjectBulkUpdateOperation> operations) {
    // We aggregate the different field values in distinct sets in order to avoid retrieving the
    // same data multiple times
    Set<String> teamsIDs = new HashSet<>();
    Set<String> assetsIDs = new HashSet<>();
    Set<String> assetGroupsIDs = new HashSet<>();
    for (var operation : operations) {
      if (CollectionUtils.isEmpty(operation.getValues())) {
        continue;
      }

      switch (operation.getField()) {
        case TEAMS -> teamsIDs.addAll(operation.getValues());
        case ASSETS -> assetsIDs.addAll(operation.getValues());
        case ASSET_GROUPS -> assetGroupsIDs.addAll(operation.getValues());
        default ->
            throw new BadRequestException("Invalid field to update: " + operation.getOperation());
      }
    }

    // The team, asset and asset group ids named in the request body resolve in the tenant of each
    // inject being updated: an id of another tenant is treated like an unknown id, so the injects
    // are grouped by tenant first.
    Map<String, List<Inject>> injectsByTenant =
        injectsToUpdate.stream()
            .collect(Collectors.groupingBy(inject -> inject.getTenant().getId()));
    injectsByTenant.forEach(
        (tenantId, tenantInjects) -> {
          Map<String, Team> teamsFromDB =
              this.teamRepository.findAllByIdInTenant(teamsIDs, tenantId).stream()
                  .collect(Collectors.toMap(Team::getId, team -> team));
          Map<String, Asset> assetsFromDB =
              this.assetService.assets(assetsIDs.stream().toList(), tenantId).stream()
                  .collect(Collectors.toMap(Asset::getId, asset -> asset));
          Map<String, AssetGroup> assetGroupsFromDB =
              this.assetGroupService
                  .assetGroups(assetGroupsIDs.stream().toList(), tenantId)
                  .stream()
                  .collect(Collectors.toMap(AssetGroup::getId, assetGroup -> assetGroup));
          tenantInjects.forEach(
              inject -> {
                applyUpdateOperation(
                    inject, operations, teamsFromDB, assetsFromDB, assetGroupsFromDB);
                inject.setUpdatedAt(now());
              });
        });

    // Save updated injects and return them
    List<Inject> updated = this.injectRepository.saveAll(injectsToUpdate);
    KillChainPhaseInitializer.initializeFromInjects(updated);
    return updated;
  }

  /**
   * Get the injects to update/delete and check if the user is allowed to update/delete them
   *
   * @param input the injects search input.
   * @return the injects to update/delete
   * @throws AccessDeniedException if the user is not allowed to update/delete the injects
   */
  @Transactional(readOnly = true)
  public List<Inject> getInjectsAndCheckPermission(
      TxCtx ctx, InjectBulkProcessingInput input, Grant.GRANT_TYPE requested_grant_level) {
    return findInjectsAndCheckPermission(ctx, input, requested_grant_level);
  }

  private List<Inject> findInjectsAndCheckPermission(
      TxCtx ctx, InjectBulkProcessingInput input, Grant.GRANT_TYPE requested_grant_level) {
    // Control and format inputs
    // Specification building
    Specification<Inject> filterSpecifications =
        getInjectSpecification(ctx, input, requested_grant_level);

    // Services calls
    // Bulk select, only on injects granted through scenario or simulation (or without grant for
    // atomic tests)
    return this.injectRepository.findAll(filterSpecifications);
  }

  /**
   * Resolves the injects of a bulk delete like {@link #getInjectsAndCheckPermission} and loads
   * their tags and secret references in the same scoped transaction. The native delete that follows
   * removes the {@code injects_tags} rows, and the response serializes after the commit with no
   * tenant scope, so both reads happen here.
   */
  @Transactional(readOnly = true)
  public List<Inject> getInjectsToDeleteWithLinks(TxCtx ctx, InjectBulkProcessingInput input) {
    List<Inject> injects = findInjectsAndCheckPermission(ctx, input, Grant.GRANT_TYPE.PLANNER);
    InjectLinksInitializer.initialize(injects);
    return injects;
  }

  /**
   * Check if the user is allowed to operate on the injects based on security challenge
   *
   * @param injects the injects to check
   * @param authoriseFunction the function to check if the user has the relevant privilege on
   *     injects
   * @return List of all authorised Injects
   */
  public InjectAuthorisationResult authorise(
      List<Inject> injects, BiFunction<SecurityExpression, String, Boolean> authoriseFunction) {
    InjectAuthorisationResult result = new InjectAuthorisationResult();
    for (Inject inject : injects) {
      if (authoriseFunction.apply(getAmbientSecurityExpression(), inject.getId())) {
        result.addAuthorised(inject);
      } else {
        result.addUnauthorised(inject);
      }
    }
    return result;
  }

  public Inject updateInject(
      @NotBlank final String injectId, @jakarta.validation.constraints.NotNull InjectInput input) {
    Inject inject =
        this.injectRepository.findById(injectId).orElseThrow(ElementNotFoundException::new);
    // Managing case where input.dependsDuration is null, as the field is marked as NotNull
    if (input.getDependsDuration() == null) {
      input.setDependsDuration(inject.getDependsDuration());
    }
    inject.setUpdateAttributes(input);
    injectorContractContentUtils.unwrapSingleChoiceValues(
        inject.getInjectorContract().orElse(null), inject.getContent());
    checkAssetGroupReferences(
        inject.getInjectorContract().orElse(null), inject.getContent(), inject.getTenant().getId());

    // Resolve injector explicitly (BeanUtils cannot copy String → Injector)
    if (StringUtils.isNotBlank(input.getInjectorId())) {
      inject.setInjector(
          injectUtils.resolveInjectorInTenant(input.getInjectorId(), inject.getTenant().getId()));
    }

    // Set dependencies
    if (input.getDependsOn() != null) {
      input
          .getDependsOn()
          .forEach(
              entry -> {
                Optional<InjectDependency> existingDependency =
                    inject.getDependsOn().stream()
                        .filter(
                            injectDependency ->
                                injectDependency
                                    .getCompositeId()
                                    .getInjectParent()
                                    .getId()
                                    .equals(entry.getRelationship().getInjectParentId()))
                        .findFirst();
                if (existingDependency.isPresent()) {
                  existingDependency
                      .get()
                      .getInjectDependencyCondition()
                      .setConditions(entry.getConditions().getConditions());
                  existingDependency
                      .get()
                      .getInjectDependencyCondition()
                      .setMode(entry.getConditions().getMode());
                } else {
                  InjectDependency injectDependency = new InjectDependency();
                  injectDependency.getCompositeId().setInjectChildren(inject);
                  injectDependency
                      .getCompositeId()
                      .setInjectParent(
                          parentInTenantOf(inject, entry.getRelationship().getInjectParentId()));
                  injectDependency.setInjectDependencyCondition(
                      new InjectDependencyConditions.InjectDependencyCondition());
                  injectDependency
                      .getInjectDependencyCondition()
                      .setConditions(entry.getConditions().getConditions());
                  injectDependency
                      .getInjectDependencyCondition()
                      .setMode(entry.getConditions().getMode());
                  inject.getDependsOn().add(injectDependency);
                }
              });
    }

    List<InjectDependency> injectDepencyToRemove = new ArrayList<>();
    if (inject.getDependsOn() != null && !inject.getDependsOn().isEmpty()) {
      if (input.getDependsOn() != null && !input.getDependsOn().isEmpty()) {
        inject
            .getDependsOn()
            .forEach(
                injectDependency -> {
                  if (!input.getDependsOn().stream()
                      .map(
                          (injectDependencyInput ->
                              injectDependencyInput.getRelationship().getInjectParentId()))
                      .toList()
                      .contains(injectDependency.getCompositeId().getInjectParent().getId())) {
                    injectDepencyToRemove.add(injectDependency);
                  }
                });
      } else {
        injectDepencyToRemove.addAll(inject.getDependsOn());
      }
      inject.getDependsOn().removeAll(injectDepencyToRemove);
    }

    inject.setTeams(
        fromIterable(
            this.teamRepository.findAllByIdInTenant(input.getTeams(), inject.getTenant().getId())));
    // Only replace the assets when they change: replacing the collection makes Hibernate delete and
    // re-insert every injects_assets row, and a trigger then updates each of these assets. Injects
    // targeting the same assets would otherwise contend on those rows (concurrent updates of
    // chained injects could deadlock).
    Set<String> currentAssetIds =
        inject.getAssets().stream().map(Asset::getId).collect(Collectors.toSet());
    if (input.getAssets() == null || !currentAssetIds.equals(new HashSet<>(input.getAssets()))) {
      inject.setAssets(
          fromIterable(this.assetService.assets(input.getAssets(), inject.getTenant().getId())));
    }
    inject.setAssetGroups(
        fromIterable(
            this.assetGroupService.assetGroups(
                input.getAssetGroups(), inject.getTenant().getId())));
    Set<String> previousSecretReferenceIds =
        inject.getSecretReferences().stream()
            .map(SecretReference::getId)
            .collect(Collectors.toSet());
    inject.setSecretReferences(
        secretReferenceService.secretReferences(
            input.getSecretReferences(), inject.getTenant().getId()));
    credentialMetricCollector.addNewlyAttachedCredentialsToInjectMetric(
        inject, previousSecretReferenceIds);
    inject.setTags(
        iterableToSet(
            this.tagRepository.findAllByIdInTenant(input.getTagIds(), inject.getTenant().getId())));

    // Set documents
    List<InjectDocumentInput> inputDocuments = input.getDocuments();
    List<InjectDocument> injectDocuments = inject.getDocuments();

    List<String> askedDocumentIds =
        inputDocuments.stream().map(InjectDocumentInput::getDocumentId).toList();
    List<String> currentDocumentIds =
        inject.getDocuments().stream().map(document -> document.getDocument().getId()).toList();
    // To delete
    List<InjectDocument> toRemoveDocuments =
        injectDocuments.stream()
            .filter(injectDoc -> !askedDocumentIds.contains(injectDoc.getDocument().getId()))
            .toList();
    injectDocuments.removeAll(toRemoveDocuments);
    // To add
    inputDocuments.stream()
        .filter(doc -> !currentDocumentIds.contains(doc.getDocumentId()))
        .forEach(
            in -> {
              Document document =
                  documentService.documentInTenant(in.getDocumentId(), inject.getTenant().getId());
              InjectDocument injectDocument = new InjectDocument();
              injectDocument.setInject(inject);
              injectDocument.setDocument(document);
              injectDocument.setAttached(in.isAttached());
              InjectDocument savedInjectDoc = this.injectDocumentRepository.save(injectDocument);
              injectDocuments.add(savedInjectDoc);
            });
    // Remap the attached boolean
    injectDocuments.forEach(
        injectDoc -> {
          Optional<InjectDocumentInput> inputInjectDoc =
              input.getDocuments().stream()
                  .filter(id -> id.getDocumentId().equals(injectDoc.getDocument().getId()))
                  .findFirst();
          Boolean attached = inputInjectDoc.map(InjectDocumentInput::isAttached).orElse(false);
          injectDoc.setAttached(attached);
        });
    inject.setDocuments(injectDocuments);

    return inject;
  }

  /**
   * Resolves a dependency parent named in a request body in the tenant of the inject written. A
   * parent of another tenant is answered like an unknown id.
   *
   * @throws ElementNotFoundException when no inject of that tenant carries the id
   */
  private Inject parentInTenantOf(final Inject inject, final String parentInjectId) {
    return this.injectRepository
        .findByIdAndTenantId(parentInjectId, inject.getTenant().getId())
        .orElseThrow(
            () -> new ElementNotFoundException("Inject not found with id: " + parentInjectId));
  }

  public Inject updateInjectActivation(
      @NotBlank final String injectId,
      @jakarta.validation.constraints.NotNull final InjectUpdateActivationInput input) {
    Inject inject =
        this.injectRepository.findById(injectId).orElseThrow(ElementNotFoundException::new);
    inject.setEnabled(input.isEnabled());
    inject.setUpdatedAt(now());
    return injectRepository.save(inject);
  }

  /**
   * Update the inject with the given input
   *
   * @param injectToUpdate the inject to update
   * @param operations the operation to perform, with the values to add, remove or replace
   * @param teamsFromDB the teams from the DB, coming from the input values
   * @param assetsFromDB the assets from the DB, coming from the input values
   * @param assetGroupsFromDB the asset groups from the DB, coming from the input values
   */
  private void applyUpdateOperation(
      Inject injectToUpdate,
      List<InjectBulkUpdateOperation> operations,
      Map<String, Team> teamsFromDB,
      Map<String, Asset> assetsFromDB,
      Map<String, AssetGroup> assetGroupsFromDB) {
    if (CollectionUtils.isEmpty(operations)) {
      return;
    }

    // Assets and asset groups are only relevant for injects whose contract declares the matching
    // targeting field in its content: skip these operations for other injects (e.g. email, SMS,
    // manual) so that irrelevant data is never persisted (#2165). The contract content is the
    // discriminator - not needs_executor - because agentless technical contracts (Nmap, Nuclei,
    // HTTP query...) do not need an executor agent yet legitimately target assets. Teams stay
    // unrestricted as human response expectations can be added to technical injects.
    InjectorContract contract = injectToUpdate.getInjectorContract().orElse(null);
    boolean supportsAssets =
        injectorContractContentUtils.hasField(contract, CONTRACT_ELEMENT_CONTENT_KEY_ASSETS);
    boolean supportsAssetGroups =
        injectorContractContentUtils.hasField(contract, CONTRACT_ELEMENT_CONTENT_KEY_ASSET_GROUPS);

    for (var operation : operations) {
      switch (operation.getField()) {
        case TEAMS ->
            updateInjectEntities(
                injectToUpdate.getTeams(),
                operation.getValues(),
                teamsFromDB,
                operation.getOperation());
        case ASSETS -> {
          if (supportsAssets) {
            updateInjectEntities(
                injectToUpdate.getAssets(),
                operation.getValues(),
                assetsFromDB,
                operation.getOperation());
          } else {
            log.debug(
                "Skipping ASSETS bulk update operation for inject {}: {}",
                injectToUpdate.getId(),
                contract == null
                    ? "it has no injector contract"
                    : "its contract has no assets field");
          }
        }
        case ASSET_GROUPS -> {
          if (supportsAssetGroups) {
            updateInjectEntities(
                injectToUpdate.getAssetGroups(),
                operation.getValues(),
                assetGroupsFromDB,
                operation.getOperation());
          } else {
            log.debug(
                "Skipping ASSET_GROUPS bulk update operation for inject {}: {}",
                injectToUpdate.getId(),
                contract == null
                    ? "it has no injector contract"
                    : "its contract has no asset_groups field");
          }
        }
        default ->
            throw new BadRequestException("Invalid field to update: " + operation.getField());
      }
    }
  }

  public void resetInjectByExercise(String simulationId) {
    List<Inject> injects = injectRepository.findAllInjectBySimulationId(simulationId);
    if (injects.isEmpty()) return;
    findingOccurrenceService.detachFromSimulation(simulationId);
    injects.forEach(Inject::clean);
    injectRepository.saveAll(injects);
  }

  /**
   * Update the inject entities
   *
   * @param injectEntities the inject entities to update
   * @param newValuesIDs the IDs of the value to add, remove or replace
   * @param entitiesFromDB the entities from the DB
   * @param operation the operation to apply
   * @param <T> the type of the entities
   */
  private <T> void updateInjectEntities(
      List<T> injectEntities,
      List<String> newValuesIDs,
      Map<String, T> entitiesFromDB,
      InjectBulkUpdateSupportedOperations operation) {
    if (operation == InjectBulkUpdateSupportedOperations.REPLACE) {
      injectEntities.clear();
    }
    newValuesIDs.forEach(
        id -> {
          T entity = entitiesFromDB.get(id);
          if (entity == null) {
            log.warn("Inject update entity with ID {} not found in the DB", id);
            return;
          }

          switch (operation) {
            case REPLACE, ADD -> {
              if (!injectEntities.contains(entity)) {
                injectEntities.add(entity);
              }
            }
            case REMOVE -> injectEntities.remove(entity);
            default ->
                throw new BadRequestException(
                    "Invalid operation to update inject entities: " + operation);
          }
        });
  }

  /**
   * Builds the real agent/agentless-asset sets a launch acts on, from a fresh target resolution.
   * For callers that hold no {@link io.openaev.execution.ExecutableInject} (e.g. the attack path
   * ingestion); the dispatch reuses its cached resolution through {@link
   * #toAgentsAndAgentlessAssets}.
   */
  public AgentsAndAssetsAgentless getAgentsAndAgentlessAssetsByInject(Inject inject) {
    return toAgentsAndAgentlessAssets(resolveAssetsToExecuteByClearance(inject));
  }

  /**
   * Splits an already-resolved dispatch into the agent/agentless-asset sets a launch acts on - this
   * is what {@link io.openaev.execution.ExecutionExecutorService#launchExecutorContext} commands to
   * execute, so partial/scoped execution follows the same split as the rest of the dispatch,
   * without resolving the targets again. The returned sets are new and mutable.
   */
  public AgentsAndAssetsAgentless toAgentsAndAgentlessAssets(ResolvedAssetsToExecute resolved) {
    Set<Agent> agents = new HashSet<>();
    Set<Agent> agentsWithoutClearance = new HashSet<>();
    Set<Asset> assetsAgentless = new HashSet<>();
    Set<Asset> assetsWithoutClearance = new HashSet<>();

    resolved
        .cleared()
        .forEach(
            target -> extractAgentsAndAssetsAgentless(agents, assetsAgentless, target.asset()));
    resolved
        .withoutClearance()
        .forEach(
            asset -> {
              // A restricted target is traced as not targeted whatever its type: only endpoints
              // carry agents, any other asset is traced as an asset
              if (Hibernate.unproxy(asset) instanceof Endpoint) {
                extractAgentsAndAssetsAgentless(
                    agentsWithoutClearance, assetsWithoutClearance, asset);
              } else {
                assetsWithoutClearance.add(asset);
              }
            });

    return new AgentsAndAssetsAgentless(
        agents, assetsAgentless, agentsWithoutClearance, assetsWithoutClearance);
  }

  private void extractAgentsAndAssetsAgentless(
      Set<Agent> agents, Set<Asset> assetsAgentless, Asset asset) {
    // Only endpoints carry agents. A group may resolve non-endpoint assets (e.g. AI targets);
    // they are not agent-bearing endpoints and are irrelevant to agent extraction.
    if (!(Hibernate.unproxy(asset) instanceof Endpoint endpoint)) {
      return;
    }
    List<Agent> collectedAgents =
        Optional.ofNullable(endpoint.getAgents()).orElse(Collections.emptyList());
    if (collectedAgents.isEmpty()) {
      assetsAgentless.add(asset);
    } else {
      for (Agent agent : collectedAgents) {
        if (isPrimaryAgent(agent)) {
          agents.add(agent);
        }
      }
    }
  }

  public List<FilterUtilsJpa.Option> getOptionsByNameLinkedToFindings(
      String searchText, String sourceId, Pageable pageable) {
    String trimmedSearchText = StringUtils.trimToNull(searchText);
    String trimmedSimulationOrScenarioId = StringUtils.trimToNull(sourceId);

    List<Object[]> results;

    if (trimmedSimulationOrScenarioId == null) {
      results = injectRepository.findAllByTitleLinkedToFindings(trimmedSearchText, pageable);
    } else {
      results =
          injectRepository.findAllByTitleLinkedToFindingsWithContext(
              trimmedSimulationOrScenarioId, trimmedSearchText, pageable);
    }

    return results.stream()
        .map(i -> new FilterUtilsJpa.Option((String) i[0], (String) i[1]))
        .toList();
  }

  public List<ExecutionTraceOutput> getInjectTracesOutputFromInjectAndTarget(
      final String injectId, final String targetId, final TargetType targetType) {
    return toExecutionTracesOutput(
        getInjectTracesFromInjectAndTarget(injectId, targetId, targetType));
  }

  /**
   * Validates that an execution-trace target type is one this family resolves traces for. Called
   * ahead of the by-id scope guard, so an unsupported type answers 400 regardless of whether the
   * inject itself exists in the request's scope.
   */
  public void requireSupportedExecutionTraceTargetType(final TargetType targetType) {
    if (!targetType.hasExecutionTraces()) {
      throw new BadRequestException("Target type " + targetType + " is not supported");
    }
  }

  public List<ExecutionTrace> getInjectTracesFromInjectAndTarget(
      final String injectId, final String targetId, final TargetType targetType) {
    requireSupportedExecutionTraceTargetType(targetType);
    return switch (targetType) {
      case AGENT -> this.executionTraceRepository.findByInjectIdAndAgentId(injectId, targetId);
      // AI targets are plain assets (asset_category driven), so their traces are asset-scoped.
      case ASSETS, AI_TARGETS ->
          this.executionTraceRepository.findByInjectIdAndAssetId(injectId, targetId);
      case TEAMS -> this.executionTraceRepository.findByInjectIdAndTeamId(injectId, targetId);
      case PLAYERS -> this.executionTraceRepository.findByInjectIdAndPlayerId(injectId, targetId);
      // Network injectors report one inject-level trace for all their manual targets (raw IPs or
      // hostnames from the content), so no trace belongs to a single manual target.
      case MANUAL -> List.of();
      default ->
          throw new IllegalStateException(
              "No execution trace lookup for target type " + targetType);
    };
  }

  public InjectStatusOutput getInjectStatusWithGlobalExecutionTraces(String injectId) {
    return injectStatusMapper.toInjectStatusOutput(injectStatusRepository.findByInjectId(injectId));
  }

  public InjectStatusOutput getInjectStatusWithAllExecutionTraces(String injectId) {
    return injectStatusMapper.toInjectStatusOutputWithAllTraces(
        injectStatusRepository.findByInjectId(injectId));
  }

  /**
   * Function used to get the targeted property field of a targeted asset.
   *
   * @param injectorContractFields InjectorContract Fields from where to extract the targeted
   *     property
   * @param targetedAssetKey The key of the targeted Asset field
   * @return the object node of targetedProperty field
   */
  private ObjectNode getTargetedPropertyFieldOfTargetedAsset(
      List<ObjectNode> injectorContractFields, String targetedAssetKey) {
    return injectorContractFields.stream()
        .filter(
            f -> f.get("key").asText().startsWith(CONTRACT_ELEMENT_CONTENT_KEY_TARGETED_PROPERTY))
        .filter(
            f -> {
              JsonNode linkedFieldsNode = f.get("linkedFields");
              return linkedFieldsNode != null
                  && linkedFieldsNode.isArray()
                  && StreamSupport.stream(linkedFieldsNode.spliterator(), false)
                      .anyMatch(
                          linkedField -> targetedAssetKey.equals(linkedField.get("key").asText()));
            })
        .findFirst()
        .orElse(null);
  }

  /**
   * Get a map of value (e.g., hostname, seen_ip ) for targeted assets of inject
   *
   * @param inject inject to extract the targeted assets from
   * @return a map where the key is the value of the targeted asset (e.g., hostname, seen_ip) and
   *     the value is the Endpoint object representing the targeted asset
   */
  public Map<String, Endpoint> getValueTargetedAssetMap(Inject inject) {
    Map<String, Endpoint> valueTargetedAssetsMap = new HashMap<>();
    InjectorContract injectorContract = inject.getInjectorContract().orElseThrow();

    JsonNode injectorContractFieldsNode = injectorContract.getConvertedContent().get("fields");
    if (injectorContractFieldsNode == null || !injectorContractFieldsNode.isArray()) {
      return valueTargetedAssetsMap;
    }

    List<ObjectNode> injectorContractFields =
        StreamSupport.stream(injectorContractFieldsNode.spliterator(), false)
            .map(ObjectNode.class::cast)
            .toList();

    // Get all fields of type TargetedAsset
    List<ObjectNode> targetedAssetFields =
        injectorContractFields.stream()
            .filter(
                node ->
                    node.has("type")
                        && ContractFieldType.TargetedAsset.label.equals(node.get("type").asText()))
            .toList();

    targetedAssetFields.forEach(
        f -> {
          // For each targeted asset field, retrieve the values of the targeted assets based on the
          // targeted property
          String keyField = f.get("key").asText();
          Map<String, Endpoint> valuesAssetsMap =
              this.retrieveValuesOfTargetedAssetFromInject(
                  injectorContractFields, inject.getContent(), keyField);
          valueTargetedAssetsMap.putAll(valuesAssetsMap);
        });

    return valueTargetedAssetsMap;
  }

  /**
   * Function used to retrieve the targetedAsset value from an Inject.
   *
   * @param injectorContractContentFields InjectorContract Content fields from which to retrieve all
   *     the fields set on the inject
   * @param injectContent Inject content to obtain the value set on an inject
   * @param targetedAssetKey The targeted asset key for which we want to retrieve values (can have
   *     many assets set on one targeted asset key)
   * @return a map where the key is the value of the targeted asset (e.g., hostname, seen_ip) and
   *     the value is the Endpoint object representing the targeted asset
   */
  public Map<String, Endpoint> retrieveValuesOfTargetedAssetFromInject(
      List<ObjectNode> injectorContractContentFields,
      ObjectNode injectContent,
      String targetedAssetKey) {
    Map<String, Endpoint> valueTargetedAssetsMap = new HashMap<>();
    List<String> assetIds =
        mapper.convertValue(
            injectContent.get(targetedAssetKey), new TypeReference<List<String>>() {});
    List<Endpoint> endpointList = endpointService.endpoints(assetIds);

    ObjectNode targetedPropertiesField =
        getTargetedPropertyFieldOfTargetedAsset(injectorContractContentFields, targetedAssetKey);

    if (targetedPropertiesField == null) {
      throw new BadRequestException(
          "No targeted property field found for key: " + targetedAssetKey);
    }

    String targetedPropertyKey = targetedPropertiesField.get("key").asText();
    String targetedPropertyValue =
        injectContent.has(targetedPropertyKey)
            ? injectContent.get(targetedPropertyKey).asText()
            : targetedPropertiesField.get("defaultValue").get(0).asText();

    ContractTargetedProperty contractTargetedProperty =
        ContractTargetedProperty.valueOf(targetedPropertyValue);

    endpointList.forEach(
        endpoint -> {
          String endpointValue = contractTargetedProperty.toEndpointValue.apply(endpoint);
          valueTargetedAssetsMap.put(endpointValue, endpoint);
        });

    return valueTargetedAssetsMap;
  }

  /**
   * Function used to fetch the detection remediations in a inject based on payload definition.
   *
   * @param injectId
   * @return a list of detection remediations
   */
  public List<DetectionRemediation> fetchDetectionRemediationsByInjectId(String injectId) {
    return payloadRepository.fetchDetectionRemediationsByInjectId(injectId);
  }

  /**
   * Check if a user is granted on an inject. A user can be granteed on an inject if: - The inject
   * is linked to a scenario or simulation that the user has access to - The inject is an atomic
   * testing and the user has access to it. The access capability bypasses the grants in the tenants
   * where the user holds it.
   *
   * @param ctx the request scope
   * @param grantType the grant type to check
   * @return a Specification that checks if the user has access to the inject
   */
  public Specification<Inject> hasGrantAccessForInject(
      final TxCtx ctx, Grant.GRANT_TYPE grantType) {
    User currentUser = userService.currentUser();
    return permissionServiceProvider
        .getObject()
        .filterInEachTenant(
            ctx,
            currentUser,
            caller ->
                caller.isAdmin()
                    || caller.getCapabilities().contains(Capability.ACCESS_ASSESSMENT)
                    || caller.getCapabilities().contains(Capability.BYPASS),
            accessRight ->
                accessRight
                    ? (root, query, cb) -> cb.conjunction()
                    : grantedInjects(currentUser, grantType));
  }

  private static Specification<Inject> grantedInjects(
      User currentUser, Grant.GRANT_TYPE grantType) {
    return (root, query, cb) -> {

      // Ensure distinct results (joins/subqueries can otherwise produce duplicates).
      query.distinct(true);

      // Use the id expressions for parents (safer than testing the entity path itself)
      Expression<String> scenarioIdPath = root.get("scenario").get("id");
      Expression<String> exerciseIdPath = root.get("exercise").get("id");
      // Check if both are null -> atomic testing case
      Predicate bothParentsNull = cb.and(cb.isNull(scenarioIdPath), cb.isNull(exerciseIdPath));

      // Get allowed grant types
      List<Grant.GRANT_TYPE> allowedGrantTypes = grantType.andHigher();
      // A grant counts in the tenant of the group that holds it: the tenant of the inject.
      Expression<String> injectTenant = root.get("tenant").get("id");

      return cb.or(
          // Case 1: atomic test (no parents, direct grant required)
          cb.and(
              cb.isNull(root.get("scenario")),
              cb.isNull(root.get("exercise")),
              grantedOn(
                  query,
                  cb,
                  currentUser,
                  Grant.GRANT_RESOURCE_TYPE.ATOMIC_TESTING,
                  allowedGrantTypes,
                  root.get("id"),
                  injectTenant)),
          // Case 2: linked to a scenario, and user has access
          cb.and(
              cb.isNotNull(root.get("scenario")),
              grantedOn(
                  query,
                  cb,
                  currentUser,
                  Grant.GRANT_RESOURCE_TYPE.SCENARIO,
                  allowedGrantTypes,
                  scenarioIdPath,
                  injectTenant)),
          // Case 3: linked to a simulation, and user has access
          cb.and(
              cb.isNotNull(root.get("exercise")),
              grantedOn(
                  query,
                  cb,
                  currentUser,
                  Grant.GRANT_RESOURCE_TYPE.SIMULATION,
                  allowedGrantTypes,
                  exerciseIdPath,
                  injectTenant)));
    };
  }

  /**
   * Whether the user holds a grant on {@code resourceId}: through a platform group, which counts in
   * every tenant, or through a group of {@code resourceTenant}. Both sets of grants are read once
   * per statement, not once per row of the outer query.
   */
  private static Predicate grantedOn(
      CriteriaQuery<?> query,
      CriteriaBuilder cb,
      User currentUser,
      Grant.GRANT_RESOURCE_TYPE resourceType,
      List<Grant.GRANT_TYPE> allowedGrantTypes,
      Expression<String> resourceId,
      Expression<String> resourceTenant) {
    Subquery<String> platformGrants =
        SpecificationUtils.accessibleResourcesSubquery(
            query,
            cb,
            currentUser.getId(),
            SpecificationUtils.GrantGroups.PLATFORM,
            resourceType,
            allowedGrantTypes);
    Subquery<String> tenantGrants =
        SpecificationUtils.accessibleResourcesSubquery(
            query,
            cb,
            currentUser.getId(),
            SpecificationUtils.GrantGroups.KEYED_BY_TENANT,
            resourceType,
            allowedGrantTypes);
    return cb.or(
        resourceId.in(platformGrants),
        SpecificationUtils.tenantKey(cb, resourceId, resourceTenant).in(tenantGrants));
  }

  /**
   * Extracts the inject coverage from the scenario's injects, mapping each inject to its set of
   * (AttackPattern × Platform × Architecture) combinations.
   *
   * @param scenario the scenario containing injects
   * @return a map of injects to their AttackPattern-platform-architecture combinations
   */
  public Map<Inject, Set<Triple<String, Endpoint.PLATFORM_TYPE, String>>>
      extractCombinationAttackPatternPlatformArchitecture(Scenario scenario) {

    return scenario.getInjects().stream()
        .filter(
            inject ->
                inject.getPayload().isEmpty()
                    || (!(inject.getPayload().get() instanceof DnsResolution)
                        && !(inject.getPayload().get() instanceof FileDrop)))
        .map(inject -> inject.getInjectorContract().map(ic -> Map.entry(inject, ic)))
        .flatMap(Optional::stream)
        // Only keep attack patterns that specify both platform and architecture.
        // Other cases should be reviewed depending on the injector contract source: vulnerability,
        // placeholder, other
        .filter(
            entry ->
                entry.getValue().getArch() != null
                    && entry.getValue().getPlatforms() != null
                    && entry.getValue().getPlatforms().length > 0)
        .map(
            entry -> {
              Inject inject = entry.getKey();
              InjectorContract ic = entry.getValue();

              // Extract archs
              Set<String> archs =
                  ALL_ARCHITECTURES.equals(ic.getArch())
                      ? Set.of(arm64.name(), x86_64.name())
                      : Set.of(ic.getArch().name());

              // Extract platforms
              Set<Endpoint.PLATFORM_TYPE> platforms =
                  new HashSet<>(Arrays.asList(ic.getPlatforms()));

              // Generate combinations
              Set<Triple<String, Endpoint.PLATFORM_TYPE, String>> combinations =
                  buildCombinationsAttackPatternPlatformsArchitectures(
                      ic.getAttackPatterns(), platforms, archs);

              return Map.entry(inject, combinations);
            })
        .collect(
            Collectors.toMap(
                Map.Entry::getKey,
                Map.Entry::getValue,
                (v1, v2) -> {
                  Set<Triple<String, Endpoint.PLATFORM_TYPE, String>> merged = new HashSet<>(v1);
                  merged.addAll(v2);
                  return v1;
                }));
  }

  /**
   * Builds the complete set of required combinations of TTPs and platform-architecture pairs.
   *
   * @param attackPatterns list of attack patterns (TTPs)
   * @param platforms set of platforms
   * @param architectures set of architecture
   * @return set of (TTP × Platform × Architecture) combinations
   */
  public static Set<Triple<String, Endpoint.PLATFORM_TYPE, String>>
      buildCombinationsAttackPatternPlatformsArchitectures(
          List<AttackPattern> attackPatterns,
          Set<Endpoint.PLATFORM_TYPE> platforms,
          Set<String> architectures) {

    if (attackPatterns == null || platforms == null || architectures == null) {
      return Collections.emptySet();
    }

    return attackPatterns.stream()
        .flatMap(
            attackPattern -> {
              String id = attackPattern.getId();
              return platforms.stream()
                  .flatMap(
                      platform ->
                          architectures.stream()
                              .map(architecture -> Triple.of(id, platform, architecture)));
            })
        .collect(Collectors.toSet());
  }

  /**
   * Retrieve the payload linked to an inject
   *
   * @param injectId to search payload
   * @return found payload
   * @throws ElementNotFoundException if inject or payload is not found
   */
  public Payload getPayloadByInjectId(String injectId) {
    Inject inject = inject(injectId);
    return inject
        .getPayload()
        .orElseThrow(
            () ->
                new ElementNotFoundException("payload not found on inject with id : " + injectId));
  }

  /**
   * Verify all healthcheck for a given inject
   *
   * @param inject to verify
   * @return converted inject to InjectOutput with healthcheck values
   */
  public List<HealthCheck> runChecks(final Inject inject) {
    if (inject == null) {
      return null;
    }

    List<HealthCheck> healthChecks =
        new ArrayList<>(
            runChecksWithoutRevocation(
                inject,
                this.collectorService.securityPlatformCollectors(inject.getTenant().getId()),
                this.injectorService.findAll(),
                this.assetGroupService::assetsFromAssetGroup));
    healthChecks.addAll(healthCheckUtils.runRevocationChecks(List.of(inject)));
    healthChecks.addAll(runApprovalChecks(List.of(inject)));
    return healthChecks;
  }

  /**
   * The checks of every given inject, as {@link #runChecks(Inject)} returns them, in one list. The
   * collectors, the injectors and the assets of each asset group are loaded once for all the
   * injects, and the payload revocation check runs once over all of them: it reports the revoked
   * payload once, whichever inject runs it.
   */
  public List<HealthCheck> runChecksOfInjects(final List<Inject> injects) {
    List<Injector> injectors = this.injectorService.findAll();
    Map<String, List<Collector>> collectorsByTenantId = new HashMap<>();
    Map<String, List<Asset>> assetsByAssetGroupId = new HashMap<>();
    List<HealthCheck> healthChecks = new ArrayList<>();
    for (Inject inject : injects) {
      healthChecks.addAll(
          runChecksWithoutRevocation(
              inject,
              collectorsByTenantId.computeIfAbsent(
                  inject.getTenant().getId(), this.collectorService::securityPlatformCollectors),
              injectors,
              assetGroupId ->
                  assetsByAssetGroupId.computeIfAbsent(
                      assetGroupId, this.assetGroupService::assetsFromAssetGroup)));
    }
    healthChecks.addAll(healthCheckUtils.runRevocationChecks(injects));
    healthChecks.addAll(runApprovalChecks(injects));
    return healthChecks;
  }

  private List<HealthCheck> runChecksWithoutRevocation(
      Inject inject,
      List<Collector> collectors,
      List<Injector> injectors,
      Function<String, List<Asset>> assetsOfGroup) {
    List<HealthCheck> healthChecks = new ArrayList<>();

    healthChecks.addAll(
        healthCheckUtils.runMailServiceChecks(
            inject,
            ExternalServiceDependency.SMTP,
            smtpService.isServiceAvailable(),
            HealthCheck.Type.SMTP,
            HealthCheck.Status.ERROR));
    healthChecks.addAll(
        healthCheckUtils.runMailServiceChecks(
            inject,
            ExternalServiceDependency.IMAP,
            imapService.isServiceAvailable(),
            HealthCheck.Type.IMAP,
            HealthCheck.Status.WARNING));
    // Every target, not only those a launch would execute: a health check describes the inject's
    // configuration, before any launch, so there is no launcher whose clearance would apply.
    healthChecks.addAll(
        healthCheckUtils.runExecutorChecks(
            inject,
            toAgentsAndAgentlessAssets(
                new ResolvedAssetsToExecute(
                    resolveAllTargetedAssets(inject, assetsOfGroup), Set.of()))));
    healthChecks.addAll(healthCheckUtils.runCollectorChecks(inject, collectors));
    healthChecks.addAll(healthCheckUtils.runAllInjectorChecks(inject, injectors));
    healthChecks.addAll(healthCheckUtils.runContentChecks(inject));

    return healthChecks;
  }

  /**
   * Extract all security platform from a list of injects
   *
   * @param injects to extract security platforms
   * @return distinct security platforms
   */
  public List<SecurityPlatform> extractSecurityPlatforms(List<Inject> injects) {
    Stream<BaseInjectExpectation> allInjectExpectationsStream =
        extractInjectExpectationsFromInjects(injects);
    Set<String> assetIds =
        extractAssetIdsFromInjectExpectationsResults(allInjectExpectationsStream);
    return assetService.securityPlatformsByIds(assetIds);
  }

  /**
   * Create an inject
   *
   * @param inject the inject to save
   * @return the saved inject
   */
  public Inject createInject(Inject inject) {
    return injectRepository.save(inject);
  }

  /**
   * Delete a list of teams from a simulation
   *
   * @param simulationId the ID of the simulation
   * @param teamIds list of team IDs to delete from the simulation
   */
  public void removeTeamsForSimulation(String simulationId, final List<String> teamIds) {
    injectRepository.removeTeamsForExercise(simulationId, teamIds);
  }

  /**
   * Create all injects from a contract research (threat arsenal "add to scenario(s)" mass action).
   * Tracked as a massive operation (header progress indicator): the operation is registered lazily
   * once the first contract page reveals the total, and progresses page by page.
   *
   * @param ctx the request's tenant scope
   * @param exercise to link injects on
   * @param scenarios to link injects on
   * @param input to retrieve all Injector Contracts
   * @param locale to set default inject label
   */
  public void createInjectsFromInjectorContractInput(
      TxCtx ctx,
      Exercise exercise,
      List<Scenario> scenarios,
      InjectorContractSearchPaginationInput input,
      String locale) {

    if (scenarios.isEmpty()) {
      return;
    }

    // Automatic selection only adds actions whose payload is approved (or payload-less), whatever
    // filter the client sent: the others are skipped (see countActionsWithoutApprovedPayload).
    input.setApprovedPayloadsOnly(true);
    input.setSize(INJECTOR_CONTRACT_PAGE_SIZE);
    int pageNumber = 0;
    Page<? extends InjectorContractBaseOutput> page;
    String operationId = null;

    try {
      do {
        page = fetchInjectorContractsPage(input, pageNumber);
        if (operationId == null && page.getTotalElements() > 0) {
          operationId =
              bulkOperationMonitor.start(
                  ctx, "create", "injects", (int) page.getTotalElements() * scenarios.size());
        }
        List<InjectInput> injectInputs = toInjectInputs(page.getContent(), locale);
        if (!injectInputs.isEmpty()) {
          scenarios.forEach(
              scenario -> createAndSaveInjectList(ctx, exercise, scenario, injectInputs));
          bulkOperationMonitor.progress(operationId, injectInputs.size() * scenarios.size());
        }
        pageNumber++;
      } while (page.hasNext());
      if (operationId != null) {
        bulkOperationMonitor.complete(operationId);
      }
    } catch (RuntimeException e) {
      if (operationId != null) {
        bulkOperationMonitor.fail(operationId);
      }
      throw e;
    }
  }

  /**
   * How many actions of a threat arsenal selection a bulk "add to scenario(s)" skips because their
   * payload is not approved. Leaves the input as it was.
   */
  public long countActionsWithoutApprovedPayload(InjectorContractSearchPaginationInput input) {
    boolean approvedPayloadsOnly = input.isApprovedPayloadsOnly();
    var size = input.getSize();
    var page = input.getPage();
    try {
      input.setSize(1);
      input.setApprovedPayloadsOnly(false);
      long selected = fetchInjectorContractsPage(input, 0).getTotalElements();
      input.setApprovedPayloadsOnly(true);
      long approved = fetchInjectorContractsPage(input, 0).getTotalElements();
      return Math.max(0, selected - approved);
    } finally {
      input.setApprovedPayloadsOnly(approvedPayloadsOnly);
      input.setSize(size);
      input.setPage(page);
    }
  }

  private Page<? extends InjectorContractBaseOutput> fetchInjectorContractsPage(
      InjectorContractSearchPaginationInput input, int pageNumber) {
    input.setPage(pageNumber);
    return threatArsenalService.searchInjectorContracts(
        InjectorContractService.OutputMode.FULL, input);
  }

  private List<InjectInput> toInjectInputs(
      List<? extends InjectorContractBaseOutput> contractOutputs, String locale) {

    return contractOutputs.stream()
        .map(this::asFullOutput)
        .map(fullOutput -> createDefaultInjectInput(fullOutput, locale))
        .toList();
  }

  private InjectorContractFullOutput asFullOutput(InjectorContractBaseOutput output) {
    if (output instanceof InjectorContractFullOutput fullOutput) {
      return fullOutput;
    }
    throw new IllegalStateException(
        "Expected InjectorContractFullOutput but got " + output.getClass().getSimpleName());
  }

  private InjectInput createDefaultInjectInput(
      InjectorContractFullOutput injectorContractFullOutput, String locale) {
    InjectInput injectInput = new InjectInput();
    injectInput.setTitle(
        injectorContractFullOutput.getLabels().containsKey(locale)
            ? injectorContractFullOutput.getLabels().get(locale)
            : injectorContractFullOutput.getLabels().get("en"));
    injectInput.setDependsDuration(0L);
    injectInput.setInjectorContract(injectorContractFullOutput.getId());
    // Content is intentionally left null: buildInject then derives it from the contract's
    // dynamic field defaults, which includes the predefined (default) expectations. Setting
    // the raw contract definition here instead used to pollute the inject content and drop
    // the default expectations (#6820).
    return injectInput;
  }

  private ObjectNode convertContent(String content) {
    try {
      return (ObjectNode) mapper.readTree(content);
    } catch (JsonProcessingException e) {
      log.warn("Invalid JSON in inject content", e);
    }
    return null;
  }

  /**
   * Creates and stores a fresh authorisation code when the inject carries secret references or
   * documents; only its hash is stored.
   *
   * @return the raw authorisation code, or {@code null} when the inject has neither
   */
  public String getAuthorisationCodeIfNeeded(ExecutableInject executableInject) {
    Inject inject = executableInject.getInjection().getInject();
    boolean hasSecretReferences =
        executableInject.getSecretReferenceIds() != null
            && !executableInject.getSecretReferenceIds().isEmpty();
    if (!hasSecretReferences && injectDocumentIds(inject).isEmpty()) {
      return null;
    }
    String rawCode = UUID.randomUUID().toString();
    String hashedCode = hashWithSHA256(rawCode);

    injectAuthorisationRepository.deleteAllByInjectId(inject.getId());

    InjectAuthorisation authorisation = new InjectAuthorisation();
    authorisation.setInject(inject);
    authorisation.setCode(hashedCode);
    authorisation.setIssuedAt(Instant.now());
    injectAuthorisationRepository.save(authorisation);

    return rawCode;
  }

  private boolean verifyAuthorisationCode(String injectId, String code) {
    Optional<InjectAuthorisation> authorisationOpt =
        injectAuthorisationRepository.findByInjectId(injectId);
    if (authorisationOpt.isEmpty()) {
      return false;
    }

    InjectAuthorisation authorisation = authorisationOpt.get();
    return authorisation.getCode().equals(hashWithSHA256(code));
  }

  private boolean isCredentialAccessDeniedStatus(SecretReference.SECRET_STATUS status) {
    return status == SecretReference.SECRET_STATUS.AUTH_FAILED
        || status == SecretReference.SECRET_STATUS.PERMISSION_DENIED;
  }

  private boolean isCredentialInactiveStatus(SecretReference.SECRET_STATUS status) {
    return status == SecretReference.SECRET_STATUS.TIMEOUT
        || status == SecretReference.SECRET_STATUS.NETWORK_ERROR
        || status == SecretReference.SECRET_STATUS.UNSUPPORTED
        || status == SecretReference.SECRET_STATUS.FORMAT_ERROR
        || status == SecretReference.SECRET_STATUS.UNKNOWN;
  }

  private SecretReference getResolvableInjectSecretReferenceOrThrow(
      Inject inject, String attachmentId) {
    SecretReference secretReference =
        inject.getSecretReferences().stream()
            .filter(ref -> ref.getId().equals(attachmentId))
            .findFirst()
            .orElseThrow(() -> new CredentialResolutionException(CREDENTIAL_NOT_FOUND));

    SecretReference.SECRET_STATUS status = secretReference.getStatus();
    if (isCredentialAccessDeniedStatus(status)) {
      throw new CredentialResolutionException(CREDENTIAL_ACCESS_DENIED);
    }
    if (isCredentialInactiveStatus(status)) {
      throw new CredentialResolutionException(CREDENTIAL_INACTIVE);
    }
    return secretReference;
  }

  private boolean verifyInjectStatusIsInProgress(Inject inject) {
    return inject.getStatus().isPresent()
        && ExecutionStatus.INJECT_EXECUTION_IN_PROGRESS_STATUSES.contains(
            inject.getStatus().get().getName());
  }

  /**
   * Resolves and validates the credential reference targeted by an inject attachment request.
   *
   * <p>This method validates the inject-scoped authorisation and ensures the attachment belongs to
   * the inject and is in a resolvable state. The actual plaintext secret resolution is delegated to
   * {@code CredentialService}.
   *
   * @param injectId the identifier of the owning inject
   * @param input the attachment identifier and authorisation code supplied by the injector
   * @return the validated credential reference to resolve
   * @throws ElementNotFoundException when the inject cannot be found in this scope
   * @throws CredentialResolutionException with {@code CREDENTIAL_NOT_FOUND} when the credential is
   *     not on the inject, {@code CREDENTIAL_ACCESS_DENIED} when the authorisation is invalid or
   *     the credential is access denied, {@code CREDENTIAL_INACTIVE} when the credential is
   *     inactive
   */
  public CredentialSecretReference getSecretReferenceOrThrow(
      String injectId, InjectAttachmentInput input) {
    Inject inject = injectRepository.findById(injectId).orElseThrow(ElementNotFoundException::new);

    try {
      if (!verifyInjectStatusIsInProgress(inject)
          || !verifyAuthorisationCode(injectId, input.getAuthorisation())) {
        throw new CredentialResolutionException(CREDENTIAL_ACCESS_DENIED);
      }

      SecretReference secretReference =
          getResolvableInjectSecretReferenceOrThrow(inject, input.getAttachmentId());

      return (CredentialSecretReference) secretReference;
    } catch (CredentialResolutionException e) {
      // Every refusal carrying a credential error code feeds the telemetry failure breakdown.
      credentialMetricCollector.addResolutionFailure(e.getErrorCode());
      throw e;
    }
  }

  /**
   * Resolves a document of an inject in progress, for the holder of its authorisation code.
   *
   * @param ctx the request's tenant scope
   * @param injectId the identifier of the owning inject
   * @param input the document identifier and authorisation code received with the inject
   * @return the document, in the inject's tenant
   * @throws ElementNotFoundException when the inject cannot be found in this scope, or the document
   *     is not one of the inject's documents
   * @throws ForbiddenException when the inject is not in progress or the code is invalid
   */
  @Transactional(readOnly = true)
  public Document getInjectDocumentOrThrow(
      TxCtx ctx, String injectId, InjectAttachmentInput input) {
    Inject inject = injectInScope(ctx, injectId);
    if (!verifyInjectStatusIsInProgress(inject)
        || !verifyAuthorisationCode(injectId, input.getAuthorisation())) {
      throw new ForbiddenException("Access denied");
    }
    if (!injectDocumentIds(inject).contains(input.getAttachmentId())) {
      throw new ElementNotFoundException("Document not found");
    }
    return documentService.documentInTenant(input.getAttachmentId(), inject.getTenant().getId());
  }

  /** Attached documents, the payload's file, and the document arguments of the inject content. */
  public Set<String> injectDocumentIds(Inject inject) {
    Set<String> ids = new HashSet<>();
    inject.getDocuments().stream()
        .filter(InjectDocument::isAttached)
        .forEach(injectDocument -> ids.add(injectDocument.getDocument().getId()));
    inject
        .getPayload()
        .ifPresent(
            payload -> {
              payload.getAttachedDocument().ifPresent(document -> ids.add(document.getId()));
              documentArgumentIds(payload, inject.getContent()).forEach(ids::add);
            });
    return ids;
  }

  private Stream<String> documentArgumentIds(Payload payload, ObjectNode content) {
    if (payload.getArguments() == null) {
      return Stream.empty();
    }
    return payload.getArguments().stream()
        .filter(argument -> PrimitiveType.Document == argument.getType())
        .map(
            argument -> {
              JsonNode value = content == null ? null : content.get(argument.getKey());
              return value != null && !value.asText().isEmpty()
                  ? value.asText()
                  : argument.getDefaultValue();
            })
        .filter(StringUtils::isNotBlank);
  }
}
