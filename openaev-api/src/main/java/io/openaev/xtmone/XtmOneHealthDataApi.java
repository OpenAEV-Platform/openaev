package io.openaev.xtmone;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;

import io.openaev.aop.AccessControl;
import io.openaev.aop.LogExecutionTime;
import io.openaev.aop.UserRoleDescription;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.ResourceType;
import io.openaev.rest.helper.RestBehavior;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Read-only data health of a tenant for XTM One's Platform Health checks (#10040): the values the
 * search endpoints cannot give (completeness counts, duplicate assets across the whole tenant, the
 * OpenCTI link's last call).
 */
@RestController
@RequestMapping(TENANT_PREFIX + "/xtm-one/health")
@RequiredArgsConstructor
@UserRoleDescription
@Tag(name = "XTM One health", description = "Data health read by XTM One Platform Health")
public class XtmOneHealthDataApi extends RestBehavior {

  private final XtmOneHealthDataService healthDataService;

  @GetMapping("/data")
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.TENANT_SETTING)
  @LogExecutionTime
  @Transactional(readOnly = true)
  @Operation(
      summary = "Get the tenant's data health",
      description =
          "Completeness counts (scenarios with no inject, simulations with no target, assets in no"
              + " asset group with dynamic groups resolved, injects with no expectation), duplicate"
              + " assets by hostname and by IP, and the last call made to OpenCTI. Counts and ids"
              + " only.")
  @ApiResponses(@ApiResponse(responseCode = "200", description = "The tenant's data health"))
  public Map<String, Object> data(TxCtx ctx, @PathVariable String tenantId) {
    return healthDataService.read(tenantId);
  }
}
