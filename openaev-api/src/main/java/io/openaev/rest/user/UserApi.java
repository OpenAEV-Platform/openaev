package io.openaev.rest.user;

import io.openaev.annotation.NoTenantScope;
import io.openaev.aop.AccessControl;
import io.openaev.aop.UserRoleDescription;
import io.openaev.aop.audit_log.AuditEventScope;
import io.openaev.aop.audit_log.AuditLogger;
import io.openaev.config.SessionManager;
import io.openaev.database.model.Action;
import io.openaev.database.model.EventStatus;
import io.openaev.database.model.ResourceType;
import io.openaev.database.model.User;
import io.openaev.database.repository.UserRepository;
import io.openaev.rest.exception.InputValidationException;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.rest.user.form.login.LoginUserInput;
import io.openaev.rest.user.form.login.ResetUserInput;
import io.openaev.rest.user.form.user.ChangePasswordInput;
import io.openaev.service.PermissionService;
import io.openaev.service.UserService;
import io.openaev.service.user_events.UserEventService;
import io.openaev.utils.log.LogUtils;
import io.swagger.v3.oas.annotations.ExternalDocumentation;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@EnableAsync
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
public class UserApi extends RestBehavior {

  public static final String USER_URI = "/api/users";

  @Resource private SessionManager sessionManager;
  private final UserRepository userRepository;
  private final UserService userService;
  private final PermissionService permissionService;
  private final UserEventService userEventService;
  private final Optional<AuditLogger> auditLogger;

  @Operation(description = "Endpoint to login", summary = "Endpoint to login")
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "Login successful",
            content = @Content(schema = @Schema(implementation = User.class))),
      })
  @PostMapping("/api/login")
  @Transactional
  @AccessControl(skipRBAC = true)
  @UserRoleDescription(needAuthenticated = false)
  @NoTenantScope
  // Deliberately unscoped: this endpoint (and the password-reset handlers below) is permitAll
  // (AppSecurityConfig) and runs before authentication succeeds, and User is a dual-scope entity
  // (nullable tenant_id, not v2-activated), so reading the user needs no tenant scope. A TxCtx
  // would resolve to the anonymous, empty scope, which is fail-closed the day User is activated.
  // The teams, tags and organizations the response carries are read in the scope of the user's own
  // memberships (UserService#hydrateInMembershipScope).
  public User login(@Valid @RequestBody LoginUserInput input, HttpServletRequest httpRequest) {
    Optional<User> optionalUser = userRepository.findByEmailIgnoreCase(input.getLogin());
    if (optionalUser.isPresent()) {
      User user = optionalUser.get();
      if (userService.isUserPasswordValid(user, input.getPassword())) {
        if (httpRequest.getSession(false) != null) {
          httpRequest.changeSessionId();
        }
        userService.createUserSession(user);
        // Capture auth context in session for reliable expiry audit metadata.
        SessionManager.markAuthenticatedSession(httpRequest, user.getId());
        if (user.isPasswordChangeRequired()) {
          SessionManager.requirePasswordChange(httpRequest);
        }
        // Enforce the max concurrent sessions platform setting (oldest sessions are evicted).
        sessionManager.enforceSessionLimit(user.getId(), httpRequest.getSession().getId());
        userEventService.createLoginSuccessEvent(user);

        auditLogger.ifPresent(
            logger -> {
              logger.logAuthEvent(
                  AuditEventScope.LOGIN,
                  EventStatus.SUCCESS,
                  LogUtils.getAuthEventProviderLocal(),
                  null);
            });

        // The response describes the user in the default tenant, as changePasswordReset does.
        return permissionService.describedInDefaultTenant(
            userService.hydrateInMembershipScope(user));
      }
    }
    userEventService.createLoginFailedEvent(
        "local login", BadCredentialsException.class.getSimpleName());

    auditLogger.ifPresent(
        logger -> {
          logger.logAuthEvent(
              AuditEventScope.LOGIN,
              EventStatus.ERROR,
              LogUtils.getAuthEventProviderLocal(),
              BadCredentialsException.class.getSimpleName());
        });

    throw new BadCredentialsException("Invalid credential.");
  }

  @Operation(description = "Reset the password", summary = "Password reset")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Mail to reset the password sent"),
        @ApiResponse(responseCode = "400", description = "The user was not found")
      })
  @PostMapping("/api/reset")
  // Adding actionPerformed in the AccessControl annotation allows this endpoint to be audit logged.
  @Transactional
  @AccessControl(skipRBAC = true, actionPerformed = Action.WRITE, resourceType = ResourceType.USER)
  @NoTenantScope
  // No TxCtx here either: permitAll, pre-auth, see the comment on login() above.
  public ResponseEntity<?> passwordReset(@Valid @RequestBody ResetUserInput input) {
    userService.requestPasswordSetup(input.getLogin(), input.getLang());
    // force a 200 OK response even if no user was found
    // to avoid enumeration via status code
    return ResponseEntity.ok().build();
  }

  @Operation(description = "Change the password", summary = "Password change")
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "The password was changed",
            content = @Content(schema = @Schema(implementation = User.class))),
      })
  @PostMapping("/api/reset/{token}")
  // Adding actionPerformed in the AccessControl annotation allows this endpoint to be audit logged.
  @Transactional
  @AccessControl(skipRBAC = true, actionPerformed = Action.WRITE, resourceType = ResourceType.USER)
  @NoTenantScope
  // No TxCtx here either: permitAll, pre-auth, see the comment on login() above.
  public User changePasswordReset(
      @PathVariable @Schema(description = "Token generated during reset") String token,
      @Valid @RequestBody ChangePasswordInput input)
      throws InputValidationException {
    User user = userService.resetPassword(token, input);
    // The load above reads no role of a tenant: the response describes the user in the default
    // tenant, as the login response does
    return permissionService.describedInDefaultTenant(user);
  }

  @Operation(
      description = "Validate that the reset token does exist",
      summary = "Check reset token")
  @Transactional
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "Mail to reset the password sent",
            content = @Content(schema = @Schema(implementation = Boolean.class))),
      })
  @GetMapping("/api/reset/{token}")
  @AccessControl(skipRBAC = true)
  @NoTenantScope
  // No TxCtx here either: permitAll, pre-auth, see the comment on login() above.
  public boolean validatePasswordResetToken(
      @PathVariable @Schema(description = "Token generated during reset") String token) {
    return userService.getResetToken(token);
  }
}
