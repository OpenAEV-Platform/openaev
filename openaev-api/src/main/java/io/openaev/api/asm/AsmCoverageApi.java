package io.openaev.api.asm;

import static io.openaev.api.asset.AssetOptionsApi.TENANT_ASSET_URI;

import io.openaev.aop.AccessControl;
import io.openaev.api.asm.dto.AsmCoverageRequestOutput;
import io.openaev.api.asm.dto.AsmCoverageResultMapper;
import io.openaev.asm.AsmCoverageService;
import io.openaev.config.TenantWriteScopeResolver;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.ResourceType;
import io.openaev.rest.helper.RestBehavior;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@Tag(name = "ASM findings coverage", description = "Coverage for ASM findings")
public class AsmCoverageApi extends RestBehavior {
  private final AsmCoverageService asmCoverageService;
  private final TenantWriteScopeResolver writeScopeResolver;

  @PostMapping(TENANT_ASSET_URI + "/{assetId}/asm-findings/cover")
  @Transactional(readOnly = true)
  @AccessControl(
      resourceId = "#assetId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SCENARIO)
  @Operation(summary = "Cover ASM findings for a single asset")
  @ApiResponse(responseCode = "200", description = "A coverage scenario output")
  public AsmCoverageRequestOutput coverAsmFindings(
      TxCtx ctx, @PathVariable @NotBlank final String assetId) {
    String tenantId = writeScopeResolver.tenantForWrite(ctx, null);
    return AsmCoverageResultMapper.toOutput(
        asmCoverageService.coverAsmFindingsForTarget(tenantId, assetId));
  }
}
