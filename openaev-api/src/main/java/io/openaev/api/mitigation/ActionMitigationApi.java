package io.openaev.api.mitigation;

import static io.openaev.api.threat_arsenal.ThreatArsenalApi.TENANT_THREAT_ARSENAL_URL;
import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;

import io.openaev.aop.AccessControl;
import io.openaev.api.asset.dto.SecurityPlatformSimpleOutput;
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
import io.openaev.utils.mapper.SecurityPlatformMapper;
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

/** The mitigations of a threat arsenal action. */
@RestController
@RequiredArgsConstructor
public class ActionMitigationApi {

  public static final String ACTION_MITIGATIONS_URL =
      TENANT_THREAT_ARSENAL_URL + "/{actionId}/mitigations";
  public static final String MITIGATION_VENDORS_URL = TENANT_PREFIX + "/mitigations/vendors";

  private final MitigationService mitigationService;
  private final PreviewFeatureService previewFeatureService;

  // -- READ --

  @Operation(summary = "List the mitigations of an action")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Action templates, then collector ones"),
    @ApiResponse(responseCode = "403", description = "Missing right or Enterprise Edition license"),
    @ApiResponse(responseCode = "404", description = "Action not found, or feature off")
  })
  @GetMapping(ACTION_MITIGATIONS_URL)
  @Transactional(readOnly = true)
  @AccessControl(
      resourceId = "#actionId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.THREAT_ARSENAL,
      isEnterpriseEdition = true)
  public List<MitigationOutput> actionMitigations(
      @RequireTenantSelector TxCtx ctx,
      @PathVariable @NotBlank String tenantId,
      @PathVariable @NotBlank String actionId) {
    requireFeature();
    return mitigationService.forAction(tenantId, actionId).stream()
        .map(MitigationMapper::toOutput)
        .toList();
  }

  @Operation(summary = "List the vendors a mitigation can target")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Security platforms of deployed collectors"),
    @ApiResponse(responseCode = "403", description = "Missing right or Enterprise Edition license"),
    @ApiResponse(responseCode = "404", description = "Feature off")
  })
  @GetMapping(MITIGATION_VENDORS_URL)
  @Transactional(readOnly = true)
  @AccessControl(
      actionPerformed = Action.READ,
      resourceType = ResourceType.SECURITY_PLATFORM,
      isEnterpriseEdition = true)
  public List<SecurityPlatformSimpleOutput> mitigationVendors(
      @RequireTenantSelector TxCtx ctx, @PathVariable @NotBlank String tenantId) {
    requireFeature();
    return SecurityPlatformMapper.toSimpleOutputs(mitigationService.vendors(tenantId));
  }

  // -- CREATE --

  @Operation(summary = "Add a mitigation to an action")
  @ApiResponses({
    @ApiResponse(responseCode = "201", description = "Mitigation created"),
    @ApiResponse(responseCode = "400", description = "Invalid input, or an asset was sent"),
    @ApiResponse(responseCode = "403", description = "Missing right or Enterprise Edition license"),
    @ApiResponse(responseCode = "404", description = "Action or vendor not found, or feature off")
  })
  @PostMapping(ACTION_MITIGATIONS_URL)
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  @AccessControl(
      resourceId = "#actionId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.THREAT_ARSENAL,
      isEnterpriseEdition = true)
  public MitigationOutput createActionMitigation(
      @RequireTenantSelector TxCtx ctx,
      @PathVariable @NotBlank String tenantId,
      @PathVariable @NotBlank String actionId,
      @Valid @RequestBody MitigationInput input) {
    requireFeature();
    return MitigationMapper.toOutput(mitigationService.createForAction(tenantId, actionId, input));
  }

  // -- UPDATE --

  @Operation(summary = "Update a mitigation of an action")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Mitigation updated"),
    @ApiResponse(responseCode = "400", description = "Invalid input, or an asset was sent"),
    @ApiResponse(responseCode = "403", description = "Missing right or Enterprise Edition license"),
    @ApiResponse(responseCode = "404", description = "Mitigation not found, or feature off")
  })
  @PutMapping(ACTION_MITIGATIONS_URL + "/{mitigationId}")
  @Transactional
  @AccessControl(
      resourceId = "#actionId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.THREAT_ARSENAL,
      isEnterpriseEdition = true)
  public MitigationOutput updateActionMitigation(
      @RequireTenantSelector TxCtx ctx,
      @PathVariable @NotBlank String tenantId,
      @PathVariable @NotBlank String actionId,
      @PathVariable @NotBlank String mitigationId,
      @Valid @RequestBody MitigationInput input) {
    requireFeature();
    return MitigationMapper.toOutput(
        mitigationService.updateForAction(tenantId, actionId, mitigationId, input));
  }

  // -- DELETE --

  @Operation(summary = "Delete a mitigation of an action")
  @ApiResponses({
    @ApiResponse(responseCode = "204", description = "Mitigation deleted"),
    @ApiResponse(responseCode = "403", description = "Missing right or Enterprise Edition license"),
    @ApiResponse(responseCode = "404", description = "Mitigation not found, or feature off")
  })
  @DeleteMapping(ACTION_MITIGATIONS_URL + "/{mitigationId}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  @AccessControl(
      resourceId = "#actionId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.THREAT_ARSENAL,
      isEnterpriseEdition = true)
  public void deleteActionMitigation(
      @RequireTenantSelector TxCtx ctx,
      @PathVariable @NotBlank String tenantId,
      @PathVariable @NotBlank String actionId,
      @PathVariable @NotBlank String mitigationId) {
    requireFeature();
    mitigationService.deleteForAction(tenantId, actionId, mitigationId);
  }

  private void requireFeature() {
    if (!previewFeatureService.isFeatureEnabled(PreviewFeature.MITIGATION_REMEDIATION)) {
      throw new ElementNotFoundException("Mitigation is not available");
    }
  }
}
