package io.openaev.rest.user;

import static io.openaev.config.SessionHelper.currentUser;
import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;
import static io.openaev.database.specification.TokenSpecification.fromUser;
import static io.openaev.helper.DatabaseHelper.resolveTenantOrganization;
import static org.springframework.util.StringUtils.hasLength;

import io.openaev.aop.AccessControl;
import io.openaev.api.tenants.TenantMapper;
import io.openaev.api.tenants.TenantOutput;
import io.openaev.config.OpenAEVConfig;
import io.openaev.config.OpenToCallerOfNoTenant;
import io.openaev.config.SessionManager;
import io.openaev.config.TenantWriteScopeResolver;
import io.openaev.config.TxCtxArgumentResolver;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.ResourceType;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.Token;
import io.openaev.database.model.User;
import io.openaev.database.repository.OrganizationRepository;
import io.openaev.database.repository.TokenRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.exception.InputValidationException;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.rest.user.form.me.UpdateMeEmailInput;
import io.openaev.rest.user.form.me.UpdateMePasswordInput;
import io.openaev.rest.user.form.me.UpdateProfileInput;
import io.openaev.rest.user.form.user.RenewTokenInput;
import io.openaev.rest.user.form.user.UpdateUserInfoInput;
import io.openaev.service.PermissionService;
import io.openaev.service.UserService;
import io.openaev.service.tenants.TenantService;
import io.openaev.utils.TxCtxScopeUtils;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@EnableAsync
@RequiredArgsConstructor
public class MeApi extends RestBehavior {

  public static final String ME_URI = "/api/me";
  public static final String TENANT_ME_URI = TENANT_PREFIX + "/me";

  private final SessionManager sessionManager;
  private final OpenAEVConfig openAEVConfig;
  private final OrganizationRepository organizationRepository;
  private final TokenRepository tokenRepository;
  private final UserRepository userRepository;
  private final UserService userService;
  private final PermissionService permissionService;
  private final TenantService tenantService;
  private final TenantWriteScopeResolver writeScopeResolver;

  @GetMapping({ME_URI, TENANT_ME_URI})
  @Transactional
  @AccessControl(skipRBAC = true)
  @OpenToCallerOfNoTenant
  public User me(TxCtx ctx, HttpServletRequest request) {
    User user =
        userRepository
            .findById(currentUser().getId())
            .orElseThrow(() -> new ElementNotFoundException("Current user not found"));
    return hydrateUserForResponse(describedIn(user, ctx, request));
  }

  // A user holds one organization per tenant. Setting one needs the single tenant of the request's
  // scope; an empty organization clears the one of the tenant the scope pins, if it pins one. The
  // response carries the organization of that tenant.
  @PutMapping({ME_URI + "/profile", TENANT_ME_URI + "/profile"})
  // Adding actionPerformed in the AccessControl annotation allows this endpoint to be audit logged.
  @Transactional
  @AccessControl(skipRBAC = true, actionPerformed = Action.WRITE, resourceType = ResourceType.USER)
  public User updateProfile(
      TxCtx ctx, @Valid @RequestBody UpdateProfileInput input, HttpServletRequest request) {
    User user =
        userRepository
            .findById(currentUser().getId())
            .orElseThrow(() -> new ElementNotFoundException("Current user not found"));
    user.setUpdateAttributes(input);
    String organizationId = input.getOrganizationId();
    String organizationTenantId = null;
    if (hasLength(organizationId)) {
      organizationTenantId = writeScopeResolver.tenantForWrite(ctx, null);
      userRepository.assignOrganization(
          user,
          organizationTenantId,
          resolveTenantOrganization(organizationId, organizationTenantId, organizationRepository));
    } else {
      Set<String> scope = TxCtxScopeUtils.tenantIdsFromHTTPCtx(ctx);
      if (scope.size() == 1) {
        organizationTenantId = scope.iterator().next();
        userRepository.assignOrganization(user, organizationTenantId, null);
      }
    }
    User savedUser = userRepository.save(user);
    sessionManager.refreshUserSessions(savedUser);
    String describedTenantId =
        organizationTenantId != null ? organizationTenantId : describedTenantOf(request);
    return hydrateUserForResponse(permissionService.describedIn(savedUser, ctx, describedTenantId));
  }

  // Tenant variant: the response carries the organization of the tenant it is read in.
  @PutMapping({ME_URI + "/information", TENANT_ME_URI + "/information"})
  // Adding actionPerformed in the AccessControl annotation allows this endpoint to be audit logged.
  @Transactional
  @AccessControl(skipRBAC = true, actionPerformed = Action.WRITE, resourceType = ResourceType.USER)
  public User updateInformation(
      TxCtx ctx, @Valid @RequestBody UpdateUserInfoInput input, HttpServletRequest request) {
    User user =
        userRepository
            .findById(currentUser().getId())
            .orElseThrow(() -> new ElementNotFoundException("Current user not found"));
    user.setUpdateAttributes(input);
    User savedUser = userRepository.save(user);
    sessionManager.refreshUserSessions(savedUser);
    return hydrateUserForResponse(describedIn(savedUser, ctx, request));
  }

  @PutMapping({ME_URI + "/password", TENANT_ME_URI + "/password"})
  // Adding actionPerformed in the AccessControl annotation allows this endpoint to be audit logged.
  @Transactional
  @AccessControl(skipRBAC = true, actionPerformed = Action.WRITE, resourceType = ResourceType.USER)
  public User updatePassword(
      TxCtx ctx, @Valid @RequestBody UpdateMePasswordInput input, HttpServletRequest httpRequest)
      throws InputValidationException {
    if (userService.user(currentUser().getId()).isPasswordChangeRequired()
        && input.getPassword().equals(input.getCurrentPassword())) {
      throw new InputValidationException(
          "user_plain_password", "The new password must be different from the current one");
    }
    User savedUser =
        doSecuritySensitiveUpdate(
            currentUser().getId(),
            input.getCurrentPassword(),
            user -> {
              user.setPassword(userService.encodeUserPassword(input.getPassword()));
              user.setPasswordChangeRequired(false);
              return user;
            },
            httpRequest.getSession().getId());
    SessionManager.allowWithoutPasswordChange(httpRequest);
    return hydrateUserForResponse(describedIn(savedUser, ctx, httpRequest));
  }

  @PutMapping({ME_URI + "/email", TENANT_ME_URI + "/email"})
  // Adding actionPerformed in the AccessControl annotation allows this endpoint to be audit logged.
  @Transactional
  @AccessControl(skipRBAC = true, actionPerformed = Action.WRITE, resourceType = ResourceType.USER)
  public User updateEmail(
      TxCtx ctx, @Valid @RequestBody UpdateMeEmailInput input, HttpServletRequest httpRequest)
      throws InputValidationException {
    User savedUser =
        doSecuritySensitiveUpdate(
            currentUser().getId(),
            input.getCurrentPassword(),
            user -> {
              userService.requestEmailChange(user, input.getEmail());
              return user;
            },
            httpRequest.getSession().getId());
    return hydrateUserForResponse(describedIn(savedUser, ctx, httpRequest));
  }

  @GetMapping(ME_URI + "/confirm-email-change/{confirmationCode}")
  // Adding actionPerformed in the AccessControl annotation allows this endpoint to be audit logged.
  @Transactional
  @AccessControl(skipRBAC = true, actionPerformed = Action.WRITE, resourceType = ResourceType.USER)
  public ResponseEntity<Void> confirmEmailChange(
      TxCtx ctx, HttpServletRequest httpRequest, @PathVariable String confirmationCode) {
    User user = userService.confirmEmailChange(confirmationCode);
    sessionManager.invalidateOtherUserSessions(user.getId(), httpRequest.getSession().getId());

    userService.sendEmailChangeConfirmationEmail(user);

    HttpHeaders headers = new HttpHeaders();
    headers.add("Location", openAEVConfig.getBaseUrl());
    return new ResponseEntity<>(headers, HttpStatus.FOUND);
  }

  private User doSecuritySensitiveUpdate(
      String userId,
      String currentPassword,
      Function<User, User> updateFunc,
      String stayAliveSessionId)
      throws InputValidationException {
    User user =
        userRepository
            .findById(userId)
            .orElseThrow(() -> new ElementNotFoundException("Current user not found"));
    if (userService.isUserPasswordValid(user, currentPassword)) {
      User moddedUser = updateFunc.apply(user);
      User savedUser = userRepository.save(moddedUser);
      // Security: a security sensitive change kills every other live session of the user; the
      // session that performed the change stays alive.
      sessionManager.invalidateOtherUserSessions(user.getId(), stayAliveSessionId);
      return savedUser;
    } else {
      throw new InputValidationException("user_current_password", "Bad current password");
    }
  }

  @PostMapping(ME_URI + "/token/refresh")
  // Adding actionPerformed in the AccessControl annotation allows this endpoint to be audit logged.
  @AccessControl(skipRBAC = true, actionPerformed = Action.WRITE, resourceType = ResourceType.USER)
  @Transactional(rollbackFor = Exception.class)
  public Token renewToken(TxCtx ctx, @Valid @RequestBody RenewTokenInput input) {
    return userService.renewUserToken(input.getTokenId());
  }

  @GetMapping(ME_URI + "/tenants")
  @Transactional
  @AccessControl(skipRBAC = true)
  public List<TenantOutput> myTenants(TxCtx ctx) {
    return tenantService.findTenantsByUserId(currentUser().getId()).stream()
        .map(TenantMapper::toOutput)
        .toList();
  }

  @GetMapping(ME_URI + "/tokens")
  @Transactional
  @AccessControl(skipRBAC = true)
  public List<Token> tokens(TxCtx ctx) {
    return tokenRepository.findAll(fromUser(currentUser().getId()));
  }

  /** The tenant the request names, else the default tenant: the one the response describes. */
  private static String describedTenantOf(HttpServletRequest request) {
    return TxCtxArgumentResolver.tenantNamedBy(request).orElse(Tenant.DEFAULT_TENANT_UUID);
  }

  private User describedIn(User user, TxCtx ctx, HttpServletRequest request) {
    return permissionService.describedIn(user, ctx, describedTenantOf(request));
  }
}
