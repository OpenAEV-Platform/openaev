package io.openaev.api.platform.users;

import io.openaev.aop.AccessControl;
import io.openaev.api.users.dto.UserInput;
import io.openaev.api.users.dto.UserMapper;
import io.openaev.api.users.dto.UserOutput;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.ResourceType;
import io.openaev.database.model.User;
import io.openaev.service.UserCreationScope;
import io.openaev.service.UserService;
import io.openaev.utils.pagination.SearchPaginationInput;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(PlatformUserApi.PLATFORM_USERS_URI)
@RequiredArgsConstructor
public class PlatformUserApi {

  public static final String PLATFORM_USERS_URI = "/api/platform-users";

  private final UserService userService;

  // Organizations are tenant-level: the platform output carries none.
  private UserOutput toPlatformOutput(User user) {
    return UserMapper.toPlatformOutput(user);
  }

  private List<UserOutput> toPlatformOutputs(List<User> users) {
    return users.stream().map(UserMapper::toPlatformOutput).toList();
  }

  // -- CREATE --

  @Operation(summary = "Create a platform user")
  @AccessControl(
      actionPerformed = Action.CREATE,
      resourceType = ResourceType.PLATFORM_USER,
      isEnterpriseEdition = true)
  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  public UserOutput create(TxCtx ctx, @Valid @RequestBody UserInput input) {
    return toPlatformOutput(userService.createUser(ctx, input, UserCreationScope.PLATFORM));
  }

  // -- READ --

  @Operation(summary = "Get platform user by ID")
  @Transactional
  @AccessControl(
      resourceId = "#userId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.PLATFORM_USER,
      isEnterpriseEdition = true)
  @GetMapping("/{userId}")
  public UserOutput findById(TxCtx ctx, @PathVariable String userId) {
    return toPlatformOutput(userService.user(userId));
  }

  // -- SEARCH --

  @Operation(summary = "Search platform users")
  @AccessControl(
      actionPerformed = Action.SEARCH,
      resourceType = ResourceType.PLATFORM_USER,
      isEnterpriseEdition = true)
  @PostMapping("/search")
  @Transactional
  public Page<UserOutput> search(
      TxCtx ctx, @RequestBody @Valid final SearchPaginationInput searchPaginationInput) {
    return userService.search(searchPaginationInput);
  }

  @Operation(summary = "Find platform users by IDs")
  @AccessControl(
      actionPerformed = Action.READ,
      resourceType = ResourceType.PLATFORM_USER,
      isEnterpriseEdition = true)
  @PostMapping("/find")
  @Transactional
  public List<UserOutput> find(TxCtx ctx, @RequestBody @Valid @NotNull final List<String> userIds) {
    return toPlatformOutputs(userService.find(userIds));
  }

  // -- UPDATE --

  @Operation(summary = "Update a platform user")
  @AccessControl(
      resourceId = "#userId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.PLATFORM_USER,
      isEnterpriseEdition = true)
  @PutMapping("/{userId}")
  @Transactional
  public UserOutput update(
      TxCtx ctx, @PathVariable String userId, @Valid @RequestBody UserInput input) {
    return toPlatformOutput(userService.updateUser(ctx, userService.currentUser(), userId, input));
  }

  // -- DELETE --

  @Operation(summary = "Delete a platform user")
  @AccessControl(
      resourceId = "#userId",
      actionPerformed = Action.DELETE,
      resourceType = ResourceType.PLATFORM_USER,
      isEnterpriseEdition = true)
  @DeleteMapping("/{userId}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  public void delete(TxCtx ctx, @PathVariable String userId) {
    userService.delete(userService.currentUser(), userId);
  }
}
