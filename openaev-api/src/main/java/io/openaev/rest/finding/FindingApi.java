package io.openaev.rest.finding;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;

import io.openaev.aop.AccessControl;
import io.openaev.aop.LogExecutionTime;
import io.openaev.config.RequireTenantSelector;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.ContractOutputType;
import io.openaev.database.model.Finding;
import io.openaev.database.model.ResourceType;
import io.openaev.database.raw.RawFindingSource;
import io.openaev.database.specification.FindingSpecification;
import io.openaev.rest.finding.form.ExternalFindingCloseInput;
import io.openaev.rest.finding.form.ExternalFindingIngestInput;
import io.openaev.rest.finding.form.ExternalFindingResult;
import io.openaev.rest.finding.form.FindingDeleteInput;
import io.openaev.rest.finding.form.FindingOutput;
import io.openaev.rest.finding.form.FindingOutputDeprecatedAttribute;
import io.openaev.rest.finding.form.FindingRetestInput;
import io.openaev.rest.finding.form.FindingRetestOutput;
import io.openaev.rest.finding.form.FindingSearchInput;
import io.openaev.rest.finding.form.FindingSimple;
import io.openaev.rest.finding.form.FindingSummaryOutput;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.rest.inject.service.InjectService;
import io.openaev.rest.vulnerability.service.VulnerabilityService;
import io.openaev.service.finding.FindingOccurrenceService;
import io.openaev.service.finding.FindingRetestService;
import io.openaev.utils.TxCtxScopeUtils;
import io.openaev.utils.mapper.FindingMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class FindingApi extends RestBehavior {

  public static final String FINDING_URI = "/api/findings";
  public static final String TENANT_FINDING_URI = TENANT_PREFIX + "/findings";

  private static final String DISTINCT_DEPRECATION =
      "Deprecated and ignored: a finding is already one row per type, value and location.";

  private final FindingService findingService;
  private final FindingMapper findingMapper;
  private final FindingOccurrenceService findingOccurrenceService;
  private final InjectService injectService;
  private final FindingRetestService findingRetestService;
  private final VulnerabilityService vulnerabilityService;

  // -- READ --

  /*
   * The output is built inside the transaction: its location reaches the v2-active assets table,
   * which Jackson can no longer read once the transaction has closed (#7856).
   * FindingLocationSinkTest pins it from a non-transactional test.
   */

  @GetMapping({FINDING_URI + "/{id}", TENANT_FINDING_URI + "/{id}"})
  @Transactional(readOnly = true)
  @AccessControl(
      resourceId = "#id",
      actionPerformed = Action.READ,
      resourceType = ResourceType.FINDING)
  public ResponseEntity<FindingOutput> finding(
      TxCtx ctx,
      @PathVariable @NotNull final String id,
      @Parameter(
              description =
                  "Deprecated attributes to fill: absent for all of them, empty for none.",
              array =
                  @ArraySchema(
                      schema = @Schema(implementation = FindingOutputDeprecatedAttribute.class)))
          @RequestParam(value = "included_attribute_values", required = false)
          final Set<String> includedAttributeValues) {
    Finding finding = this.findingService.finding(ctx, id);
    return ResponseEntity.ok(
        this.findingMapper.toFindingOutput(
            finding,
            this.findingOccurrenceService.countOccurrences(id),
            FindingOutputDeprecatedAttribute.fromJsonNames(includedAttributeValues)));
  }

  @GetMapping({FINDING_URI + "/{id}/summary", TENANT_FINDING_URI + "/{id}/summary"})
  @Transactional
  @AccessControl(
      resourceId = "#id",
      actionPerformed = Action.READ,
      resourceType = ResourceType.FINDING)
  @Operation(
      summary = "Get the summary of a finding",
      description = "Deprecated: read the finding and its occurrences instead.",
      deprecated = true)
  public ResponseEntity<FindingSummaryOutput> findingSummary(
      TxCtx ctx, @PathVariable @NotNull final String id) {
    Finding finding = this.findingService.finding(ctx, id);
    return ResponseEntity.ok(
        this.findingMapper.toFindingSummaryOutput(
            finding, this.findingOccurrenceService.countOccurrences(id)));
  }

  // -- SEARCH --

  @LogExecutionTime
  @PostMapping({FINDING_URI + "/search", TENANT_FINDING_URI + "/search"})
  @Transactional
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.FINDING)
  public Page<FindingSimple> findings(
      TxCtx ctx,
      @RequestBody @Valid final FindingSearchInput searchInput,
      @Parameter(deprecated = true, description = DISTINCT_DEPRECATION)
          @RequestParam(value = "distinct", required = false)
          final Boolean distinct) {
    return search(ctx, Specification.unrestricted(), searchInput);
  }

  @LogExecutionTime
  @PostMapping({
    FINDING_URI + "/injects/{injectId}/search",
    TENANT_FINDING_URI + "/injects/{injectId}/search"
  })
  @Transactional
  @AccessControl(
      resourceId = "#injectId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.INJECT)
  public Page<FindingSimple> findingsByInject(
      TxCtx ctx,
      @PathVariable @NotNull final String injectId,
      @RequestBody @Valid final FindingSearchInput searchInput,
      @Parameter(deprecated = true, description = DISTINCT_DEPRECATION)
          @RequestParam(value = "distinct", required = false)
          final Boolean distinct) {
    injectService.existsInScope(ctx, injectId);
    return search(ctx, FindingSpecification.findFindingsForInject(injectId), searchInput);
  }

  @LogExecutionTime
  @PostMapping({
    FINDING_URI + "/exercises/{simulationId}/search",
    TENANT_FINDING_URI + "/exercises/{simulationId}/search"
  })
  @Transactional
  @AccessControl(
      resourceId = "#simulationId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  public Page<FindingSimple> findingsBySimulation(
      TxCtx ctx,
      @PathVariable @NotNull final String simulationId,
      @RequestBody @Valid final FindingSearchInput searchInput,
      @Parameter(deprecated = true, description = DISTINCT_DEPRECATION)
          @RequestParam(value = "distinct", required = false)
          final Boolean distinct) {
    return search(ctx, FindingSpecification.findFindingsForSimulation(simulationId), searchInput);
  }

  @LogExecutionTime
  @PostMapping({
    FINDING_URI + "/scenarios/{scenarioId}/search",
    TENANT_FINDING_URI + "/scenarios/{scenarioId}/search"
  })
  @Transactional
  @AccessControl(
      resourceId = "#scenarioId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SCENARIO)
  public Page<FindingSimple> findingsByScenario(
      TxCtx ctx,
      @PathVariable @NotNull final String scenarioId,
      @RequestBody @Valid final FindingSearchInput searchInput,
      @Parameter(deprecated = true, description = DISTINCT_DEPRECATION)
          @RequestParam(value = "distinct", required = false)
          final Boolean distinct) {
    return search(ctx, FindingSpecification.findFindingsForScenario(scenarioId), searchInput);
  }

  @LogExecutionTime
  @PostMapping({
    FINDING_URI + "/endpoints/{endpointId}/search",
    TENANT_FINDING_URI + "/endpoints/{endpointId}/search"
  })
  @Transactional
  @AccessControl(
      resourceId = "#endpointId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.ASSET)
  public Page<FindingSimple> findingsByEndpoint(
      TxCtx ctx,
      @PathVariable @NotNull final String endpointId,
      @RequestBody @Valid final FindingSearchInput searchInput,
      @Parameter(deprecated = true, description = DISTINCT_DEPRECATION)
          @RequestParam(value = "distinct", required = false)
          final Boolean distinct) {
    return search(ctx, FindingSpecification.findFindingsForEndpoint(endpointId), searchInput);
  }

  private Page<FindingSimple> search(
      TxCtx ctx, Specification<Finding> scope, FindingSearchInput searchInput) {
    Page<Finding> page = this.findingService.searchFindings(scope, searchInput);
    Map<String, List<RawFindingSource>> sourcesMap =
        findingOccurrenceService.sourcesByFindingIds(
            page.getContent().stream().map(Finding::getId).toList());
    Map<String, Map<String, BigDecimal>> cvssScores =
        this.vulnerabilityService.cvssScoresByTenantAndCveId(
            TxCtxScopeUtils.tenantIdsFromHTTPCtx(ctx),
            page.getContent().stream()
                .filter(finding -> finding.getType() == ContractOutputType.CVE)
                .map(Finding::getValue)
                .toList());
    return this.findingMapper.toFindingSimplePage(
        page, searchInput.getIncludedAttributeValues(), sourcesMap, cvssScores);
  }

  // -- EXTERNAL SOURCES --

  /**
   * Records the findings an external source reports (XTM One distributing a scanner's findings): a
   * PASSIVE occurrence per finding, named by the source and its own key, on one finding per asset
   * and CVE, the asset matched or created from the scanner's identity keys. Idempotent on the
   * source and the key; the caller is the author.
   */
  @PostMapping(TENANT_FINDING_URI + "/external")
  @Transactional
  @AccessControl(actionPerformed = Action.WRITE, resourceType = ResourceType.FINDING)
  @Operation(summary = "Record findings an external source reports")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Findings recorded"),
    @ApiResponse(responseCode = "400", description = "Invalid input")
  })
  public List<ExternalFindingResult> ingestExternalFindings(
      TxCtx ctx, @Valid @RequestBody final ExternalFindingIngestInput input) {
    String tenantId = TxCtxScopeUtils.requireOneTenantOfScope(ctx);
    return this.findingService.recordExternalFindings(ctx, tenantId, input);
  }

  /**
   * Withdraws occurrences an external source reported: a finding left with no standing occurrence
   * is resolved.
   */
  @PostMapping(TENANT_FINDING_URI + "/external/close")
  @Transactional
  @AccessControl(actionPerformed = Action.WRITE, resourceType = ResourceType.FINDING)
  @Operation(summary = "Withdraw occurrences an external source reported")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Occurrences withdrawn"),
    @ApiResponse(responseCode = "400", description = "Invalid input")
  })
  public List<ExternalFindingResult> closeExternalFindings(
      TxCtx ctx, @Valid @RequestBody final ExternalFindingCloseInput input) {
    String tenantId = TxCtxScopeUtils.requireOneTenantOfScope(ctx);
    return this.findingService.closeExternalFindings(ctx, tenantId, input);
  }

  // -- LIFECYCLE --

  /**
   * Re-tests findings: queues a copy of the inject that last produced each of them, on the same
   * targets and under the same contract, and returns the queued inject per finding. When a copy
   * finishes, the finding stays OPEN if it was detected again, else it turns NOT_REPRODUCED. The
   * caller needs the launch right on each inject re-run, checked in the service.
   */
  @PostMapping({FINDING_URI + "/retest", TENANT_FINDING_URI + "/retest"})
  @Transactional
  @AccessControl(actionPerformed = Action.WRITE, resourceType = ResourceType.FINDING)
  public ResponseEntity<List<FindingRetestOutput>> retestFindings(
      TxCtx ctx, @Valid @RequestBody final FindingRetestInput input) {
    return ResponseEntity.ok(
        this.findingRetestService
            .retest(ctx, TxCtxScopeUtils.requireOneTenantOfScope(ctx), input.getFindingIds())
            .stream()
            .map(retest -> new FindingRetestOutput(retest.findingId(), retest.retestInjectId()))
            .toList());
  }

  // -- DELETE --

  /**
   * Deletes a finding and its occurrences. The injects, simulations, scenarios and assets it was
   * linked to are kept. 404 when the finding is not in the request's tenant scope.
   */
  @DeleteMapping(TENANT_FINDING_URI + "/{id}")
  @Transactional
  @AccessControl(
      resourceId = "#id",
      actionPerformed = Action.DELETE,
      resourceType = ResourceType.FINDING)
  @Operation(summary = "Delete a finding and its occurrences")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Finding and its occurrences deleted"),
    @ApiResponse(responseCode = "403", description = "No right to delete findings"),
    @ApiResponse(responseCode = "404", description = "Finding not found in the tenant")
  })
  public void deleteFinding(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @PathVariable @NotNull final String id) {
    this.findingService.deleteFinding(ctx, id);
  }

  /**
   * Deletes the findings of a list of ids, with their occurrences, and returns the ids deleted. An
   * id unknown or outside the request's tenant scope is skipped.
   */
  @LogExecutionTime
  @PostMapping(TENANT_FINDING_URI + "/delete")
  @Transactional
  @AccessControl(actionPerformed = Action.DELETE, resourceType = ResourceType.FINDING)
  @Operation(summary = "Delete several findings and their occurrences")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Ids of the findings deleted"),
    @ApiResponse(responseCode = "403", description = "No right to delete findings"),
    @ApiResponse(responseCode = "404", description = "Tenant not found")
  })
  public List<String> bulkDeleteFindings(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @Valid @RequestBody final FindingDeleteInput input) {
    return this.findingService.deleteFindings(ctx, input.getFindingIds());
  }
}
