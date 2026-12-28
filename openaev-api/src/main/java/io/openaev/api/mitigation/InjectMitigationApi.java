package io.openaev.api.mitigation;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;

import io.openaev.aop.AccessControl;
import io.openaev.api.mitigation.dto.MitigationInput;
import io.openaev.api.mitigation.dto.MitigationOutput;
import io.openaev.config.RequireTenantSelector;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.ResourceType;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.PreviewFeatureService;
import io.openaev.service.mitigation.MitigationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/**
 * The mitigations of an inject: the ones written for it, then its action's. Enterprise Edition,
 * behind the MITIGATION_REMEDIATION preview feature; the rights are the ones of the inject's
 * simulation, scenario or atomic testing. A mitigation of an asset the user is not cleared for is
 * neither listed nor found.
 */
@RestController
@RequiredArgsConstructor
public class InjectMitigationApi {

  public static final String INJECT_MITIGATIONS_URL =
      TENANT_PREFIX + "/injects/{injectId}/mitigations";

  private final MitigationService mitigationService;
  private final PreviewFeatureService previewFeatureService;

  // -- READ --

  @Operation(summary = "List the mitigations of an inject")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Inject ones, action ones, then collector"),
    @ApiResponse(responseCode = "403", description = "Missing right or Enterprise Edition license"),
    @ApiResponse(responseCode = "404", description = "Inject not found, or feature off")
  })
  @GetMapping(INJECT_MITIGATIONS_URL)
  @Transactional(readOnly = true)
  @AccessControl(
      resourceId = "#injectId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.INJECT,
      isEnterpriseEdition = true)
  public List<MitigationOutput> injectMitigations(
      @RequireTenantSelector TxCtx ctx,
      @PathVariable @NotBlank String tenantId,
      @PathVariable @NotBlank String injectId) {
    requireFeature();
    return mitigationService.forInject(ctx, tenantId, injectId).stream()
        .map(MitigationMapper::toOutput)
        .toList();
  }

  // -- CREATE --

  @Operation(summary = "Add a mitigation to an inject")
  @ApiResponses({
    @ApiResponse(responseCode = "201", description = "Mitigation created"),
    @ApiResponse(responseCode = "400", description = "Invalid input"),
    @ApiResponse(responseCode = "403", description = "Missing right or Enterprise Edition license"),
    @ApiResponse(responseCode = "404", description = "Inject, asset or vendor not found")
  })
  @PostMapping(INJECT_MITIGATIONS_URL)
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  @AccessControl(
      resourceId = "#injectId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.INJECT,
      isEnterpriseEdition = true)
  public MitigationOutput createInjectMitigation(
      @RequireTenantSelector TxCtx ctx,
      @PathVariable @NotBlank String tenantId,
      @PathVariable @NotBlank String injectId,
      @Valid @RequestBody MitigationInput input) {
    requireFeature();
    return MitigationMapper.toOutput(
        mitigationService.createForInject(ctx, tenantId, injectId, input));
  }

  // -- UPDATE --

  @Operation(summary = "Update a mitigation of an inject")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Mitigation updated"),
    @ApiResponse(responseCode = "400", description = "Invalid input"),
    @ApiResponse(responseCode = "403", description = "Missing right or Enterprise Edition license"),
    @ApiResponse(responseCode = "404", description = "Mitigation, asset or vendor not found")
  })
  @PutMapping(INJECT_MITIGATIONS_URL + "/{mitigationId}")
  @Transactional
  @AccessControl(
      resourceId = "#injectId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.INJECT,
      isEnterpriseEdition = true)
  public MitigationOutput updateInjectMitigation(
      @RequireTenantSelector TxCtx ctx,
      @PathVariable @NotBlank String tenantId,
      @PathVariable @NotBlank String injectId,
      @PathVariable @NotBlank String mitigationId,
      @Valid @RequestBody MitigationInput input) {
    requireFeature();
    return MitigationMapper.toOutput(
        mitigationService.updateForInject(ctx, tenantId, injectId, mitigationId, input));
  }

  // -- DELETE --

  @Operation(summary = "Delete a mitigation of an inject")
  @ApiResponses({
    @ApiResponse(responseCode = "204", description = "Mitigation deleted"),
    @ApiResponse(responseCode = "403", description = "Missing right or Enterprise Edition license"),
    @ApiResponse(responseCode = "404", description = "Mitigation not found, or feature off")
  })
  @DeleteMapping(INJECT_MITIGATIONS_URL + "/{mitigationId}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  @AccessControl(
      resourceId = "#injectId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.INJECT,
      isEnterpriseEdition = true)
  public void deleteInjectMitigation(
      @RequireTenantSelector TxCtx ctx,
      @PathVariable @NotBlank String tenantId,
      @PathVariable @NotBlank String injectId,
      @PathVariable @NotBlank String mitigationId) {
    requireFeature();
    mitigationService.deleteForInject(ctx, tenantId, injectId, mitigationId);
  }

  private void requireFeature() {
    if (!previewFeatureService.isFeatureEnabled(PreviewFeature.MITIGATION_REMEDIATION)) {
      throw new ElementNotFoundException("Mitigation is not available");
    }
  }
}
