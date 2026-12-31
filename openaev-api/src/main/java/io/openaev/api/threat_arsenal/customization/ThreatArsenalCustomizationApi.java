package io.openaev.api.threat_arsenal.customization;

import static io.openaev.api.threat_arsenal.ThreatArsenalApi.TENANT_THREAT_ARSENAL_URL;

import io.openaev.aop.AccessControl;
import io.openaev.api.threat_arsenal.customization.dto.PayloadCustomizationOutput;
import io.openaev.api.threat_arsenal.dto.ThreatArsenalAction;
import io.openaev.config.RequireTenantSelector;
import io.openaev.config.TenantWriteScopeResolver;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.ResourceType;
import io.openaev.service.payload.PayloadCustomizationService;
import io.openaev.utils.TxCtxScopeUtils;
import io.openaev.utils.mapper.ThreatArsenalMapper;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class ThreatArsenalCustomizationApi {

  private final PayloadCustomizationService payloadCustomizationService;
  private final ThreatArsenalMapper threatArsenalMapper;
  private final TenantWriteScopeResolver writeScopeResolver;

  // -- CREATE --

  @Operation(
      summary = "Customize a Filigran payload",
      description = "A local copy that stays linked to the Filigran version it is built from.")
  @PostMapping(TENANT_THREAT_ARSENAL_URL + "/{actionId}/customize")
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional(rollbackFor = Exception.class)
  @AccessControl(
      resourceId = "#actionId",
      actionPerformed = Action.DUPLICATE,
      resourceType = ResourceType.THREAT_ARSENAL)
  public ThreatArsenalAction customize(TxCtx ctx, @PathVariable String actionId) {
    return threatArsenalMapper.toThreatArsenalAction(
        payloadCustomizationService.customize(
            writeScopeResolver.tenantForWrite(ctx, null), actionId));
  }

  // -- READ --

  @Operation(summary = "The Filigran version a customized copy is built from")
  @GetMapping(TENANT_THREAT_ARSENAL_URL + "/{actionId}/customization")
  @Transactional(readOnly = true)
  @AccessControl(
      resourceId = "#actionId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.THREAT_ARSENAL)
  public PayloadCustomizationOutput customization(
      @RequireTenantSelector TxCtx ctx, @PathVariable String actionId) {
    return PayloadCustomizationMapper.toOutput(
        payloadCustomizationService.customization(
            TxCtxScopeUtils.requireOneTenantOfScope(ctx), actionId));
  }
}
