package io.openaev.api.platform.roles;

import static io.openaev.rest.role.form.RoleMapper.toOutput;

import io.openaev.aop.AccessControl;
import io.openaev.aop.PlatformWrite;
import io.openaev.api.roles.ServiceAccountMapper;
import io.openaev.api.roles.dto.ServiceAccountOutput;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.ResourceType;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.rest.role.form.RoleInput;
import io.openaev.rest.role.form.RoleMapper;
import io.openaev.rest.role.form.RoleOutput;
import io.openaev.service.platform.roles.PlatformRoleService;
import io.openaev.utils.pagination.SearchPaginationInput;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(PlatformRoleApi.PLATFORM_ROLES_URI)
@RequiredArgsConstructor
public class PlatformRoleApi extends RestBehavior {

  public static final String PLATFORM_ROLES_URI = "/api/platform-roles";
  private final PlatformRoleService platformRoleService;

  // -- CREATE --

  @AccessControl(
      actionPerformed = Action.CREATE,
      resourceType = ResourceType.PLATFORM_ROLE,
      isEnterpriseEdition = true)
  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional(rollbackFor = Exception.class)
  @PlatformWrite
  @Operation(summary = "Create a platform role")
  public RoleOutput create(TxCtx ctx, @Valid @RequestBody RoleInput input) {
    return toOutput(
        platformRoleService.createPlatformRole(
            input.name(), input.description(), input.capabilities()));
  }

  // -- READ --

  @AccessControl(
      resourceId = "#platformRoleId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.PLATFORM_ROLE,
      isEnterpriseEdition = true)
  @GetMapping("/{platformRoleId}")
  @Transactional
  @Operation(summary = "Get platform role by ID")
  public RoleOutput findById(TxCtx ctx, @PathVariable String platformRoleId) {
    return toOutput(platformRoleService.findById(platformRoleId));
  }

  @Operation(summary = "Get capabilities of a platform role")
  @Transactional
  @AccessControl(
      resourceId = "#platformRoleId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.PLATFORM_ROLE,
      isEnterpriseEdition = true)
  @GetMapping("/{platformRoleId}/capabilities")
  public java.util.Set<io.openaev.database.model.Capability> findCapabilities(
      TxCtx ctx, @PathVariable String platformRoleId) {
    return platformRoleService.findById(platformRoleId).getCapabilities();
  }

  @AccessControl(
      actionPerformed = Action.SEARCH,
      resourceType = ResourceType.PLATFORM_ROLE,
      isEnterpriseEdition = true)
  @PostMapping("/search")
  @Transactional
  @Operation(summary = "Search platform roles")
  public Page<RoleOutput> search(
      TxCtx ctx, @RequestBody @Valid final SearchPaginationInput searchPaginationInput) {
    return platformRoleService.search(searchPaginationInput).map(RoleMapper::toOutput);
  }

  @AccessControl(
      actionPerformed = Action.SEARCH,
      resourceType = ResourceType.PLATFORM_ROLE,
      isEnterpriseEdition = true)
  @PostMapping("/find")
  @Transactional
  @Operation(summary = "Find platform roles by IDs")
  public List<RoleOutput> find(TxCtx ctx, @RequestBody @Valid final List<String> ids) {
    return platformRoleService.findByIds(ids).stream().map(RoleMapper::toOutput).toList();
  }

  // READ although the warning precedes a deletion: a DELETE action is audited even on a GET.
  @AccessControl(
      resourceId = "#platformRoleId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.PLATFORM_ROLE,
      isEnterpriseEdition = true)
  @GetMapping("/{platformRoleId}/service-accounts")
  @Transactional(readOnly = true)
  @Operation(summary = "List the service accounts that use a platform role")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "The service accounts of the role"),
        @ApiResponse(responseCode = "404", description = "Platform role not found")
      })
  public List<ServiceAccountOutput> serviceAccounts(
      TxCtx ctx, @PathVariable String platformRoleId) {
    return platformRoleService.findServiceAccounts(platformRoleId).stream()
        .map(ServiceAccountMapper::toOutput)
        .toList();
  }

  // -- UPDATE --

  @AccessControl(
      resourceId = "#platformRoleId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.PLATFORM_ROLE,
      isEnterpriseEdition = true)
  @PutMapping("/{platformRoleId}")
  @Transactional(rollbackFor = Exception.class)
  @PlatformWrite
  @Operation(summary = "Update a platform role")
  public RoleOutput update(
      TxCtx ctx, @PathVariable String platformRoleId, @Valid @RequestBody RoleInput input) {
    return toOutput(
        platformRoleService.updatePlatformRole(
            platformRoleId, input.name(), input.description(), input.capabilities()));
  }

  // -- DELETE --

  @AccessControl(
      resourceId = "#platformRoleId",
      actionPerformed = Action.DELETE,
      resourceType = ResourceType.PLATFORM_ROLE,
      isEnterpriseEdition = true)
  @DeleteMapping("/{platformRoleId}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional(rollbackFor = Exception.class)
  @PlatformWrite
  @Operation(summary = "Delete a platform role")
  public void delete(TxCtx ctx, @PathVariable String platformRoleId) {
    platformRoleService.delete(platformRoleId);
  }
}
