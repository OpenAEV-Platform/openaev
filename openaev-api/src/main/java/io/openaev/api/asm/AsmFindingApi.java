package io.openaev.api.asm;

import static io.openaev.api.asset.AssetOptionsApi.TENANT_ASSET_URI;
import static io.openaev.rest.finding.FindingApi.TENANT_FINDING_URI;

import io.openaev.aop.AccessControl;
import io.openaev.api.asm.dto.AsmFindingOutput;
import io.openaev.asm.AsmFindingService;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.ResourceType;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.utils.pagination.SearchPaginationInput;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@Tag(name = "ASM findings", description = "Findings reported by Attack Surface Management sources.")
public class AsmFindingApi extends RestBehavior {

  private final AsmFindingService asmFindingService;

  // -- SEARCH --

  @PostMapping(TENANT_ASSET_URI + "/{assetId}/asm-findings/search")
  @Transactional(readOnly = true)
  @AccessControl(
      resourceId = "#assetId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.ASSET)
  @Operation(summary = "Search the ASM findings of an asset")
  @ApiResponse(responseCode = "200", description = "A page of the ASM findings of the asset")
  public Page<AsmFindingOutput> searchAsmFindingsByAsset(
      TxCtx ctx,
      @PathVariable @NotBlank final String assetId,
      @RequestBody @Valid final SearchPaginationInput searchPaginationInput) {
    return asmFindingService
        .searchByAsset(assetId, searchPaginationInput)
        .map(AsmFindingMapper::toOutput);
  }

  @PostMapping(TENANT_FINDING_URI + "/{findingId}/asm-findings/search")
  @Transactional(readOnly = true)
  @AccessControl(
      resourceId = "#findingId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.FINDING)
  @Operation(summary = "Search the ASM findings a finding validated")
  @ApiResponse(responseCode = "200", description = "A page of the ASM findings linked to it")
  public Page<AsmFindingOutput> searchAsmFindingsByFinding(
      TxCtx ctx,
      @PathVariable @NotBlank final String findingId,
      @RequestBody @Valid final SearchPaginationInput searchPaginationInput) {
    return asmFindingService
        .searchByFinding(findingId, searchPaginationInput)
        .map(AsmFindingMapper::toOutput);
  }
}
