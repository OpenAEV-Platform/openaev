package io.openaev.api.threat_arsenal;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;

import io.openaev.aop.AccessControl;
import io.openaev.api.asset.dto.SecurityPlatformSimpleOutput;
import io.openaev.api.threat_arsenal.dto.*;
import io.openaev.config.RequireTenantSelector;
import io.openaev.config.TenantWriteScopeResolver;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.ResourceType;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.injector_contract.InjectorContractService;
import io.openaev.rest.injector_contract.input.InjectorContractSearchPaginationInput;
import io.openaev.rest.injector_contract.output.InjectorContractAuthorCountOutput;
import io.openaev.rest.injector_contract.output.InjectorContractBaseOutput;
import io.openaev.rest.injector_contract.output.InjectorContractDomainCountOutput;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.schema.model.PropertySchemaDTO;
import io.openaev.service.PreviewFeatureService;
import io.openaev.service.threat_arsenal.RemediationService;
import io.openaev.service.threat_arsenal.ThreatArsenalService;
import io.openaev.utils.TxCtxScopeUtils;
import io.openaev.utils.mapper.SecurityPlatformMapper;
import io.openaev.utils.pagination.SearchPaginationInput;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RequiredArgsConstructor
@RestController
public class ThreatArsenalApi {
  public static final String THREAT_ARSENAL_URL = "/api/threat_arsenals";
  public static final String TENANT_THREAT_ARSENAL_URL = TENANT_PREFIX + "/threat_arsenals";
  public static final String PRIMITIVE_TYPES_URI = "/primitive-types";

  private final ThreatArsenalService threatArsenalService;
  private final RemediationService remediationService;
  private final PreviewFeatureService previewFeatureService;
  private final TenantWriteScopeResolver writeScopeResolver;

  // -- READ --

  /**
   * Retrieves a threat arsenal action by ID.
   *
   * <p>A request with no tenant selector is resolved by {@code @RequireTenantSelector}: a caller of
   * a single tenant gets that tenant's row; a caller of several tenants that include the default
   * one gets the default tenant's row, also when it meant another one; a caller of several tenants
   * without the default one is refused with {@code TENANT_SELECTOR_REQUIRED}. Select the tenant
   * with {@code X-Tenant-Ids} or the tenant-prefixed route. A selector naming several tenants, or a
   * caller of no tenant, is refused with {@code TENANT_SINGLE_SCOPE_REQUIRED}.
   *
   * @param actionId the action ID or external ID
   * @return the action
   */
  @GetMapping({THREAT_ARSENAL_URL + "/{actionId}", TENANT_THREAT_ARSENAL_URL + "/{actionId}"})
  @Transactional
  @AccessControl(
      resourceId = "#actionId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.THREAT_ARSENAL)
  // ctx needs a single tenant: the lookup resolves the action's injector contract by id or
  // external id, and a built-in contract id repeats across tenants (#8485), so a scope spanning
  // several of them makes that lookup match more than one row and throw instead of resolving one.
  public ThreatArsenalActionFullOutput threatArsenal(
      @RequireTenantSelector TxCtx ctx, @PathVariable String actionId) {
    TxCtxScopeUtils.requireOneTenantOfScope(ctx);
    return threatArsenalService.findById(actionId);
  }

  @Operation(
      summary = "Get the descriptors of every primitive type",
      description =
          "Returns, for each primitive type, the operators it supports and the format rules its"
              + " values must satisfy. Lets payload argument forms, the condition editor and the"
              + " scope page offer the right controls and validate values without restating any"
              + " backend rule.")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Primitive type descriptors retrieved")
  })
  @GetMapping({
    THREAT_ARSENAL_URL + PRIMITIVE_TYPES_URI,
    TENANT_THREAT_ARSENAL_URL + PRIMITIVE_TYPES_URI
  })
  // Static, tenant-independent, non-sensitive metadata: it describes the shape of a value, never
  // any tenant data. Gating it behind a resource permission would make the payload argument form,
  // the condition editor and the scope page depend on unrelated grants.
  @AccessControl(skipRBAC = true)
  @Transactional(readOnly = true)
  public List<PrimitiveTypeDescriptorOutput> primitiveTypeDescriptors(TxCtx ctx) {
    return PrimitiveTypeDescriptorMapper.toOutputs();
  }

  @Operation(summary = "Get filterable property schemas for threat arsenal")
  @PostMapping({THREAT_ARSENAL_URL + "/schemas", TENANT_THREAT_ARSENAL_URL + "/schemas"})
  @Transactional
  @AccessControl(skipRBAC = true)
  public List<PropertySchemaDTO> schemas(
      TxCtx ctx,
      @RequestParam final boolean filterableOnly,
      @RequestBody @Valid @NotNull List<String> filterNames)
      throws ClassNotFoundException {
    return threatArsenalService.getSchemas(filterableOnly, filterNames);
  }

  @PostMapping({
    THREAT_ARSENAL_URL + "/domain-counts",
    TENANT_THREAT_ARSENAL_URL + "/domain-counts"
  })
  @Transactional
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.THREAT_ARSENAL)
  public List<InjectorContractDomainCountOutput> getDomainCounts(
      TxCtx ctx, @RequestBody @Valid final SearchPaginationInput input) {
    return threatArsenalService.getDomainCounts(input);
  }

  @PostMapping({
    THREAT_ARSENAL_URL + "/author-counts",
    TENANT_THREAT_ARSENAL_URL + "/author-counts"
  })
  @Transactional
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.THREAT_ARSENAL)
  public List<InjectorContractAuthorCountOutput> getAuthorCounts(
      TxCtx ctx, @RequestBody @Valid final SearchPaginationInput input) {
    return threatArsenalService.getAuthorCounts(input);
  }

  @Operation(summary = "Platform and payload-status facet counts for the sidebar")
  @PostMapping({THREAT_ARSENAL_URL + "/facet-counts", TENANT_THREAT_ARSENAL_URL + "/facet-counts"})
  @Transactional
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.THREAT_ARSENAL)
  public ThreatArsenalFacetCountsOutput getFacetCounts(
      TxCtx ctx, @RequestBody @Valid final SearchPaginationInput input) {
    return threatArsenalService.getFacetCounts(input);
  }

  @Operation(summary = "Search threat arsenal")
  @ApiResponse(
      responseCode = "200",
      content =
          @Content(
              schema =
                  @Schema(
                      oneOf = {
                        ThreatArsenalAction.class,
                        ThreatArsenalActionWithContentOutput.class,
                      })))
  @PostMapping({THREAT_ARSENAL_URL + "/search", TENANT_THREAT_ARSENAL_URL + "/search"})
  @Transactional
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.THREAT_ARSENAL)
  public Page<? extends InjectorContractBaseOutput> threatArsenals(
      // Unused by the handler body; TenantScopeTransactionAspect reads it to set the tenant scope
      // for the transaction (the search projection joins the v2 tenant-scoped injectors table).
      TxCtx ctx, @RequestBody @Valid final InjectorContractSearchPaginationInput input) {
    InjectorContractService.OutputMode outputMode =
        input.isIncludeContentDetails()
            ? InjectorContractService.OutputMode.THREAT_ARSENAL_CONTENT
            : InjectorContractService.OutputMode.THREAT_ARSENAL;
    return this.threatArsenalService.searchInjectorContracts(outputMode, input);
  }

  @Operation(
      summary =
          "Search non-tabletop threat arsenal actions (excludes email, SMS, challenges, media pressure)")
  @PostMapping({
    THREAT_ARSENAL_URL + "/search/non-tabletop",
    TENANT_THREAT_ARSENAL_URL + "/search/non-tabletop"
  })
  @Transactional
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.THREAT_ARSENAL)
  public Page<? extends InjectorContractBaseOutput> threatArsenalsNonTabletop(
      // Unused by the handler body; TenantScopeTransactionAspect reads it to set the tenant scope
      // for the transaction (the search projection joins the v2 tenant-scoped injectors table).
      TxCtx ctx, @RequestBody @Valid final InjectorContractSearchPaginationInput input) {
    InjectorContractService.OutputMode outputMode =
        input.isIncludeContentDetails()
            ? InjectorContractService.OutputMode.THREAT_ARSENAL_CONTENT
            : InjectorContractService.OutputMode.THREAT_ARSENAL;
    return this.threatArsenalService.searchNonTabletopInjectorContracts(outputMode, input);
  }

  @GetMapping(TENANT_THREAT_ARSENAL_URL + "/{actionId}/security-platforms")
  @AccessControl(
      resourceId = "#actionId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.THREAT_ARSENAL)
  @Operation(summary = "Get the Security platforms used in a action remediation")
  @Transactional
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "The list of Security platforms used in a action remediation")
      })
  public List<SecurityPlatformSimpleOutput> securityPlatformsFromAction(
      TxCtx ctx, @PathVariable String actionId) {
    return SecurityPlatformMapper.toSimpleOutputs(
        threatArsenalService.getSecurityPlatformsForActionRemediation(actionId));
  }

  // -- CREATE --

  @PostMapping({THREAT_ARSENAL_URL, TENANT_THREAT_ARSENAL_URL})
  @Transactional
  @AccessControl(actionPerformed = Action.CREATE, resourceType = ResourceType.THREAT_ARSENAL)
  public ThreatArsenalAction createAction(
      TxCtx ctx, @Valid @RequestBody ThreatArsenalActionCreateInput input) {
    return threatArsenalService.create(ctx, input);
  }

  @PutMapping({THREAT_ARSENAL_URL + "/{actionId}", TENANT_THREAT_ARSENAL_URL + "/{actionId}"})
  @Transactional
  @AccessControl(
      resourceId = "#actionId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.THREAT_ARSENAL)
  public ThreatArsenalAction updateAction(
      @RequireTenantSelector TxCtx ctx,
      @NotBlank @PathVariable final String actionId,
      @Valid @RequestBody ThreatArsenalActionUpdateInput input) {
    writeScopeResolver.tenantForWrite(ctx, null);
    return threatArsenalService.update(actionId, input);
  }

  @PostMapping({
    THREAT_ARSENAL_URL + "/{actionId}/duplicate",
    TENANT_THREAT_ARSENAL_URL + "/{actionId}/duplicate"
  })
  @Transactional
  @AccessControl(
      resourceId = "#actionId",
      actionPerformed = Action.DUPLICATE,
      resourceType = ResourceType.THREAT_ARSENAL)
  public ThreatArsenalAction duplicateAction(
      TxCtx ctx, @NotBlank @PathVariable final String actionId) {
    writeScopeResolver.tenantForWrite(ctx, null);
    return threatArsenalService.duplicate(actionId);
  }

  @Operation(summary = "Delete the remediation of an action")
  @ApiResponses({
    @ApiResponse(responseCode = "204", description = "Remediation deleted, or there was none"),
    @ApiResponse(responseCode = "403", description = "Enterprise Edition license required"),
    @ApiResponse(
        responseCode = "404",
        description = "Remediation feature off, or the action is not in the tenant")
  })
  @DeleteMapping(TENANT_THREAT_ARSENAL_URL + "/{actionId}/remediation")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  @AccessControl(
      resourceId = "#actionId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.THREAT_ARSENAL,
      isEnterpriseEdition = true)
  public void deleteActionRemediation(
      @RequireTenantSelector TxCtx ctx,
      @PathVariable @NotBlank String tenantId,
      @PathVariable @NotBlank String actionId) {
    if (!previewFeatureService.isFeatureEnabled(PreviewFeature.MITIGATION_REMEDIATION)) {
      throw new ElementNotFoundException("Remediation is not available");
    }
    remediationService.deleteForAction(tenantId, actionId);
  }

  @DeleteMapping(TENANT_THREAT_ARSENAL_URL + "/{actionId}")
  @Transactional
  @AccessControl(
      resourceId = "#actionId",
      actionPerformed = Action.DELETE,
      resourceType = ResourceType.THREAT_ARSENAL)
  public void deleteAction(
      // Unused by the handler body; TenantScopeTransactionAspect reads it to set the tenant scope
      // for the transaction (isEligibleForDeletion resolves the v2 tenant-scoped injectors table).
      TxCtx ctx, @PathVariable String actionId) {
    threatArsenalService.delete(ctx, actionId);
  }

  @Operation(summary = "Bulk delete threat arsenal actions")
  @PostMapping({THREAT_ARSENAL_URL + "/bulk-delete", TENANT_THREAT_ARSENAL_URL + "/bulk-delete"})
  // SUPPORTS (not REQUIRED) on purpose: the service resolves the scope in a short read transaction
  // and deletes chunk by chunk (each chunk in its own transaction), tracked as a massive operation.
  @Transactional(propagation = Propagation.SUPPORTS)
  @AccessControl(actionPerformed = Action.DELETE, resourceType = ResourceType.THREAT_ARSENAL)
  public ThreatArsenalBulkDeleteOutput bulkDeleteActions(
      // TxCtx is still declared so the resolver injects the request scope; there is no real
      // transaction here to write the GUC into (SUPPORTS), so ThreatArsenalService#bulkDelete
      // resolves the write tenant from this scope and carries it into its own read/chunk
      // transactions. No @RequireTenantSelector: a scope that names several tenants must be
      // refused rather than silently narrowed to the default one, since the request deletes.
      TxCtx ctx, @RequestBody @Valid final InjectorContractSearchPaginationInput input) {
    return ThreatArsenalBulkDeleteOutput.of(threatArsenalService.bulkDelete(ctx, input));
  }
}
