package io.openaev.rest.user;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;
import static io.openaev.rest.user.TenantUserApi.TENANT_USER_URI;
import static io.openaev.rest.user.TenantUserApi.USER_URI;

import io.openaev.aop.AccessControl;
import io.openaev.aop.UserRoleDescription;
import io.openaev.api.users.dto.UserInput;
import io.openaev.api.users.dto.UserOutput;
import io.openaev.config.RequireTenantSelector;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.ResourceType;
import io.openaev.database.raw.RawUser;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.service.UserService;
import io.openaev.service.tenants.TenantUserService;
import io.openaev.utils.pagination.SearchPaginationInput;
import io.swagger.v3.oas.annotations.ExternalDocumentation;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@UserRoleDescription
@Tag(
    name = "Users management",
    description = "Endpoints to manage users",
    externalDocs =
        @ExternalDocumentation(
            description = "Documentation about users",
            url =
                "https://filigran.io/docs/openaev/concepts/access/#users-groups-and-roles-in-a-tenant"))
@RequestMapping({USER_URI, TENANT_USER_URI})
public class TenantUserApi extends RestBehavior {

  public static final String USER_URI = "/api/users";
  public static final String TENANT_USER_URI = TENANT_PREFIX + "/users";
  private final TenantUserService tenantUserService;
  private final UserService userService;

  // -- CREATE --

  @Operation(summary = "Create or attach a user to the current tenant")
  @AccessControl(actionPerformed = Action.CREATE, resourceType = ResourceType.USER)
  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  public UserOutput create(
      TxCtx ctx,
      @Valid @RequestBody UserInput input,
      @Parameter(description = "Refuse an existing account with a 409 instead of attaching it")
          @RequestParam(name = "reject_existing", defaultValue = "false")
          boolean rejectExisting) {
    return tenantUserService.createOrAttach(ctx, userService.currentUser(), input, rejectExisting);
  }

  // -- READ --

  @Operation(summary = "Get tenant user by ID")
  @Transactional
  @AccessControl(
      resourceId = "#userId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.USER)
  @GetMapping("/{userId}")
  public UserOutput findById(@RequireTenantSelector TxCtx ctx, @PathVariable String userId) {
    return tenantUserService.user(ctx, userId);
  }

  @Operation(summary = "Find users by IDs")
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.USER)
  @PostMapping("/find")
  @Transactional
  public List<UserOutput> find(
      @RequireTenantSelector TxCtx ctx, @RequestBody @Valid @NotNull final List<String> userIds) {
    return tenantUserService.find(ctx, userIds);
  }

  /**
   * @deprecated returns every user of the tenant without pagination: use {@link #find} or {@link
   *     #search}.
   */
  @Deprecated
  @Operation(
      summary = "List users",
      description = "Deprecated: use /users/find with the ids, or /users/search for a list.",
      deprecated = true)
  @Transactional
  @ApiResponses(value = {@ApiResponse(responseCode = "200", description = "The list of users")})
  @GetMapping
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.USER)
  public List<RawUser> users(@RequireTenantSelector TxCtx ctx) {
    return tenantUserService.users(ctx);
  }

  // -- SEARCH --

  @Operation(summary = "Search tenant users")
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.USER)
  @PostMapping("/search")
  @Transactional
  public Page<UserOutput> search(
      @RequireTenantSelector TxCtx ctx,
      @RequestBody @Valid final SearchPaginationInput searchPaginationInput) {
    return tenantUserService.search(ctx, searchPaginationInput);
  }

  // -- UPDATE --

  @Operation(summary = "Update a tenant user")
  @AccessControl(
      resourceId = "#userId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.USER)
  @PutMapping("/{userId}")
  @Transactional
  public UserOutput update(
      @RequireTenantSelector TxCtx ctx,
      @PathVariable String userId,
      @Valid @RequestBody UserInput input) {
    return tenantUserService.update(ctx, userService.currentUser(), userId, input);
  }

  // -- DELETE --

  @Operation(summary = "Detach a user from the current tenant")
  @AccessControl(
      resourceId = "#userId",
      actionPerformed = Action.DELETE,
      resourceType = ResourceType.USER)
  @DeleteMapping("/{userId}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  public void delete(@RequireTenantSelector TxCtx ctx, @PathVariable String userId) {
    tenantUserService.detach(ctx, userService.currentUser(), userId);
  }
}
