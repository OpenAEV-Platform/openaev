package io.openaev.service.threat_arsenal;

import static io.openaev.utils.ArchitectureFilterUtils.handleArchitectureFilter;
import static io.openaev.utils.ThreatArsenalFilterUtils.ACTION_TO_ENTITY_FIELDS;
import static io.openaev.utils.ThreatArsenalFilterUtils.ENTITY_TO_ACTION_FIELDS;
import static io.openaev.utils.pagination.PaginationUtils.buildPaginationCriteriaBuilder;
import static io.openaev.utils.pagination.SearchUtilsJpa.computeSearchJpa;

import com.fasterxml.jackson.databind.node.ArrayNode;
import io.openaev.api.threat_arsenal.PayloadFieldChangeOutput;
import io.openaev.api.threat_arsenal.dto.*;
import io.openaev.config.TenantWriteScopeResolver;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.Filters;
import io.openaev.database.model.Injector;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.Payload;
import io.openaev.database.model.PayloadApproval;
import io.openaev.database.model.ResourceType;
import io.openaev.database.model.SecurityPlatform;
import io.openaev.database.model.User;
import io.openaev.database.specification.InjectorContractSpecification;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.injector_contract.InjectorContractService;
import io.openaev.rest.injector_contract.form.InjectorContractUpdateMappingInput;
import io.openaev.rest.injector_contract.input.InjectorContractSearchPaginationInput;
import io.openaev.rest.injector_contract.output.InjectorContractAuthorCountOutput;
import io.openaev.rest.injector_contract.output.InjectorContractBaseOutput;
import io.openaev.rest.injector_contract.output.InjectorContractDomainCountOutput;
import io.openaev.rest.payload.form.PayloadCreateInput;
import io.openaev.rest.payload.form.PayloadUpdateInput;
import io.openaev.rest.payload.output.PayloadSimple;
import io.openaev.rest.payload.service.PayloadCreationService;
import io.openaev.rest.payload.service.PayloadService;
import io.openaev.rest.payload.service.PayloadUpdateService;
import io.openaev.schema.SchemaUtils;
import io.openaev.schema.model.PropertySchemaDTO;
import io.openaev.service.PermissionService;
import io.openaev.service.UserService;
import io.openaev.service.detection_remediation.DetectionRemediationService;
import io.openaev.service.payload.PayloadFieldChangeService;
import io.openaev.service.payload.PayloadUsageService;
import io.openaev.service.payload_approval.PayloadApprovalService;
import io.openaev.service.payload_approval.PayloadUsage;
import io.openaev.service.utils.BulkDeleteExecutor;
import io.openaev.utils.ThreatArsenalFilterUtils;
import io.openaev.utils.TxCtxScopeUtils;
import io.openaev.utils.mapper.ThreatArsenalMapper;
import io.openaev.utils.pagination.SearchPaginationInput;
import jakarta.annotation.Nullable;
import jakarta.persistence.criteria.Join;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.domain.Page;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@RequiredArgsConstructor
@Service
public class ThreatArsenalService {

  private final PayloadCreationService payloadCreationService;
  private final PayloadUpdateService payloadUpdateService;
  private final PayloadService payloadService;
  private final InjectorContractService injectorContractService;
  private final PayloadUsageService payloadUsageService;
  private final ThreatArsenalMapper threatArsenalMapper;
  private final DetectionRemediationService detectionRemediationService;
  private final BulkDeleteExecutor bulkDeleteExecutor;
  private final ProvidingFilterSpecificationBuilder providingFilterSpecificationBuilder;
  private final UserService userService;
  private final TenantWriteScopeResolver writeScopeResolver;
  private final PayloadApprovalService payloadApprovalService;
  private final PayloadFieldChangeService payloadFieldChangeService;
  // Payload approval: where a payload version runs, for the approver (not the version usages).
  private final io.openaev.service.payload_approval.PayloadApprovalUsageService
      payloadApprovalUsageService;

  // PermissionService pulls in InjectService, which depends on this service, so a plain
  // constructor-injected field here is a circular bean dependency. @Lazy setter injection (same
  // pattern as TenantGroupService.setPermissionService) defers resolving it until first use.
  private PermissionService permissionService;

  @Autowired
  public void setPermissionService(@Lazy PermissionService permissionService) {
    this.permissionService = permissionService;
  }

  /** Injector types considered "tabletop" (email, SMS, challenges, media pressure). */
  public static final List<String> TABLETOP_INJECTOR_TYPES =
      List.of("openaev_email", "openaev_ovh_sms", "openaev_challenge", "openaev_channel");

  /** Max page size allowed by {@code Pagination}; used to page through select-all bulk deletes. */
  private static final int MAX_PAGE_SIZE = 1000;

  private static final String PAYLOAD_STATUS_FILTER_KEY = "injector_contract_payload_status";
  private static final String APPROVAL_FILTER_KEY = "injector_contract_payload_approval_status";
  // Payload drafts: a value of the Status filter that is not a payload status.
  public static final String DRAFT_APPROVAL_VALUE = "DRAFT";

  /**
   * Retrieves a threat arsenal action by its identifier and returns the full-detail output.
   *
   * <p>Loads the underlying {@link Payload} together with attack-pattern, domain and tag IDs
   * resolved through the injector contract, then maps everything to a
   *
   * @param actionId the action (payload) identifier
   * @return the fully populated action output DTO
   */
  public ThreatArsenalActionFullOutput findById(String actionId) {
    InjectorContract injectorContract = injectorContractService.injectorContract(actionId);

    if (injectorContract.getPayload() != null) {
      PayloadService.PayloadWithRelatedEntities payloadWithRelatedEntities =
          payloadService.findPayloadWithRelatedEntities(injectorContract.getPayload().getId());
      return threatArsenalMapper.toThreatArsenalActionFullOutput(
          payloadWithRelatedEntities.payload(),
          injectorContract.getId(),
          injectorContract.getLabels(),
          payloadWithRelatedEntities.attackPatternIds(),
          payloadWithRelatedEntities.domainIds(),
          payloadWithRelatedEntities.tagIds());
    }

    return threatArsenalMapper.toThreatArsenalActionFullOutput(injectorContract);
  }

  /**
   * Returns the filterable property schemas for the threat arsenal view.
   *
   * <p>Since {@code ThreatArsenalAction} is a DTO (not a JPA entity), this method introspects the
   * underlying {@link InjectorContract} entity and translates {@code injector_contract_*} JSON
   * names to their {@code action_*} equivalents so that the frontend filter system works
   * transparently with the threat-arsenal naming convention.
   *
   * @param filterableOnly when {@code true}, only filterable properties are returned
   * @param filterNames if non-empty, restricts the result to properties whose translated JSON name
   *     matches one of these values
   * @return the translated property schemas
   * @throws ClassNotFoundException if {@link InjectorContract} cannot be introspected
   */
  public List<PropertySchemaDTO> getSchemas(boolean filterableOnly, List<String> filterNames)
      throws ClassNotFoundException {
    // Translate action_* filter names to injector_contract_* for matching
    List<String> translatedFilterNames =
        filterNames.stream().map(name -> ACTION_TO_ENTITY_FIELDS.getOrDefault(name, name)).toList();

    return SchemaUtils.schemaWithSubtypes(InjectorContract.class).stream()
        .filter(p -> !filterableOnly || p.isFilterable())
        .filter(
            p -> translatedFilterNames.isEmpty() || translatedFilterNames.contains(p.getJsonName()))
        .map(
            p -> {
              PropertySchemaDTO dto = new PropertySchemaDTO(p);
              dto.setJsonName(
                  ENTITY_TO_ACTION_FIELDS.getOrDefault(dto.getJsonName(), dto.getJsonName()));
              return dto;
            })
        .toList();
  }

  /**
   * Returns the number of injector contracts per domain, applying the given search filters.
   *
   * <p>Translates {@code action_*} filter keys to their {@code injector_contract_*} counterparts
   * and applies the architecture filter before delegating to {@link InjectorContractService}.
   *
   * @param input the search and pagination parameters (only filters are used)
   * @return a list of domain counts
   */
  public List<InjectorContractDomainCountOutput> getDomainCounts(SearchPaginationInput input) {
    SearchPaginationInput filtered =
        handleArchitectureFilter(ThreatArsenalFilterUtils.translateSearchInput(input));
    return injectorContractService.getDomainCounts(filtered, draftScope(filtered));
  }

  /**
   * Author facet counts for the current filters, so the sidebar can show every author and grey out
   * the zero-count ones. Uses the same {@code action_*} -> {@code injector_contract_*} translation
   * as the search route.
   */
  public List<InjectorContractAuthorCountOutput> getAuthorCounts(SearchPaginationInput input) {
    SearchPaginationInput filtered =
        handleArchitectureFilter(ThreatArsenalFilterUtils.translateSearchInput(input));
    return injectorContractService.getAuthorCounts(filtered, draftScope(filtered));
  }

  /**
   * Platform and payload-status facet counts for the current filters, so the sidebar can display
   * live counts on its fixed-universe facets (like the domain and author facets). Uses the same
   * {@code action_*} -> {@code injector_contract_*} translation as the search route.
   */
  public ThreatArsenalFacetCountsOutput getFacetCounts(SearchPaginationInput input) {
    SearchPaginationInput filtered =
        handleArchitectureFilter(ThreatArsenalFilterUtils.translateSearchInput(input));
    Specification<InjectorContract> scope = draftScope(filtered);
    Map<String, Long> statuses =
        new LinkedHashMap<>(injectorContractService.getStatusCounts(filtered));
    // Payload drafts: the Draft row of the Status facet counts the actions with a draft, among the
    // same results.
    statuses.put(
        DRAFT_APPROVAL_VALUE,
        injectorContractService.countWithin(
            filtered, scope.and(InjectorContractSpecification.withPayloadDraft())));
    return new ThreatArsenalFacetCountsOutput(
        injectorContractService.getPlatformCounts(filtered, scope),
        statuses,
        injectorContractService.getApprovalStatusCounts(filtered, scope));
  }

  /**
   * Populates a {@link PayloadUpdateInput} with the fields common to all action inputs.
   *
   * @param source the action input holding the common field values
   * @return a populated {@link PayloadUpdateInput}
   */
  private PayloadUpdateInput getPayloadUpdateInputFromCommonActionInput(CommonActionInput source) {
    PayloadUpdateInput target = new PayloadUpdateInput();
    target.setName(source.name());
    target.setPlatforms(source.platforms());
    target.setDescription(source.description());
    target.setExecutor(source.executor());
    target.setContent(source.content());
    target.setExecutionArch(source.executionArch());
    target.setExpectations(source.expectations());
    // Per-expectation security-platform scope (empty/absent = any platform). Keep the input's
    // non-null default map when the caller omits it so we never null out the payload field.
    if (source.expectedSecurityPlatforms() != null) {
      target.setExpectedSecurityPlatforms(source.expectedSecurityPlatforms());
    }
    target.setExecutableFile(source.executableFile());
    target.setFileDropFile(source.fileDropFile());
    target.setHostname(source.hostname());
    target.setArguments(source.arguments());
    target.setPrerequisites(source.prerequisites());
    target.setCleanupExecutor(source.cleanupExecutor());
    target.setCleanupCommand(source.cleanupCommand());
    target.setTagIds(source.tagIds());
    target.setAttackPatternsIds(source.attackPatternsIds());
    target.setDetectionRemediations(source.detectionRemediations());
    target.setOutputParsers(source.outputParsers());
    target.setDomainIds(source.domainIds());
    return target;
  }

  private PayloadCreateInput convertActionCreateInputToPayloadCreateInput(
      ThreatArsenalActionCreateInput actionInput) {
    PayloadCreateInput payloadInput = new PayloadCreateInput();
    BeanUtils.copyProperties(getPayloadUpdateInputFromCommonActionInput(actionInput), payloadInput);
    payloadInput.setType(actionInput.type());
    payloadInput.setSource(actionInput.source());
    payloadInput.setStatus(actionInput.status());
    return payloadInput;
  }

  /**
   * Retrieves the security platforms associated with the remediation of a given action.
   *
   * <p>Resolves the injector contract by the given action ID and fetches the security platforms
   * linked to the underlying payload's detection remediations. Only payload-based injector
   * contracts are supported.
   *
   * @param actionId the action (injector contract) identifier
   * @return the list of security platforms associated with the action's payload
   * @throws ElementNotFoundException if the injector contract is not payload-based
   */
  public List<SecurityPlatform> getSecurityPlatformsForActionRemediation(String actionId) {
    InjectorContract injectorContract = injectorContractService.injectorContract(actionId);
    Payload payload = injectorContract.getPayload();
    if (payload == null) {
      throw new ElementNotFoundException(
          "Only payload-based threat arsenal items can provide security platforms for action remediation.");
    }

    return detectionRemediationService.securityPlatformsForPayload(payload.getId());
  }

  /**
   * Creates a new threat arsenal action.
   *
   * <p>Converts the action input into a payload create input, delegates the creation to the payload
   * creation service, and maps the result back to a {@link ThreatArsenalAction}.
   *
   * @param actionInput the creation input containing the new action values
   * @return the created threat arsenal action
   */
  @Transactional(rollbackFor = Exception.class)
  public ThreatArsenalAction create(TxCtx ctx, ThreatArsenalActionCreateInput actionInput) {
    payloadService.assertNameAvailable(
        writeScopeResolver.tenantForWrite(ctx, null), actionInput.name(), null);
    PayloadCreateInput payloadCreateInput =
        convertActionCreateInputToPayloadCreateInput(actionInput);
    PayloadCreationService.PayloadInjectorContractCreationResult result =
        this.payloadCreationService.createPayload(ctx, payloadCreateInput);
    return threatArsenalMapper.toThreatArsenalAction(result.injectorContract());
  }

  /**
   * Updates an existing threat arsenal action.
   *
   * <p>Converts the action input into a payload update input, resolves the payload ID from the
   * injector contract, delegates the update to the payload update service, and maps the result back
   * to a {@link ThreatArsenalAction}.
   *
   * @param actionId the ID of the action to update — equals the injector contract ID
   * @param actionInput the update input containing the new action values
   * @return the updated threat arsenal action
   */
  @Transactional(rollbackFor = Exception.class)
  public ThreatArsenalAction update(String actionId, ThreatArsenalActionUpdateInput actionInput) {
    // resolve the payload ID from the injector contract
    InjectorContract injectorContract = injectorContractService.injectorContract(actionId);

    if (injectorContract.getPayload() == null) {
      return updateActionNotPayloadBased(injectorContract, actionInput);
    }

    return updateActionPayloadBased(injectorContract, actionInput);
  }

  /**
   * Payload drafts: rewrites the action's rejected version with the content fixed in its draft,
   * keeping its number, and sends it for approval again.
   */
  public ThreatArsenalAction rework(String actionId, ThreatArsenalActionUpdateInput actionInput) {
    InjectorContract injectorContract = injectorContractService.injectorContract(actionId);
    Payload payload = injectorContract.getPayload();
    if (payload == null) {
      throw new BadRequestException("Action " + actionId + " has no payload version to fix.");
    }
    requirePayloadFields(actionInput);
    payloadService.assertRenameAvailable(payload, actionInput.name());
    PayloadUpdateService.PayloadSaveResult result =
        payloadUpdateService.rework(
            payload.getId(), getPayloadUpdateInputFromCommonActionInput(actionInput));
    return threatArsenalMapper.toThreatArsenalAction(result.injectorContract());
  }

  // Missing required fields are a client mistake, not a server fault: raise the domain
  // BadRequestException (400) so the caller gets an actionable message it can auto-correct,
  // instead of leaning on the catch-all IllegalArgumentException mapper.
  private static void requirePayloadFields(ThreatArsenalActionUpdateInput actionInput) {
    if (actionInput.executionArch() == null) {
      throw new BadRequestException("action_execution_arch is required for payload-based actions");
    }
    if (actionInput.expectations() == null) {
      throw new BadRequestException("action_expectations is required for payload-based actions");
    }
  }

  private ThreatArsenalAction updateActionPayloadBased(
      InjectorContract injectorContract, ThreatArsenalActionUpdateInput actionInput) {
    requirePayloadFields(actionInput);
    Payload payload = injectorContract.getPayload();
    payloadService.assertRenameAvailable(payload, actionInput.name());
    // convert ThreatArsenalActionUpdateInput into PayloadUpdateInput
    PayloadUpdateInput payloadInput = getPayloadUpdateInputFromCommonActionInput(actionInput);
    // update payload using the resolved payload ID
    PayloadUpdateService.PayloadSaveResult result =
        this.payloadUpdateService.saveVersion(injectorContract.getPayload().getId(), payloadInput);
    ThreatArsenalAction action =
        threatArsenalMapper.toThreatArsenalAction(result.injectorContract());
    if (result.newVersion()) {
      // Payload approval: the version whose injects the saver may move, the approved one the new
      // version replaces.
      action.setPreviousVersionActionId(
          result.previous().getId().equals(payload.getId())
              ? injectorContract.getId()
              : injectorContractService.findByPayload(result.previous()).getId());
      action.setPreviousVersionUsages(result.previousUsages());
    }
    return action;
  }

  /**
   * What the action's version changes compared with another version of the same payload, field by
   * field; with no other version (a first version), everything it has is added.
   */
  public List<PayloadFieldChangeOutput> versionChanges(
      String actionId, @Nullable String comparedToActionId) {
    InjectorContract contract = injectorContractService.injectorContract(actionId);
    Payload version = contract.getPayload();
    if (version == null) {
      throw new BadRequestException("Action " + actionId + " has no payload version.");
    }
    if (comparedToActionId == null) {
      return fieldChanges(
          payloadFieldChangeService.between(null, null, version, contract.getAttackPatterns()));
    }
    InjectorContract other = injectorContractService.injectorContract(comparedToActionId);
    Payload otherVersion = other.getPayload();
    if (otherVersion == null
        || !otherVersion.getIdentity().getId().equals(version.getIdentity().getId())) {
      throw new BadRequestException(
          "Action " + comparedToActionId + " is not a version of the same payload.");
    }
    return fieldChanges(
        payloadFieldChangeService.between(
            otherVersion, other.getAttackPatterns(), version, contract.getAttackPatterns()));
  }

  /**
   * Payload drafts: what the editor's content changes in the action's version, field by field,
   * without saving anything.
   */
  public List<PayloadFieldChangeOutput> contentChanges(
      String actionId, ThreatArsenalActionUpdateInput actionInput) {
    InjectorContract contract = injectorContractService.injectorContract(actionId);
    if (contract.getPayload() == null) {
      throw new BadRequestException("Action " + actionId + " has no payload version.");
    }
    return fieldChanges(
        payloadUpdateService.contentChanges(
            contract.getPayload().getId(),
            getPayloadUpdateInputFromCommonActionInput(actionInput)));
  }

  private static List<PayloadFieldChangeOutput> fieldChanges(ArrayNode changes) {
    List<PayloadFieldChangeOutput> outputs = new ArrayList<>();
    changes.forEach(
        change ->
            outputs.add(
                new PayloadFieldChangeOutput(
                    change.get("field").asText(), change.get("before"), change.get("after"))));
    return outputs;
  }

  private ThreatArsenalAction updateActionNotPayloadBased(
      InjectorContract injectorContract, ThreatArsenalActionUpdateInput actionInput) {
    InjectorContractUpdateMappingInput injectorContractInput =
        getInjectorContractUpdateMappingInputFromActionInput(actionInput);
    InjectorContract injectorContractUpdated =
        injectorContractService.updateInjectorContractTTPDomainsAndTags(
            injectorContract, injectorContractInput);
    return threatArsenalMapper.toThreatArsenalAction(injectorContractUpdated);
  }

  private InjectorContractUpdateMappingInput getInjectorContractUpdateMappingInputFromActionInput(
      ThreatArsenalActionUpdateInput actionInput) {
    InjectorContractUpdateMappingInput input = new InjectorContractUpdateMappingInput();
    input.setAttackPatternsIds(actionInput.attackPatternsIds());
    input.setDomainIds(actionInput.domainIds());
    input.setTagIds(actionInput.tagIds());
    return input;
  }

  // -- APPROVAL --

  /**
   * Approves the pending payload version of an action. Its injects stay where they are: when the
   * approved version replaces an approved version still in use, the output names that version's
   * action and its usages, so the approver can move them (the "new version" dialog).
   */
  @Transactional(rollbackFor = Exception.class)
  public ThreatArsenalApprovalDecisionOutput approve(
      String actionId, ThreatArsenalApproveInput input) {
    Payload version = payloadForDecision(actionId);
    PayloadApproval approval =
        payloadApprovalService.approve(version, userService.currentUser(), input.comment());
    Optional<PayloadApprovalService.MoveOffer> offer =
        payloadApprovalService.moveOffer(version).filter(o -> o.fromContract() != null);
    return decision(
        actionId,
        version,
        approval,
        offer.map(o -> o.fromContract().getId()).orElse(null),
        offer.map(PayloadApprovalService.MoveOffer::usages).orElse(null));
  }

  /**
   * Rejects the pending or approved payload version of an action; its injects stay where they are
   * and can no longer run it.
   */
  public ThreatArsenalApprovalDecisionOutput reject(
      String actionId, ThreatArsenalRejectInput input) {
    Payload version = payloadForDecision(actionId);
    PayloadApproval rejection =
        payloadApprovalService.reject(version, userService.currentUser(), input.reason());
    return decision(actionId, version, rejection, null, null);
  }

  /**
   * Moves the approved or rejected payload version of an action back to pending approval; its
   * injects stay where they are and can no longer run it until it is approved again.
   */
  public ThreatArsenalApprovalDecisionOutput reopen(
      String actionId, ThreatArsenalReopenInput input) {
    Payload version = payloadForDecision(actionId);
    PayloadApproval entry =
        payloadApprovalService.reopen(version, userService.currentUser(), input.comment());
    return decision(actionId, version, entry, null, null);
  }

  private static ThreatArsenalApprovalDecisionOutput decision(
      String actionId,
      Payload version,
      PayloadApproval entry,
      String previousActionId,
      Integer previousUsages) {
    return new ThreatArsenalApprovalDecisionOutput(
        actionId,
        version.getApprovalStatus(),
        PayloadApprovalOutput.from(entry),
        version.getId(),
        version.getVersion(),
        previousActionId,
        previousUsages);
  }

  /** Approval history of the payload of an action, newest first; empty for payload-less actions. */
  public List<PayloadApprovalOutput> approvals(String actionId) {
    InjectorContract injectorContract = injectorContractService.injectorContract(actionId);
    if (injectorContract.getPayload() == null) {
      return List.of();
    }
    return payloadApprovalService.history(injectorContract.getPayload().getId()).stream()
        .map(PayloadApprovalOutput::from)
        .toList();
  }

  /**
   * Where the payload of an action is used (empty for a payload-less action). Names only for the
   * resource types the current user can read.
   */
  public PayloadUsage usage(String actionId) {
    InjectorContract injectorContract = injectorContractService.injectorContract(actionId);
    if (injectorContract.getPayload() == null) {
      return new PayloadUsage(0, 0, 0, null, null, null);
    }
    return payloadApprovalUsageService.usage(
        injectorContract.getPayload().getId(), userService.currentUserOrNull());
  }

  private Payload payloadForDecision(String actionId) {
    InjectorContract injectorContract = injectorContractService.injectorContract(actionId);
    if (injectorContract.getPayload() == null) {
      throw new BadRequestException(
          "This action has no payload: built-in actions are always usable and need no approval.");
    }
    return payloadService.payloadForDecision(injectorContract.getPayload().getId());
  }

  /**
   * Duplicates an existing threat arsenal action.
   *
   * <p>Delegates the duplication to the payload service and maps the result back to a {@link
   * ThreatArsenalAction}. Native injector contracts (no payload) cannot be duplicated: they must be
   * reused by id. Returning 404 here used to look like a missing id and sent agents hunting for a
   * different contract or inventing a weaker original Command.
   *
   * @param actionId the ID of the action to duplicate
   * @return the newly created threat arsenal action copy
   * @throws BadRequestException if the injector contract is not payload-based
   */
  @Transactional(rollbackFor = Exception.class)
  public ThreatArsenalAction duplicate(String actionId) {
    // resolve the payload ID from the injector contract
    InjectorContract injectorContract = injectorContractService.injectorContract(actionId);
    Payload payload = injectorContract.getPayload();
    if (payload == null) {
      throw new BadRequestException(
          "This threat arsenal item is a native injector (not payload-based) and cannot be"
              + " duplicated. Reuse its injector contract id as-is. Only payload-based actions"
              + " (Command, FileDrop, Executable, DnsResolution, and other payload types) can be"
              + " duplicated so parsers can be added on the copy.");
    }

    PayloadCreationService.PayloadInjectorContractCreationResult result =
        this.payloadService.duplicate(payload.getId());
    return threatArsenalMapper.toThreatArsenalAction(result.injectorContract());
  }

  /**
   * Search for Injector Contracts, depending on pagination input and filter
   *
   * @param mode output mode
   * @param input to filter
   * @return the injector contracts search results
   */
  public Page<? extends InjectorContractBaseOutput> searchInjectorContracts(
      InjectorContractService.OutputMode mode, InjectorContractSearchPaginationInput input) {
    SearchPaginationInput searchInput =
        handleArchitectureFilter(ThreatArsenalFilterUtils.translateSearchInput(input));
    // Before the providing filter is extracted: it removes the Draft values it replaces.
    Specification<InjectorContract> scope = draftScope(searchInput);
    ProvidingFilterSpecificationBuilder.ProvidingFilterContext providingFilterContext =
        providingFilterSpecificationBuilder.extractProvidingFilter(searchInput);
    Specification<InjectorContract> searchSpecification =
        computeSearchJpa(searchInput.getTextSearch());
    return buildPaginationCriteriaBuilder(
        (spec, specCount, pageable) ->
            this.injectorContractService.getSinglePage(
                combineWithProvidingSpec(
                    input.restrictToPickable(spec.and(scope)),
                    providingFilterContext,
                    searchSpecification),
                combineWithProvidingSpec(
                    input.restrictToPickable(specCount.and(scope)),
                    providingFilterContext,
                    searchSpecification),
                pageable,
                mode,
                input.getInjectorContractIdsToIgnore(),
                input.getInjectorContractIdsToProcess(),
                input.isGroupByPrimaryDomain()),
        providingFilterContext.searchInput(),
        InjectorContract.class);
  }

  /**
   * Search for non-tabletop Injector Contracts (excludes email, SMS, challenges, media pressure).
   * Adds a JPA specification to filter out contracts whose injector type is in {@link
   * #TABLETOP_INJECTOR_TYPES}.
   *
   * @param mode output mode
   * @param input to filter
   * @return the injector contracts search results excluding tabletop types
   */
  public Page<? extends InjectorContractBaseOutput> searchNonTabletopInjectorContracts(
      InjectorContractService.OutputMode mode, InjectorContractSearchPaginationInput input) {
    SearchPaginationInput searchInput =
        handleArchitectureFilter(ThreatArsenalFilterUtils.translateSearchInput(input));
    // Before the providing filter is extracted: it removes the Draft values it replaces.
    Specification<InjectorContract> scope = draftScope(searchInput);
    ProvidingFilterSpecificationBuilder.ProvidingFilterContext providingFilterContext =
        providingFilterSpecificationBuilder.extractProvidingFilter(searchInput);
    Specification<InjectorContract> searchSpecification =
        computeSearchJpa(searchInput.getTextSearch());
    Specification<InjectorContract> excludeTabletop =
        (root, query, cb) -> {
          Join<?, Injector> injectorJoin = root.join("injectorLinks").join("injector");
          return cb.not(injectorJoin.get("type").in(TABLETOP_INJECTOR_TYPES));
        };

    return buildPaginationCriteriaBuilder(
        (spec, specCount, pageable) ->
            this.injectorContractService.getSinglePage(
                combineWithProvidingSpec(
                    input.restrictToPickable(spec.and(excludeTabletop).and(scope)),
                    providingFilterContext,
                    searchSpecification),
                combineWithProvidingSpec(
                    input.restrictToPickable(specCount.and(excludeTabletop).and(scope)),
                    providingFilterContext,
                    searchSpecification),
                pageable,
                mode,
                input.getInjectorContractIdsToIgnore(),
                input.getInjectorContractIdsToProcess(),
                input.isGroupByPrimaryDomain()),
        providingFilterContext.searchInput(),
        InjectorContract.class);
  }

  /**
   * Payload drafts: Draft is a value of the Status filter, not a payload status. When it is ticked,
   * the filter is replaced by "one of the other ticked statuses, or a payload with a draft". Views
   * saved while Draft was a value of the Approval filter are read the same way on that filter.
   * Removes the filters it replaces from the filters it reads.
   */
  private Specification<InjectorContract> draftScope(SearchPaginationInput input) {
    Filters.FilterGroup group = input.getFilterGroup();
    if (group == null) {
      return Specification.unrestricted();
    }
    Specification<InjectorContract> scope = Specification.unrestricted();
    Optional<List<String>> status = draftValues(group, PAYLOAD_STATUS_FILTER_KEY);
    if (status.isPresent()) {
      scope =
          scope.and(
              InjectorContractSpecification.withPayloadStatusOrDraft(
                  enumValues(status.get(), Payload.PAYLOAD_STATUS.class)));
    }
    Optional<List<String>> approval = draftValues(group, APPROVAL_FILTER_KEY);
    if (approval.isPresent()) {
      scope =
          scope.and(
              InjectorContractSpecification.withApprovalStatusOrDraft(
                  enumValues(approval.get(), Payload.PAYLOAD_APPROVAL_STATUS.class)));
    }
    return scope;
  }

  /** The values of the {@code key} filter when Draft is one of them; that filter is removed. */
  private static Optional<List<String>> draftValues(Filters.FilterGroup group, String key) {
    Optional<List<String>> values =
        group
            .findByKey(key)
            .filter(f -> f.getOperator() == Filters.FilterOperator.eq)
            .map(Filters.Filter::getValues)
            .filter(v -> v != null && v.contains(DRAFT_APPROVAL_VALUE));
    values.ifPresent(v -> group.removeByKey(key));
    return values;
  }

  private static <E extends Enum<E>> List<E> enumValues(List<String> values, Class<E> type) {
    return Arrays.stream(type.getEnumConstants())
        .filter(constant -> values.contains(constant.name()))
        .toList();
  }

  private Specification<InjectorContract> combineWithProvidingSpec(
      Specification<InjectorContract> baseSpecification,
      ProvidingFilterSpecificationBuilder.ProvidingFilterContext providingFilterContext,
      Specification<InjectorContract> searchSpecification) {
    return providingFilterSpecificationBuilder.combine(
        baseSpecification, providingFilterContext, searchSpecification);
  }

  /**
   * Deletes a payload-based threat arsenal action.
   *
   * <p>Resolves the injector contract by the given action ID and deletes it. Only payload-based
   * actions can be deleted. The associated {@link Payload} is automatically removed via JPA cascade
   * ({@code CascadeType.REMOVE}) configured on {@link InjectorContract#getPayload()}.
   *
   * @param actionId the ID of the action to delete — equals the injector contract ID
   * @throws ElementNotFoundException if the injector contract is not payload-based
   */
  @Transactional(rollbackFor = Exception.class)
  public void delete(
      // TenantScopeTransactionAspect reads it to set the tenant scope for this transaction
      // (isEligibleForDeletion resolves InjectorContract#getInjectorType(), which is v2
      // tenant-scoped through the injectors table; without a scope it silently reads null and
      // every action looks "orphaned", bypassing the deletion guard). The body reads the tenant
      // of the copy to delete from it too.
      TxCtx ctx, String actionId) {
    String tenantId = TxCtxScopeUtils.requireOneTenantOfScope(ctx);
    InjectorContract injectorContract = injectorContractService.injectorContract(actionId);
    if (!isEligibleForDeletion(injectorContract)) {
      throw new ElementNotFoundException("Only payload-based or orphaned actions can be deleted.");
    }
    this.injectorContractService.deleteInjectorContractById(actionId, tenantId);
  }

  /**
   * Bulk-deletes threat arsenal actions.
   *
   * <p>Resolves the target set from the search input using the same ids-to-process / ids-to-ignore
   * semantics as the mass-run flow: when {@code injector_contract_ids_to_process} is provided, only
   * those are considered; otherwise (select-all mode) every action matching the current filters is
   * considered, minus {@code injector_contract_ids_to_ignore}. Only eligible actions are actually
   * deleted (payload-based, and - for collector-sourced payloads - only when deprecated), mirroring
   * the per-row delete eligibility. Non-eligible actions are silently skipped.
   *
   * <p>Deliberately NOT transactional as a whole: the eligibility is resolved in a short read
   * transaction, then the actions are deleted in small independent chunks through {@link
   * BulkDeleteExecutor}, which also tracks the deletion as a massive operation (header progress
   * indicator) and suppresses the per-entity stream events.
   *
   * <p>The whole deletion happens in one tenant, the one the request writes to: the tenant of the
   * route, or the single tenant the selector names. A scope naming several tenants, or none, cannot
   * designate it and the request is refused (400) before anything is read. Acting in one tenant is
   * what bounds a selection: an item id is not a tenant boundary, since injectors_contracts keys
   * its rows on (id, tenant_id) and two tenants onboarded from the same source hold two rows under
   * the same id, so a selection replayed in a second tenant would delete namesake rows the caller
   * never selected.
   *
   * <p>The eligibility and the deletion are both read in that tenant: every read and chunk
   * transaction carries its scope for the injectors and payloads that
   * InjectorContract#getInjectorType()/getPayload() resolve through. The delete right is checked
   * there too: the endpoint's access check reads the request context tenant, which is the default
   * one on the non-prefixed route, while the write tenant is the one the selector names.
   *
   * @param ctx the request scope, which the write tenant is resolved from
   * @param input the search + selection input
   * @return the ids that were actually deleted
   */
  public List<String> bulkDelete(TxCtx ctx, InjectorContractSearchPaginationInput input) {
    String tenantId = writeScopeResolver.tenantForWrite(ctx, null);
    User caller = userService.currentUser();
    return mayDeleteInTenant(caller, tenantId)
        ? bulkDeleteInTenant(tenantId, input)
        : List.<String>of();
  }

  /**
   * The decision the endpoint's access check takes, read in the write tenant: the permission
   * service reads the capabilities of the caller in the tenant it is given. The scope is passed for
   * the reads the check itself makes.
   */
  private boolean mayDeleteInTenant(User caller, String tenantId) {
    return permissionService.holdsInTenant(
        tenantId,
        caller,
        pinned ->
            permissionService.hasPermissionInTenant(
                TxCtx.forTenant(tenantId), pinned, "", ResourceType.THREAT_ARSENAL, Action.DELETE));
  }

  private List<String> bulkDeleteInTenant(
      String tenantId, InjectorContractSearchPaginationInput input) {
    TxCtx tenantScope = TxCtx.forTenant(tenantId);
    List<String> eligibleIds =
        bulkDeleteExecutor.resolveInTransaction(
            tenantScope, () -> resolveEligibleIds(tenantId, input));
    return bulkDeleteExecutor.deleteInChunks(
        tenantScope,
        "threat arsenal items",
        eligibleIds,
        chunk ->
            chunk.forEach(id -> injectorContractService.deleteInjectorContractById(id, tenantId)));
  }

  /**
   * Resolves the ids that will actually be deleted.
   *
   * <p>In select-all mode the eligibility is read from the paginated search output rather than by
   * loading every candidate: that scope can cover the whole arsenal (thousands of actions), and one
   * entity load per candidate - each pulling its eager collections - kept this resolution, and
   * therefore the start of the tracked massive operation, running for minutes before the first row
   * was deleted. The explicit-selection path stays entity-based: it is bounded by what the user
   * ticked on screen.
   */
  private List<String> resolveEligibleIds(
      String tenantId, InjectorContractSearchPaginationInput input) {
    return payloadUsageService.notInUse(resolveCandidateIds(input), tenantId);
  }

  private List<String> resolveCandidateIds(InjectorContractSearchPaginationInput input) {
    List<String> idsToProcess = input.getInjectorContractIdsToProcess();
    if (idsToProcess != null && !idsToProcess.isEmpty()) {
      return idsToProcess.stream().filter(this::isEligibleForDeletion).toList();
    }
    // Select-all mode: resolve the whole scope with a single statement rather than offset pages.
    // The caller's sort is typically updated_at, which concurrent edits and collector upserts keep
    // moving: a row shifting across an already-consumed offset boundary between two page queries
    // is silently skipped (it then survives the delete), and a row shifting the other way is
    // enumerated twice. One statement is one snapshot - nothing can move while it runs. The
    // outputs are flat search projections, so even a whole-arsenal scope stays cheap to hold.
    InjectorContractSearchPaginationInput pageInput = new InjectorContractSearchPaginationInput();
    BeanUtils.copyProperties(input, pageInput);
    pageInput.setPage(0);
    pageInput.setSize(MAX_PAGE_SIZE);
    Page<? extends InjectorContractBaseOutput> resultPage =
        searchInjectorContracts(InjectorContractService.OutputMode.THREAT_ARSENAL, pageInput);
    if (resultPage.hasNext()) {
      // More rows than one page: re-run once, sized to the full count. Rows appearing after this
      // query belong to the next operation, not to this snapshot.
      pageInput.setSize(Math.toIntExact(resultPage.getTotalElements()));
      resultPage =
          searchInjectorContracts(InjectorContractService.OutputMode.THREAT_ARSENAL, pageInput);
    }
    return resultPage.getContent().stream()
        .filter(ThreatArsenalAction.class::isInstance)
        .map(ThreatArsenalAction.class::cast)
        .filter(ThreatArsenalService::isEligibleForDeletion)
        .map(ThreatArsenalAction::getId)
        .toList();
  }

  private boolean isEligibleForDeletion(String actionId) {
    InjectorContract injectorContract;
    try {
      injectorContract = injectorContractService.injectorContract(actionId);
    } catch (ElementNotFoundException e) {
      return false;
    }
    return isEligibleForDeletion(injectorContract);
  }

  private boolean isEligibleForDeletion(InjectorContract injectorContract) {
    // Orphaned actions (their injector has been removed, so no injector type) can
    // always be purged - they are dead entries the user needs to clean up.
    if (injectorContract.getInjectorType() == null) {
      return true;
    }
    Payload payload = injectorContract.getPayload();
    if (payload == null) {
      return false;
    }
    // Collector-sourced payloads can only be deleted once deprecated.
    return !payload.isFromCollector() || payload.getStatus() == Payload.PAYLOAD_STATUS.DEPRECATED;
  }

  /** Same eligibility rule as above, decided from a search output instead of the entity. */
  private static boolean isEligibleForDeletion(ThreatArsenalAction action) {
    if (action.getInjectorType() == null) {
      return true;
    }
    PayloadSimple payload = action.getPayload();
    if (payload == null) {
      return false;
    }
    return payload.getCollectorType() == null
        || payload.getStatus() == Payload.PAYLOAD_STATUS.DEPRECATED;
  }
}
