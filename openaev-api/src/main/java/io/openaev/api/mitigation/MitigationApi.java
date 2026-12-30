package io.openaev.api.mitigation;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;

import io.openaev.aop.AccessControl;
import io.openaev.api.mitigation.dto.MitigationInput;
import io.openaev.api.mitigation.dto.MitigationOutput;
import io.openaev.api.mitigation.dto.MitigationUpsertInput;
import io.openaev.config.TenantWriteScopeResolver;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.AttackPattern;
import io.openaev.database.model.CollectorMitigation;
import io.openaev.database.model.ResourceType;
import io.openaev.rest.attack_pattern.response.AttackPatternOutput;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.rest.kill_chain_phase.service.KillChainPhaseService;
import io.openaev.service.mitigation.MitigationService;
import io.openaev.utils.pagination.SearchPaginationInput;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/**
 * The mitigations collectors import, which belong to the attack pattern taxonomy: their writes
 * require the capabilities of {@link ResourceType#ATTACK_PATTERN}. Every read and write is typed on
 * {@link CollectorMitigation}, so this API never sees nor changes an action or inject mitigation,
 * whose rights and Enterprise Edition check live in {@code io.openaev.api.mitigation}.
 */
@RestController
@RequiredArgsConstructor
@RequestMapping(MitigationApi.TENANT_MITIGATION_URI)
public class MitigationApi extends RestBehavior {

  public static final String TENANT_MITIGATION_URI = TENANT_PREFIX + "/mitigations";

  private final MitigationService mitigationService;
  private final TenantWriteScopeResolver writeScopeResolver;
  private final KillChainPhaseService killChainPhaseService;

  // -- READ --

  @Operation(summary = "List the mitigations imported by collectors")
  @ApiResponse(responseCode = "200", description = "Collector mitigations of the tenants in scope")
  @GetMapping
  @Transactional(readOnly = true)
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.ATTACK_PATTERN)
  // TxCtx is resolved from the request and applied by the transaction aspect; it scopes this read
  // to the caller's tenants. The handler does not use it directly.
  public List<MitigationOutput> mitigations(TxCtx ctx) {
    return mitigationService.collectorMitigations().stream()
        .map(MitigationMapper::toOutput)
        .toList();
  }

  @Operation(summary = "Search the mitigations imported by collectors")
  @ApiResponse(responseCode = "200", description = "A page of collector mitigations")
  @PostMapping("/search")
  @Transactional(readOnly = true)
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.ATTACK_PATTERN)
  // TxCtx scopes the search to the caller's tenants. The handler does not use it directly.
  public Page<MitigationOutput> mitigations(
      TxCtx ctx, @RequestBody @Valid final SearchPaginationInput searchPaginationInput) {
    return mitigationService
        .searchCollectorMitigations(searchPaginationInput)
        .map(MitigationMapper::toOutput);
  }

  @Operation(summary = "Get a collector mitigation")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "The mitigation"),
    @ApiResponse(responseCode = "404", description = "Mitigation not found")
  })
  @GetMapping("/{mitigationId}")
  @Transactional(readOnly = true)
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.ATTACK_PATTERN)
  // TxCtx scopes this read to the caller's tenants. The handler does not use it directly.
  public MitigationOutput mitigation(TxCtx ctx, @PathVariable String mitigationId) {
    return MitigationMapper.toOutput(mitigationService.collectorMitigation(mitigationId));
  }

  @Operation(summary = "List the attack patterns of a collector mitigation")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "The attack patterns it mitigates"),
    @ApiResponse(responseCode = "404", description = "Mitigation not found")
  })
  @GetMapping("/{mitigationId}/attack_patterns")
  @Transactional(readOnly = true)
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.ATTACK_PATTERN)
  // TxCtx scopes the parent lookup to the caller's tenants. The handler does not use it directly.
  public List<AttackPatternOutput> attackPatterns(TxCtx ctx, @PathVariable String mitigationId) {
    List<AttackPattern> attackPatterns =
        mitigationService.collectorMitigationAttackPatterns(mitigationId);
    Map<String, List<String>> phaseIds =
        killChainPhaseService.phaseIdsByAttackPatternId(
            attackPatterns.stream().map(AttackPattern::getId).toList());
    return attackPatterns.stream()
        .map(
            attackPattern ->
                AttackPatternOutput.from(
                    attackPattern, phaseIds.getOrDefault(attackPattern.getId(), List.of())))
        .toList();
  }

  // -- CREATE --

  @Operation(summary = "Create a collector mitigation")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Mitigation created"),
    @ApiResponse(responseCode = "400", description = "Invalid input"),
    @ApiResponse(responseCode = "404", description = "An attack pattern was not found"),
    @ApiResponse(responseCode = "409", description = "A mitigation has this external id")
  })
  @PostMapping
  @AccessControl(actionPerformed = Action.CREATE, resourceType = ResourceType.ATTACK_PATTERN)
  @Transactional(rollbackFor = Exception.class)
  public MitigationOutput createMitigation(TxCtx ctx, @Valid @RequestBody MitigationInput input) {
    String tenantId = writeScopeResolver.tenantForWrite(ctx, null);
    return MitigationMapper.toOutput(mitigationService.createForCollector(tenantId, input));
  }

  // -- UPDATE --

  @Operation(summary = "Update a collector mitigation")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Mitigation updated"),
    @ApiResponse(responseCode = "400", description = "Invalid input"),
    @ApiResponse(responseCode = "404", description = "Mitigation or attack pattern not found")
  })
  @PutMapping("/{mitigationId}")
  @Transactional
  @AccessControl(
      resourceId = "#mitigationId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.ATTACK_PATTERN)
  // TxCtx scopes the lookup and the update to the caller's tenants; a mitigation outside the scope
  // is not found, so a cross-tenant write cannot reach it. The handler does not use it directly.
  public MitigationOutput updateMitigation(
      TxCtx ctx,
      @NotBlank @PathVariable final String mitigationId,
      @Valid @RequestBody MitigationInput input) {
    return MitigationMapper.toOutput(mitigationService.updateForCollector(mitigationId, input));
  }

  // -- UPSERT --

  @Operation(summary = "Create or replace collector mitigations by external id")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "The mitigations written"),
    @ApiResponse(responseCode = "400", description = "Invalid input"),
    @ApiResponse(
        responseCode = "404",
        description = "An attack pattern was not found: nothing is saved")
  })
  @PostMapping("/upsert")
  @AccessControl(actionPerformed = Action.CREATE, resourceType = ResourceType.ATTACK_PATTERN)
  @Transactional(rollbackFor = Exception.class)
  public List<MitigationOutput> upsertMitigation(
      TxCtx ctx, @Valid @RequestBody MitigationUpsertInput input) {
    String tenantId = writeScopeResolver.tenantForWrite(ctx, null);
    return mitigationService.upsertForCollector(tenantId, input.mitigations()).stream()
        .map(MitigationMapper::toOutput)
        .toList();
  }

  // -- DELETE --

  @Operation(summary = "Delete a collector mitigation")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Mitigation deleted"),
    @ApiResponse(responseCode = "404", description = "Mitigation not found")
  })
  @DeleteMapping("/{mitigationId}")
  @Transactional
  @AccessControl(
      resourceId = "#mitigationId",
      actionPerformed = Action.DELETE,
      resourceType = ResourceType.ATTACK_PATTERN)
  // TxCtx scopes the delete to the caller's tenants; a delete outside the scope matches no row and
  // removes nothing. The handler does not use it directly.
  public void deleteMitigation(TxCtx ctx, @PathVariable String mitigationId) {
    mitigationService.deleteForCollector(mitigationId);
  }
}
