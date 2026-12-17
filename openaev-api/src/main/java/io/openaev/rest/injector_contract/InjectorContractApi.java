package io.openaev.rest.injector_contract;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;
import static io.openaev.database.specification.InjectorContractSpecification.withLatestApprovedPayload;
import static io.openaev.database.specification.InjectorContractSpecification.withLatestInstalledPayload;
import static io.openaev.utils.ArchitectureFilterUtils.handleArchitectureFilter;
import static io.openaev.utils.pagination.PaginationUtils.buildPaginationCriteriaBuilder;
import static io.openaev.utils.pagination.SearchUtilsJpa.computeSearchJpa;

import io.openaev.aop.AccessControl;
import io.openaev.config.RequireTenantSelector;
import io.openaev.config.TenantWriteScopeResolver;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.ResourceType;
import io.openaev.database.raw.RawInjectorsContracts;
import io.openaev.rest.attack_pattern.AttackPatternInitializer;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.rest.injector_contract.form.InjectorContractAddInput;
import io.openaev.rest.injector_contract.form.InjectorContractUpdateInput;
import io.openaev.rest.injector_contract.form.InjectorContractUpdateMappingInput;
import io.openaev.rest.injector_contract.input.InjectorContractSearchPaginationInput;
import io.openaev.rest.injector_contract.output.InjectorContractAuthorCountOutput;
import io.openaev.rest.injector_contract.output.InjectorContractBaseOutput;
import io.openaev.rest.injector_contract.output.InjectorContractDomainCountOutput;
import io.openaev.rest.injector_contract.output.InjectorContractFacetCountsOutput;
import io.openaev.rest.injector_contract.output.InjectorContractFullOutput;
import io.openaev.rest.payload.contract_output_element.ContractOutputElementInitializer;
import io.openaev.service.threat_arsenal.ProvidingFilterSpecificationBuilder;
import io.openaev.utils.TxCtxScopeUtils;
import io.openaev.utils.pagination.SearchPaginationInput;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RequiredArgsConstructor
@RestController
public class InjectorContractApi extends RestBehavior {

  public static final String INJECTOR_CONTRACT_URL = "/api/injector_contracts";
  static final String TENANT_INJECTOR_CONTRACT_URL = TENANT_PREFIX + "/injector_contracts";

  private final InjectorContractService injectorContractService;
  private final TenantWriteScopeResolver writeScopeResolver;
  private final ProvidingFilterSpecificationBuilder providingFilterSpecificationBuilder;

  @GetMapping({INJECTOR_CONTRACT_URL, TENANT_INJECTOR_CONTRACT_URL})
  @Operation(
      summary = "List injector contracts with their attack patterns",
      description =
          "One row per contract id; with several tenants and no selector, patterns are merged.")
  @Transactional
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.INJECTOR_CONTRACT)
  // ctx is unused directly: TenantScopeTransactionAspect reads it to scope the transaction, which
  // the eager injectorLinks -> injector fetch behind this contract read needs (#7026-class gap).
  public Iterable<RawInjectorsContracts> injectContracts(TxCtx ctx) {
    return injectorContractService.getAllRawInjectContracts();
  }

  /**
   * Searches injector contracts with pagination and filtering.
   *
   * <p>When {@code input.includeFullDetails} is {@code true} (the default), the response contains
   * {@link InjectorContractFullOutput} entries; otherwise {@link InjectorContractBaseOutput}
   * entries are returned.
   *
   * @param input the search and pagination parameters
   * @return a paged list of injector contract outputs in the selected format
   */
  @Operation(summary = "Search injector contracts")
  @ApiResponse(
      responseCode = "200",
      content =
          @Content(
              schema =
                  @Schema(
                      oneOf = {
                        InjectorContractBaseOutput.class,
                        InjectorContractFullOutput.class,
                      })))
  @PostMapping({INJECTOR_CONTRACT_URL + "/search", TENANT_INJECTOR_CONTRACT_URL + "/search"})
  @Transactional
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.INJECTOR_CONTRACT)
  // ctx scopes the tuple query's explicit injector join (ctx.injectorJoin() in
  // InjectorContractService#mapFull), which resolves against the activated injectors table.
  public Page<? extends InjectorContractBaseOutput> injectorContracts(
      TxCtx ctx, @RequestBody @Valid final InjectorContractSearchPaginationInput input) {
    // injector_contract_providing is matched by the dedicated builder (payload output parsers, or
    // the outputs declared in the content of a contract without payload), never by the generic
    // equality over the whole content JSON, which no native contract can satisfy.
    ProvidingFilterSpecificationBuilder.ProvidingFilterContext providing =
        providingFilterSpecificationBuilder.extractProvidingFilter(handleArchitectureFilter(input));
    Specification<InjectorContract> searchSpecification =
        computeSearchJpa(providing.searchInput().getTextSearch());
    return buildPaginationCriteriaBuilder(
        (spec, specCount, pageable) ->
            this.injectorContractService.getSinglePage(
                providingFilterSpecificationBuilder.combine(
                    input.restrictToPickable(spec), providing, searchSpecification),
                providingFilterSpecificationBuilder.combine(
                    input.restrictToPickable(specCount), providing, searchSpecification),
                pageable,
                input.isIncludeFullDetails()
                    ? InjectorContractService.OutputMode.FULL
                    : InjectorContractService.OutputMode.BASE,
                input.getInjectorContractIdsToIgnore(),
                input.getInjectorContractIdsToProcess(),
                input.isGroupByPrimaryDomain(),
                versionScope(input)),
        providing.searchInput(),
        InjectorContract.class);
  }

  @PostMapping({
    INJECTOR_CONTRACT_URL + "/domain-counts",
    TENANT_INJECTOR_CONTRACT_URL + "/domain-counts"
  })
  @Transactional
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.INJECTOR_CONTRACT)
  public List<InjectorContractDomainCountOutput> getDomainCounts(
      TxCtx ctx, @RequestBody @Valid final InjectorContractSearchPaginationInput input) {
    SearchPaginationInput filtered = handleArchitectureFilter(input);
    return injectorContractService.getDomainCounts(filtered, pickerScope(input));
  }

  /**
   * Platform, kill-chain-phase and payload-status facet counts under the current filters, powering
   * the live count badges of the inject-contract picker sidebar (the domain and author facets have
   * their own endpoints).
   */
  @Operation(summary = "Platform, kill chain phase and status facet counts for the contract picker")
  @PostMapping({
    INJECTOR_CONTRACT_URL + "/facet-counts",
    TENANT_INJECTOR_CONTRACT_URL + "/facet-counts"
  })
  @Transactional
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.INJECTOR_CONTRACT)
  public InjectorContractFacetCountsOutput getFacetCounts(
      TxCtx ctx, @RequestBody @Valid final InjectorContractSearchPaginationInput input) {
    SearchPaginationInput filtered = handleArchitectureFilter(input);
    return new InjectorContractFacetCountsOutput(
        injectorContractService.getPlatformCounts(filtered, pickerScope(input)),
        injectorContractService.getKillChainPhaseCounts(filtered, pickerScope(input)),
        injectorContractService.getStatusCounts(filtered, pickerScope(input)));
  }

  /**
   * Author facet counts under the current filters, so the inject-contract picker sidebar can show
   * every author and grey out the zero-count ones (mirrors the Threat Arsenal author facet).
   */
  @Operation(summary = "Author facet counts for the inject contract picker")
  @PostMapping({
    INJECTOR_CONTRACT_URL + "/author-counts",
    TENANT_INJECTOR_CONTRACT_URL + "/author-counts"
  })
  @Transactional
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.INJECTOR_CONTRACT)
  public List<InjectorContractAuthorCountOutput> getAuthorCounts(
      TxCtx ctx, @RequestBody @Valid final InjectorContractSearchPaginationInput input) {
    SearchPaginationInput filtered = handleArchitectureFilter(input);
    return injectorContractService.getAuthorCounts(filtered, pickerScope(input));
  }

  /**
   * Retrieves a specific injector contract by ID.
   *
   * <p>A request with no tenant selector is resolved by {@code @RequireTenantSelector}: a caller of
   * a single tenant gets that tenant's row; a caller of several tenants that include the default
   * one gets the default tenant's row, also when it meant another one; a caller of several tenants
   * without the default one is refused with {@code TENANT_SELECTOR_REQUIRED}. Select the tenant
   * with {@code X-Tenant-Ids} or the tenant-prefixed route. A selector naming several tenants, or a
   * caller of no tenant, is refused with {@code TENANT_SINGLE_SCOPE_REQUIRED}.
   *
   * @param injectorContractId the contract ID or external ID
   * @return the injector contract
   */
  @GetMapping({
    INJECTOR_CONTRACT_URL + "/{injectorContractId}",
    TENANT_INJECTOR_CONTRACT_URL + "/{injectorContractId}"
  })
  @Transactional
  @AccessControl(
      resourceId = "#injectorContractId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.INJECTOR_CONTRACT)
  // ctx scopes the eager injectorLinks -> injector fetch triggered when the contract loads, and
  // needs a single tenant: a bare scope spanning several tenants that all hold the same built-in
  // contract id (#8485) makes the by-id-or-external-id lookup match more than one row and throw
  // instead of resolving one.
  public InjectorContract injectorContract(
      @RequireTenantSelector TxCtx ctx, @PathVariable String injectorContractId) {
    TxCtxScopeUtils.requireOneTenantOfScope(ctx);
    return hydrated(injectorContractService.injectorContract(injectorContractId));
  }

  /**
   * Creates a new custom injector contract.
   *
   * @param input the creation input with contract details
   * @return the created injector contract
   */
  @PostMapping({INJECTOR_CONTRACT_URL, TENANT_INJECTOR_CONTRACT_URL})
  @Transactional
  @AccessControl(actionPerformed = Action.CREATE, resourceType = ResourceType.INJECTOR_CONTRACT)
  public InjectorContract createInjectorContract(
      TxCtx ctx, @Valid @RequestBody InjectorContractAddInput input) {
    writeScopeResolver.tenantForWrite(ctx, null);
    return hydrated(injectorContractService.createNewInjectorContract(input));
  }

  /**
   * Updates an existing injector contract.
   *
   * <p>A request with no tenant selector is resolved by {@code @RequireTenantSelector}: a caller of
   * a single tenant gets that tenant's row; a caller of several tenants that include the default
   * one gets the default tenant's row, also when it meant another one; a caller of several tenants
   * without the default one is refused with {@code TENANT_SELECTOR_REQUIRED}. Select the tenant
   * with {@code X-Tenant-Ids} or the tenant-prefixed route. A selector naming several tenants, or a
   * caller of no tenant, is refused with {@code TENANT_SINGLE_SCOPE_REQUIRED}.
   *
   * @param injectorContractId the contract ID to update
   * @param input the update data
   * @return the updated injector contract
   */
  @PutMapping({
    INJECTOR_CONTRACT_URL + "/{injectorContractId}",
    TENANT_INJECTOR_CONTRACT_URL + "/{injectorContractId}"
  })
  @Transactional
  @AccessControl(
      resourceId = "#injectorContractId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.INJECTOR_CONTRACT)
  // ctx scopes the eager injectorLinks -> injector fetch triggered when the contract loads, and
  // needs a single tenant for the same reason as the GET above.
  public InjectorContract updateInjectorContract(
      @RequireTenantSelector TxCtx ctx,
      @PathVariable String injectorContractId,
      @Valid @RequestBody InjectorContractUpdateInput input) {
    TxCtxScopeUtils.requireOneTenantOfScope(ctx);
    return hydrated(injectorContractService.updateInjectorContract(injectorContractId, input));
  }

  /**
   * Updates the attack pattern tags and domains mappings for a contract.
   *
   * <p>A request with no tenant selector is resolved by {@code @RequireTenantSelector}: a caller of
   * a single tenant gets that tenant's row; a caller of several tenants that include the default
   * one gets the default tenant's row, also when it meant another one; a caller of several tenants
   * without the default one is refused with {@code TENANT_SELECTOR_REQUIRED}. Select the tenant
   * with {@code X-Tenant-Ids} or the tenant-prefixed route. A selector naming several tenants, or a
   * caller of no tenant, is refused with {@code TENANT_SINGLE_SCOPE_REQUIRED}.
   *
   * @param injectorContractId the contract ID to update
   * @param input the mapping update data
   * @return the updated injector contract
   */
  @PutMapping({
    INJECTOR_CONTRACT_URL + "/{injectorContractId}/mapping",
    TENANT_INJECTOR_CONTRACT_URL + "/{injectorContractId}/mapping"
  })
  @Transactional
  @AccessControl(
      resourceId = "#injectorContractId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.INJECTOR_CONTRACT)
  // ctx scopes the eager injectorLinks -> injector fetch triggered when the contract loads, and
  // needs a single tenant for the same reason as the GET above.
  public InjectorContract updateInjectorContractMapping(
      @RequireTenantSelector TxCtx ctx,
      @PathVariable String injectorContractId,
      @Valid @RequestBody InjectorContractUpdateMappingInput input) {
    TxCtxScopeUtils.requireOneTenantOfScope(ctx);
    return hydrated(
        injectorContractService.updateInjectorContractTTPDomainsAndTags(injectorContractId, input));
  }

  /**
   * Deletes a custom injector contract.
   *
   * <p>Only custom (user-created) contracts can be deleted.
   *
   * <p>A request with no tenant selector is resolved by {@code @RequireTenantSelector}: a caller of
   * a single tenant gets that tenant's row; a caller of several tenants that include the default
   * one gets the default tenant's row, also when it meant another one; a caller of several tenants
   * without the default one is refused with {@code TENANT_SELECTOR_REQUIRED}. Select the tenant
   * with {@code X-Tenant-Ids} or the tenant-prefixed route. A selector naming several tenants, or a
   * caller of no tenant, is refused with {@code TENANT_SINGLE_SCOPE_REQUIRED}.
   *
   * @param injectorContractId the contract ID to delete
   */
  @DeleteMapping({
    INJECTOR_CONTRACT_URL + "/{injectorContractId}",
    TENANT_INJECTOR_CONTRACT_URL + "/{injectorContractId}"
  })
  @Transactional
  @AccessControl(
      resourceId = "#injectorContractId",
      actionPerformed = Action.DELETE,
      resourceType = ResourceType.INJECTOR_CONTRACT)
  // ctx scopes the eager injectorLinks -> injector fetch triggered when the contract loads, and
  // needs a single tenant for the same reason as the GET above.
  public void deleteInjectorContract(
      @RequireTenantSelector TxCtx ctx, @PathVariable String injectorContractId) {
    TxCtxScopeUtils.requireOneTenantOfScope(ctx);
    this.injectorContractService.deleteInjectorContract(injectorContractId);
  }

  /**
   * See {@link AttackPatternInitializer} and {@link ContractOutputElementInitializer}: the
   * contract's attack patterns and the tags of its payload's output elements are serialized after
   * the scoped transaction closed, so they are hydrated here while the scope is set.
   */
  private InjectorContract hydrated(InjectorContract injectorContract) {
    AttackPatternInitializer.initializeFromContract(injectorContract);
    ContractOutputElementInitializer.initializeFromContract(injectorContract);
    return injectorContract;
  }

  /**
   * The version of each payload a search shows: a picker of approved actions offers each payload in
   * its latest approved version, so a payload whose latest version waits for approval is still
   * offered.
   */
  private static Specification<InjectorContract> versionScope(
      InjectorContractSearchPaginationInput input) {
    return input.isApprovedPayloadsOnly()
        ? withLatestApprovedPayload()
        : withLatestInstalledPayload();
  }

  /** Same scope as the picker list search, so every facet count equals what the list shows. */
  private static Specification<InjectorContract> pickerScope(
      InjectorContractSearchPaginationInput input) {
    return input.restrictToPickable(versionScope(input));
  }
}
