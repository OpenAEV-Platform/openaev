package io.openaev.api.roles;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;

import io.openaev.aop.AccessControl;
import io.openaev.api.roles.dto.ServiceAccountOutput;
import io.openaev.config.RequireTenantSelector;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.ResourceType;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.service.TenantRoleService;
import io.openaev.utils.TxCtxScopeUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(TenantRoleServiceAccountApi.TENANT_ROLE_SERVICE_ACCOUNTS_URI)
@RequiredArgsConstructor
public class TenantRoleServiceAccountApi extends RestBehavior {

  static final String TENANT_ROLE_SERVICE_ACCOUNTS_URI =
      TENANT_PREFIX + "/roles/{roleId}/service-accounts";

  private final TenantRoleService tenantRoleService;

  // -- READ --

  // READ although the warning precedes a deletion: a DELETE action is audited even on a GET.
  @AccessControl(
      resourceId = "#roleId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.GROUP_ROLE)
  @GetMapping
  @Transactional(readOnly = true)
  @Operation(summary = "List the service accounts that use a role")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "The service accounts of the role"),
        @ApiResponse(responseCode = "404", description = "Role not found")
      })
  public List<ServiceAccountOutput> serviceAccounts(
      @RequireTenantSelector TxCtx ctx, @PathVariable String roleId) {
    return tenantRoleService
        .findServiceAccounts(roleId, TxCtxScopeUtils.tenantIdsFromHTTPCtx(ctx))
        .stream()
        .map(ServiceAccountMapper::toOutput)
        .toList();
  }
}
