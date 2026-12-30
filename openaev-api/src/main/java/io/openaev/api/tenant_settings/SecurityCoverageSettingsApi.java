package io.openaev.api.tenant_settings;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;

import io.openaev.aop.AccessControl;
import io.openaev.aop.UserRoleDescription;
import io.openaev.api.tenant_settings.dto.SecurityCoverageSettingsInput;
import io.openaev.api.tenant_settings.dto.SecurityCoverageSettingsOutput;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.ResourceType;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.PreviewFeatureService;
import io.openaev.service.settings.TenantSettingsService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@UserRoleDescription
@RequiredArgsConstructor
@Tag(
    name = "Security Coverage settings",
    description = "Endpoints to manage how a tenant handles the scenarios from OpenCTI")
public class SecurityCoverageSettingsApi {

  public static final String SECURITY_COVERAGE_SETTINGS_URI =
      TENANT_PREFIX + "/tenant-settings/security-coverage";

  private final TenantSettingsService tenantSettingsService;
  private final PreviewFeatureService previewFeatureService;

  // -- READ --

  @GetMapping(SECURITY_COVERAGE_SETTINGS_URI)
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.TENANT_SETTING)
  @Operation(
      summary = "Get the Security Coverage settings",
      description =
          "Whether imported scenarios wait for a Launch: false when the rule cannot apply")
  @Transactional(readOnly = true)
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "The Security Coverage settings"),
    @ApiResponse(responseCode = "404", description = "The feature is not enabled")
  })
  public SecurityCoverageSettingsOutput securityCoverageSettings(
      TxCtx ctx, @PathVariable String tenantId) {
    refuseIfFeatureDisabled();
    return SecurityCoverageSettingsOutput.builder()
        .requireSocApproval(tenantSettingsService.isSocApprovalRequired(ctx, tenantId))
        .build();
  }

  // -- UPDATE --

  @PutMapping(SECURITY_COVERAGE_SETTINGS_URI)
  @AccessControl(
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.TENANT_SETTING,
      isEnterpriseEdition = true)
  @Operation(summary = "Update the Security Coverage settings")
  @Transactional(rollbackFor = Exception.class)
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "The updated Security Coverage settings"),
    @ApiResponse(responseCode = "403", description = "No Enterprise Edition license or no right"),
    @ApiResponse(responseCode = "404", description = "The feature is not enabled")
  })
  public SecurityCoverageSettingsOutput updateSecurityCoverageSettings(
      TxCtx ctx,
      @PathVariable String tenantId,
      @Valid @RequestBody SecurityCoverageSettingsInput input) {
    refuseIfFeatureDisabled();
    tenantSettingsService.updateSocApprovalRequired(tenantId, input.requireSocApproval());
    return SecurityCoverageSettingsOutput.builder()
        .requireSocApproval(input.requireSocApproval())
        .build();
  }

  private void refuseIfFeatureDisabled() {
    if (!previewFeatureService.isFeatureEnabled(PreviewFeature.OCTI_APPROVAL_SCENARIO_PROCESS)) {
      throw new ElementNotFoundException("Security Coverage settings not found");
    }
  }
}
