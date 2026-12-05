package io.openaev.rest.asset.endpoint;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;
import static io.openaev.helper.StreamHelper.fromIterable;

import io.openaev.aop.AccessControl;
import io.openaev.aop.LogExecutionTime;
import io.openaev.api.asset.AgentSessionLinkService;
import io.openaev.api.asset.AssetMarkingsService;
import io.openaev.api.asset.dto.AssetBulkUpdateInput;
import io.openaev.api.asset.dto.MarkedEndpointInput;
import io.openaev.config.RequireTenantSelector;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.Asset;
import io.openaev.database.model.AssetAgentJob;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.ResourceType;
import io.openaev.database.repository.AssetAgentJobRepository;
import io.openaev.database.repository.EndpointRepository;
import io.openaev.database.specification.AssetAgentJobSpecification;
import io.openaev.database.specification.EndpointSpecification;
import io.openaev.rest.asset.endpoint.form.*;
import io.openaev.rest.asset.form.AssetBulkProcessingInput;
import io.openaev.rest.atomic_testing.form.InjectResultOutput;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.rest.inject.service.InjectStatusService;
import io.openaev.service.AssetGroupService;
import io.openaev.service.AssetService;
import io.openaev.service.EndpointService;
import io.openaev.service.InjectSearchService;
import io.openaev.utils.FilterUtilsJpa;
import io.openaev.utils.HttpReqRespUtils;
import io.openaev.utils.InputFilterOptions;
import io.openaev.utils.mapper.AssetGroupMapper;
import io.openaev.utils.mapper.EndpointMapper;
import io.openaev.utils.pagination.SearchPaginationInput;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.io.IOException;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RequiredArgsConstructor
@RestController
@Slf4j
public class EndpointApi extends RestBehavior {

  public static final String ENDPOINT_URI = "/api/endpoints";
  public static final String TENANT_ENDPOINT_URI = TENANT_PREFIX + "/endpoints";
  public static final String ASSET_URI = "/api/assets";
  public static final String TENANT_ASSET_URI = TENANT_PREFIX + "/assets";

  private final EndpointService endpointService;
  private final AssetMarkingsService assetMarkingsService;
  private final AssetService assetService;
  private final AssetGroupService assetGroupService;
  private final InjectSearchService injectSearchService;
  private final InjectStatusService injectStatusService;
  private final EndpointRepository endpointRepository;
  private final AssetAgentJobRepository assetAgentJobRepository;
  private final io.openaev.config.TenantWriteScopeResolver writeScopeResolver;
  private final AgentSessionLinkService agentSessionLinkService;

  private final EndpointMapper endpointMapper;
  private final AssetGroupMapper assetGroupMapper;

  /**
   * Complete an overview output with the asset groups the asset belongs to (static or dynamic
   * membership), so the asset detail page can show its group memberships.
   */
  private EndpointOverviewOutput withAssetGroups(EndpointOverviewOutput output, Asset asset) {
    output.setAssetGroups(
        this.assetGroupService.assetGroupsOfAsset(asset).stream()
            .map(assetGroupMapper::toAssetGroupSimple)
            .toList());
    return output;
  }

  @PostMapping({ENDPOINT_URI + "/agentless", TENANT_ENDPOINT_URI + "/agentless"})
  @AccessControl(actionPerformed = Action.CREATE, resourceType = ResourceType.ASSET)
  @Transactional(rollbackFor = Exception.class)
  // ctx is unused directly: the aspect reads it to scope this transaction against the v2-active
  // executors table (the created endpoint's agents eager-load their executor).
  public Endpoint createEndpoint(TxCtx ctx, @Valid @RequestBody final MarkedEndpointInput input) {
    // Resolve the single tenant this write belongs to, and refuse an unscoped or ambiguous
    // request with a 400. Same resolution as /register below.
    String tenantId = writeScopeResolver.tenantForWrite(ctx, null);
    Endpoint endpoint = endpointService.buildEndpoint(input, tenantId);
    assetMarkingsService.markAsset(tenantId, endpoint, input.getMarkingIds());
    return endpointService.createEndpoint(endpoint, tenantId);
  }

  @PostMapping({ENDPOINT_URI + "/agentless/upsert", TENANT_ENDPOINT_URI + "/agentless/upsert"})
  @AccessControl(actionPerformed = Action.CREATE, resourceType = ResourceType.ASSET)
  @Transactional(rollbackFor = Exception.class)
  // ctx is unused directly: the aspect reads it to scope this transaction against the v2-active
  // executors table (the upserted endpoint's agents eager-load their executor).
  public Endpoint upsertAgentLessEndpoint(
      TxCtx ctx, @Valid @RequestBody final EndpointInput input) {
    String tenantId = writeScopeResolver.tenantForWrite(ctx, null);
    return this.endpointService.upsertEndpoint(input, tenantId);
  }

  @PostMapping({ENDPOINT_URI + "/register", TENANT_ENDPOINT_URI + "/register"})
  @AccessControl(actionPerformed = Action.CREATE, resourceType = ResourceType.AGENT)
  @Transactional(rollbackFor = Exception.class)
  public Endpoint upsertEndpoint(TxCtx ctx, @Valid @RequestBody final EndpointRegisterInput input)
      throws IOException {
    input.setSeenIp(HttpReqRespUtils.getClientIpAddressIfServletRequestExist());
    String tenantId = writeScopeResolver.tenantForWrite(ctx, null);
    Endpoint endpoint = this.endpointService.register(input, tenantId);
    // The account the agent runs as has a session on the endpoint (#9725).
    agentSessionLinkService.recordSession(
        endpoint, input.getExecutedByUser(), java.time.Instant.now());
    return endpoint;
  }

  @LogExecutionTime
  @PostMapping({ENDPOINT_URI + "/jobs", TENANT_ENDPOINT_URI + "/jobs"})
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.JOB)
  @Transactional(rollbackFor = Exception.class)
  // ctx is unused directly: the aspect reads it to scope this transaction against the v2-active
  // executors table (job resolution loads the endpoint's agents, which eager-load their executor).
  public List<AssetAgentJob> getEndpointJobs(
      TxCtx ctx, @RequestBody final EndpointRegisterInput input) {
    return this.endpointService.getEndpointJobs(input);
  }

  // Deprecated but kept open to ResourceType.JOB (not ASSET) so old agents relying on this API to
  // fetch their jobs can still upgrade: ASSET would let any asset-management user (ACCESS_ASSETS)
  // leak jobs/tokens for any endpoint, whereas JOB is only granted via AGENT_RUNTIME_ACCESS.
  @Deprecated(since = "1.11.0")
  @LogExecutionTime
  @GetMapping({
    ENDPOINT_URI + "/jobs/{endpointExternalReference}",
    TENANT_ENDPOINT_URI + "/jobs/{endpointExternalReference}"
  })
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.JOB)
  @Transactional(rollbackFor = Exception.class)
  public List<AssetAgentJob> getEndpointJobs(
      TxCtx ctx, @PathVariable @NotBlank final String endpointExternalReference) {
    return this.assetAgentJobRepository.findAll(
        AssetAgentJobSpecification.forEndpoint(endpointExternalReference));
  }

  @DeleteMapping({
    ENDPOINT_URI + "/jobs/{assetAgentJobId}",
    TENANT_ENDPOINT_URI + "/jobs/{assetAgentJobId}"
  })
  @AccessControl(actionPerformed = Action.WRITE, resourceType = ResourceType.JOB)
  @Transactional(rollbackFor = Exception.class)
  // ctx is unused directly: the aspect reads it to scope this transaction against asset_agent_jobs,
  // which is v2-active; the inspector validates that the row this DELETE touches is in scope.
  public void cleanupAssetAgentJob(
      TxCtx ctx, @PathVariable @NotBlank final String assetAgentJobId) {
    this.assetAgentJobRepository
        .findById(assetAgentJobId)
        .ifPresent(
            assetAgentJob -> {
              this.injectStatusService.addJobRetrievalTraces(assetAgentJob);
              this.assetAgentJobRepository.deleteById(assetAgentJobId);
            });
  }

  @Deprecated(since = "1.11.0")
  @PostMapping({
    ENDPOINT_URI + "/jobs/{assetAgentJobId}",
    TENANT_ENDPOINT_URI + "/jobs/{assetAgentJobId}"
  })
  @AccessControl(actionPerformed = Action.WRITE, resourceType = ResourceType.JOB)
  @Transactional(rollbackFor = Exception.class)
  // ctx is unused directly: the aspect reads it to scope this transaction against asset_agent_jobs,
  // which is v2-active; the inspector validates that the row this DELETE touches is in scope.
  public void cleanupAssetAgentJobDepreacted(
      TxCtx ctx, @PathVariable @NotBlank final String assetAgentJobId) {
    this.assetAgentJobRepository.deleteById(assetAgentJobId);
  }

  @LogExecutionTime
  @Transactional
  @GetMapping({ENDPOINT_URI, TENANT_ENDPOINT_URI})
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.ASSET)
  // ctx is unused directly: the aspect reads it to scope this transaction against the v2-active
  // executors table (each endpoint's agents eager-load their executor).
  public List<EndpointOutput> endpoints(TxCtx ctx) {
    return this.endpointService
        .endpoints(EndpointSpecification.findEndpointsForInjectionOrAgentlessEndpoints())
        .stream()
        .map(endpointMapper::toEndpointOutput)
        .toList();
  }

  @LogExecutionTime
  @Transactional
  @GetMapping({ENDPOINT_URI + "/{endpointId}", TENANT_ENDPOINT_URI + "/{endpointId}"})
  @AccessControl(
      resourceId = "#endpointId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.ASSET)
  // ctx names the tenants the endpoint is read in, and the aspect scopes this transaction with it
  // (the endpoint's agents eager-load their executor, a v2-active table). With no selector, a
  // caller
  // of several tenants reads in the default tenant, whose rights the access check reads.
  public EndpointOverviewOutput endpoint(
      @RequireTenantSelector TxCtx ctx, @PathVariable @NotBlank final String endpointId) {
    Endpoint endpoint = this.endpointService.endpointInScope(ctx, endpointId);
    return withAssetGroups(endpointMapper.toEndpointOverviewOutput(endpoint), endpoint);
  }

  @LogExecutionTime
  @PostMapping({ENDPOINT_URI + "/search", TENANT_ENDPOINT_URI + "/search"})
  @Transactional
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.ASSET)
  // ctx is unused directly: the aspect reads it to scope this transaction against the v2-active
  // executors table (each endpoint's agents eager-load their executor).
  public Page<EndpointOutput> endpoints(
      TxCtx ctx, @RequestBody @Valid SearchPaginationInput searchPaginationInput) {
    Page<Endpoint> endpointPage = endpointService.searchEndpoints(searchPaginationInput);
    // Convert the Page of Endpoint to a Page of EndpointOutput
    List<EndpointOutput> endpointOutputs =
        endpointPage.getContent().stream().map(endpointMapper::toEndpointOutput).toList();
    return new PageImpl<>(
        endpointOutputs, endpointPage.getPageable(), endpointPage.getTotalElements());
  }

  /**
   * Unified asset inventory: paginated search over EVERY asset type (endpoints, AI targets,
   * identities, cloud / web / network / generic assets). Endpoints keep their agents/platform in
   * the output; other asset types list with those fields empty. Filters/sorts must reference base
   * {@link Asset} attributes (endpoint-only facets such as platform/arch cannot resolve here).
   */
  @LogExecutionTime
  @PostMapping({ASSET_URI + "/search", TENANT_ASSET_URI + "/search"})
  @Transactional
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.ASSET)
  // ctx is unused directly: the aspect reads it to scope this transaction against the v2-active
  // executors table (endpoint-type assets' agents eager-load their executor - without this, the
  // executors LEFT JOIN's can_access_tenant() always denies, so every agent shows "Unknown").
  public Page<EndpointOutput> assets(
      TxCtx ctx, @RequestBody @Valid SearchPaginationInput searchPaginationInput) {
    Page<Asset> assetPage = assetService.searchAssets(searchPaginationInput);
    List<EndpointOutput> assetOutputs =
        assetPage.getContent().stream().map(endpointMapper::toAssetOutput).toList();
    return new PageImpl<>(assetOutputs, assetPage.getPageable(), assetPage.getTotalElements());
  }

  @LogExecutionTime
  @PostMapping({ENDPOINT_URI + "/find", TENANT_ENDPOINT_URI + "/find"})
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.ASSET)
  @Transactional(readOnly = true)
  // ctx is unused directly: the aspect reads it to scope this transaction against the v2-active
  // executors table (each endpoint's agents eager-load their executor).
  public List<EndpointOutput> findEndpoints(
      TxCtx ctx, @RequestBody @Valid @NotNull final List<String> endpointIds) {
    return this.endpointService.endpoints(endpointIds).stream()
        .map(endpointMapper::toEndpointOutput)
        .toList();
  }

  @PutMapping({ENDPOINT_URI + "/{endpointId}", TENANT_ENDPOINT_URI + "/{endpointId}"})
  @AccessControl(
      resourceId = "#endpointId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.ASSET)
  @Transactional(rollbackFor = Exception.class)
  // ctx names the tenants the endpoint is read in, and the aspect scopes this transaction with it
  // (the endpoint's agents eager-load their executor, a v2-active table). With no selector, a
  // caller
  // of several tenants reads in the default tenant, whose rights the access check reads.
  public EndpointOverviewOutput updateEndpoint(
      @RequireTenantSelector TxCtx ctx,
      @PathVariable @NotBlank final String endpointId,
      @Valid @RequestBody final MarkedEndpointInput input) {
    Endpoint endpoint = endpointService.buildUpdatedEndpoint(ctx, endpointId, input);
    assetMarkingsService.markAsset(endpoint.getTenant().getId(), endpoint, input.getMarkingIds());
    endpoint = endpointService.updateEndpoint(endpoint);
    return withAssetGroups(endpointMapper.toEndpointOverviewOutput(endpoint), endpoint);
  }

  @DeleteMapping({ENDPOINT_URI + "/{endpointId}", TENANT_ENDPOINT_URI + "/{endpointId}"})
  @AccessControl(
      resourceId = "#endpointId",
      actionPerformed = Action.DELETE,
      resourceType = ResourceType.ASSET)
  @Transactional(rollbackFor = Exception.class)
  // ctx is unused directly: the aspect reads it to scope this transaction against the v2-active
  // executors table (deletion loads the endpoint's agents, which eager-load their executor).
  public void deleteEndpoint(TxCtx ctx, @PathVariable @NotBlank final String endpointId) {
    this.endpointService.deleteEndpoint(endpointId);
  }

  /**
   * Generic asset overview for the unified asset detail page: returns any asset type (endpoint, AI
   * target or any other category). Endpoints keep their full representation; other types expose
   * their category-relevant fields (AI targets include their connection metadata, token excluded).
   */
  @Transactional
  @GetMapping({ASSET_URI + "/{assetId}", TENANT_ASSET_URI + "/{assetId}"})
  @AccessControl(
      resourceId = "#assetId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.ASSET)
  // ctx is unused directly: the aspect reads it to scope this transaction against the v2-active
  // executors table (an endpoint-type asset's agents eager-load their executor).
  public EndpointOverviewOutput asset(TxCtx ctx, @PathVariable @NotBlank final String assetId) {
    Asset asset = assetService.asset(assetId);
    return withAssetGroups(endpointMapper.toAssetOverviewOutput(asset), asset);
  }

  /**
   * "Injects played" for the asset detail page: every inject (atomic testing or simulation inject)
   * that concerns this asset, whether it was targeted directly, through an asset group (static or
   * dynamic) or evidenced by the expectations persisted at execution time. This matches the scope
   * of the asset posture score, unlike the plain atomic-testing search which only sees direct
   * targeting of standalone injects.
   */
  @LogExecutionTime
  @PostMapping({
    ASSET_URI + "/{assetId}/injects/search",
    TENANT_ASSET_URI + "/{assetId}/injects/search"
  })
  @AccessControl(
      resourceId = "#assetId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.ASSET)
  @Transactional(readOnly = true)
  // The aspect also reads ctx to scope this transaction against the v2-active injectors/executors
  // tables (inject results resolve their injector and, through agents, their executor).
  public Page<InjectResultOutput> searchInjectsForAsset(
      TxCtx ctx,
      @PathVariable @NotBlank final String assetId,
      @RequestBody @Valid final SearchPaginationInput searchPaginationInput) {
    return injectSearchService.getPageOfInjectResultsForAsset(ctx, assetId, searchPaginationInput);
  }

  /**
   * Generic asset deletion for the unified inventory: deletes any asset type (endpoint, AI target
   * or any other category) by id. Security platforms are rejected (managed in their own area).
   */
  @DeleteMapping({ASSET_URI + "/{assetId}", TENANT_ASSET_URI + "/{assetId}"})
  @AccessControl(
      resourceId = "#assetId",
      actionPerformed = Action.DELETE,
      resourceType = ResourceType.ASSET)
  @Transactional(rollbackFor = Exception.class)
  // ctx is unused directly: the aspect reads it to scope this transaction against the v2-active
  // executors table (deletion loads an endpoint-type asset's agents, which eager-load their
  // executor).
  public void deleteAsset(TxCtx ctx, @PathVariable @NotBlank final String assetId) {
    this.assetService.deleteAsset(assetId);
  }

  /**
   * Bulk deletion for the unified asset inventory: deletes assets of any category from an explicit
   * id list or from a search input (select-all with optional exclusions). Security platforms are
   * always excluded from the scope.
   */
  @LogExecutionTime
  @DeleteMapping({ASSET_URI, TENANT_ASSET_URI})
  @AccessControl(actionPerformed = Action.DELETE, resourceType = ResourceType.ASSET)
  // SUPPORTS (not REQUIRED) on purpose: the service deletes in small independent transactions
  // (chunked, with deadlock retry) - a request-wide transaction would defeat that.
  @Transactional(propagation = Propagation.SUPPORTS)
  public List<String> bulkDeleteAssets(
      TxCtx ctx, @RequestBody @Valid final AssetBulkProcessingInput input) {
    return this.assetService.bulkDeleteAssets(ctx, input);
  }

  /**
   * Bulk update of the classification (category, subcategory, URL, criticality) and tag addition of
   * assets, by explicit ids or by the inventory filter (same selection model as the bulk delete).
   * Returns the ids of the updated assets.
   */
  @LogExecutionTime
  @PutMapping({ASSET_URI + "/bulk", TENANT_ASSET_URI + "/bulk"})
  @AccessControl(actionPerformed = Action.WRITE, resourceType = ResourceType.ASSET)
  // SUPPORTS (not REQUIRED) on purpose: the service writes in small independent transactions.
  @Transactional(propagation = Propagation.SUPPORTS)
  public List<String> bulkUpdateAssets(
      TxCtx ctx, @RequestBody @Valid final AssetBulkUpdateInput input) {
    return this.assetService.bulkUpdateAssets(
        ctx, writeScopeResolver.tenantForWrite(ctx, null), input);
  }

  @GetMapping({ENDPOINT_URI + "/resolve", TENANT_ENDPOINT_URI + "/resolve"})
  // DNS resolution is network I/O and touches no DB. The endpoint @Transactional rule still
  // requires the annotation, so NOT_SUPPORTED keeps it while suspending any DB transaction.
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.ASSET)
  public List<String> resolveHostname(TxCtx ctx, @RequestParam @NotBlank final String hostname) {
    return this.endpointService.resolveHostnameToIps(hostname);
  }

  // -- OPTION --

  @GetMapping({ENDPOINT_URI + "/options", TENANT_ENDPOINT_URI + "/options"})
  @Transactional
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.ASSET)
  public List<FilterUtilsJpa.Option> optionsByName(
      TxCtx ctx,
      @RequestParam(required = false) final String searchText,
      @RequestParam(required = false) final String sourceId,
      @RequestParam(required = false) final String inputFilterOption) {
    List<FilterUtilsJpa.Option> options = List.of();
    InputFilterOptions injectFilterOptionEnum;
    try {
      injectFilterOptionEnum = InputFilterOptions.valueOf(inputFilterOption);
    } catch (Exception e) {
      if (StringUtils.isEmpty(inputFilterOption)) {
        log.warn("InputFilterOption is null, fall back to backwards compatible case");
        if (StringUtils.isNotEmpty(sourceId)) {
          injectFilterOptionEnum = InputFilterOptions.SIMULATION_OR_SCENARIO;
        } else {
          injectFilterOptionEnum = InputFilterOptions.ATOMIC_TESTING;
        }
      } else {
        throw new BadRequestException(
            String.format("Invalid input filter option %s", inputFilterOption));
      }
    }

    switch (injectFilterOptionEnum) {
      case ALL_INJECTS:
        {
          options =
              endpointRepository.findAllEndpointsForAtomicTestingsSimulationsAndScenarios().stream()
                  .map(i -> new FilterUtilsJpa.Option(i.getId(), i.getName()))
                  .toList();
          break;
        }
      case SIMULATION_OR_SCENARIO:
        {
          if (StringUtils.isEmpty(sourceId)) {
            throw new BadRequestException("Missing simulation or scenario id");
          }
          // fall through intentional
        }
      case ATOMIC_TESTING:
        {
          options =
              endpointRepository
                  .findAllBySimulationOrScenarioIdAndName(
                      StringUtils.trimToNull(sourceId), StringUtils.trimToNull(searchText))
                  .stream()
                  .map(i -> new FilterUtilsJpa.Option(i.getId(), i.getName()))
                  .toList();
          break;
        }
    }
    return options;
  }

  @LogExecutionTime
  @Transactional
  @GetMapping({ENDPOINT_URI + "/findings/options", TENANT_ENDPOINT_URI + "/findings/options"})
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.ASSET)
  public List<FilterUtilsJpa.Option> optionsByNameLinkedToFindings(
      TxCtx ctx,
      @RequestParam(required = false) final String searchText,
      @RequestParam(required = false) final String sourceId) {
    return endpointService.getOptionsByNameLinkedToFindings(
        searchText, sourceId, PageRequest.of(0, 50));
  }

  @PostMapping({ENDPOINT_URI + "/options", TENANT_ENDPOINT_URI + "/options"})
  @Transactional
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.ASSET)
  public List<FilterUtilsJpa.Option> optionsById(TxCtx ctx, @RequestBody final List<String> ids) {
    return fromIterable(this.endpointRepository.findAllById(ids)).stream()
        .map(i -> new FilterUtilsJpa.Option(i.getId(), i.getName()))
        .toList();
  }
}
