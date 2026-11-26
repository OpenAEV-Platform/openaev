package io.openaev.xtmhub;

import static io.openaev.database.model.TenantXtmHubRegistration.ORGANIZATION_NAME_MAX_LENGTH;

import io.openaev.config.TenantWriteScopeResolver;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.NewsFeedCategory;
import io.openaev.database.model.NewsFeedItem;
import io.openaev.database.model.NewsFeedType;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.TenantXtmHubRegistration;
import io.openaev.database.model.User;
import io.openaev.database.repository.TenantRepository;
import io.openaev.database.repository.TenantXtmHubRegistrationRepository;
import io.openaev.rest.exception.ForbiddenException;
import io.openaev.rest.exception.TenantWriteScopeException;
import io.openaev.rest.settings.response.PlatformSettings;
import io.openaev.service.NewsFeedItemService;
import io.openaev.service.PlatformSettingsService;
import io.openaev.service.UserService;
import io.openaev.service.settings.TenantSettingsService;
import io.openaev.utils.LicenseUtils;
import io.openaev.utils.NewsFeedUtils;
import io.openaev.utils.TxCtxScopeUtils;
import io.openaev.utils.pagination.SearchPaginationInput;
import io.openaev.xtmhub.collector.XtmHubCollectorConfig;
import io.openaev.xtmhub.config.XtmHubConfig;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
@Slf4j
@RequiredArgsConstructor
public class XtmHubService {
  private static final long CONNECTIVITY_EMAIL_THRESHOLD_HOURS = 24;

  private final PlatformSettingsService platformSettingsService;
  private final UserService userService;
  private final TenantSettingsService tenantSettingsService;
  private final XtmHubConfig xtmHubConfig;
  private final XtmHubClient xtmHubClient;
  private final XtmHubEmailService xtmHubEmailService;
  private final TenantXtmHubRegistrationRepository tenantXtmHubRegistrationRepository;
  private final TenantRepository tenantRepository;
  private final TenantWriteScopeResolver tenantWriteScopeResolver;
  private final TenantScopedTransaction tenantTx;
  private final NewsFeedItemService newsFeedItemService;
  private final XtmHubCollectorConfig xtmHubCollectorConfig;
  // Logged once per state change rather than at every run, as long as the tokens stay rejected.
  private final AtomicBoolean newsFeedTokensRejectedLogged = new AtomicBoolean(false);

  public Optional<TenantXtmHubRegistration> getRegistration(TxCtx ctx) {
    return tenantXtmHubRegistrationRepository.findByTenantId(
        singleTenantScope(ctx, "Reading the XTM Hub registration"));
  }

  /**
   * Searches the news feed items of the current user, only those of the given category when there
   * is one. The items carry no tenant, so the page is empty when no tenant in the scope of the
   * request is registered on XTM Hub (a tenant that lost its connectivity still shows the items it
   * retrieved).
   */
  public Page<NewsFeedItem> searchMyNewsFeedItems(
      TxCtx ctx,
      @NotNull final SearchPaginationInput searchPaginationInput,
      final NewsFeedCategory category) {
    if (!isNewsFeedServed(registrationStatuses(ctx))) {
      return new PageImpl<>(
          List.of(),
          PageRequest.of(searchPaginationInput.getPage(), searchPaginationInput.getSize()),
          0);
    }
    return newsFeedItemService.searchMyItems(searchPaginationInput, category);
  }

  /**
   * The number of unread news feed items of the current user, only those of the given category when
   * there is one. Like {@link #searchMyNewsFeedItems}, it is 0 when no tenant in the scope of the
   * request is registered on XTM Hub: the user cannot see the items there.
   */
  public long countMyUnreadNewsFeedItems(TxCtx ctx, final NewsFeedCategory category) {
    if (!isNewsFeedServed(registrationStatuses(ctx))) {
      return 0;
    }
    return newsFeedItemService.countMyUnreadItems(category);
  }

  /**
   * Marks all the news feed items of the current user as read, only those of the given category
   * when there is one. Does nothing when no tenant in the scope of the request is registered on XTM
   * Hub: the user cannot see the items there, so they must not be read for the tenants that do show
   * them.
   */
  public void markMyNewsFeedItemsRead(TxCtx ctx, final NewsFeedCategory category) {
    if (isNewsFeedServed(registrationStatuses(ctx))) {
      newsFeedItemService.markMyItemsRead(category);
    }
  }

  /**
   * The news feed settings of the current user: the types they are subscribed to, whether their
   * news feed is served by XTM Hub, whether XTM Hub is connected, and the types XTM Hub provisions.
   */
  public NewsFeedSettings getMyNewsFeedSettings(TxCtx ctx) {
    List<TenantXtmHubRegistration> registrations = registrationsInScope(ctx);
    Set<XtmHubRegistrationStatus> statuses = statusesOf(registrations);
    return new NewsFeedSettings(
        newsFeedItemService.getMySubscribedTypes(),
        isNewsFeedServed(statuses),
        isHubConnected(statuses),
        availableNewsFeedTypes(registrations));
  }

  /**
   * Subscribes the current user to the given news feed types and only those. The preferences only
   * make sense for a tenant registered on XTM Hub, as it is the one that delivers the items.
   *
   * @return the news feed settings of the user once updated
   * @throws ForbiddenException when no tenant in the scope of the request is registered
   */
  public NewsFeedSettings updateMyNewsFeedSettings(
      TxCtx ctx, @NotNull final Collection<NewsFeedType> subscribedTypes) {
    List<TenantXtmHubRegistration> registrations = registrationsInScope(ctx);
    Set<XtmHubRegistrationStatus> statuses = statusesOf(registrations);
    if (!isNewsFeedServed(statuses)) {
      throw new ForbiddenException("The tenant is not registered on XTM Hub");
    }
    return new NewsFeedSettings(
        newsFeedItemService.updateMySubscribedTypes(subscribedTypes),
        true,
        isHubConnected(statuses),
        availableNewsFeedTypes(registrations));
  }

  /** The registrations of the tenants in the scope of the request, read at once. */
  private List<TenantXtmHubRegistration> registrationsInScope(TxCtx ctx) {
    Set<String> tenantIds = TxCtxScopeUtils.tenantIdsFromHTTPCtx(ctx);
    if (tenantIds.isEmpty()) {
      return List.of();
    }
    return tenantXtmHubRegistrationRepository.findByTenantIdIn(tenantIds);
  }

  private Set<XtmHubRegistrationStatus> registrationStatuses(TxCtx ctx) {
    return statusesOf(registrationsInScope(ctx));
  }

  private static Set<XtmHubRegistrationStatus> statusesOf(
      List<TenantXtmHubRegistration> registrations) {
    return registrations.stream()
        .map(TenantXtmHubRegistration::getRegistrationStatus)
        .collect(Collectors.toSet());
  }

  /**
   * The known news feed types XTM Hub provisions for the registrations that serve the news feed,
   * none when no registration in scope does.
   */
  private static List<NewsFeedType> availableNewsFeedTypes(
      List<TenantXtmHubRegistration> registrations) {
    Set<String> types = new LinkedHashSet<>();
    registrations.stream()
        .filter(registration -> servesNewsFeed(registration.getRegistrationStatus()))
        .forEach(registration -> types.addAll(Arrays.asList(availableTypesOf(registration))));
    return NewsFeedUtils.fromHubValues(types);
  }

  private static String[] availableTypesOf(TenantXtmHubRegistration registration) {
    String[] types = registration.getAvailableNewsFeedTypes();
    return types == null ? new String[0] : types;
  }

  /**
   * Whether the news feed is served by XTM Hub, that is when a tenant in the scope of the request
   * is registered (a tenant that lost its connectivity still is).
   */
  private static boolean isNewsFeedServed(Set<XtmHubRegistrationStatus> statuses) {
    return statuses.stream().anyMatch(XtmHubService::servesNewsFeed);
  }

  private static boolean servesNewsFeed(XtmHubRegistrationStatus status) {
    return status == XtmHubRegistrationStatus.REGISTERED
        || status == XtmHubRegistrationStatus.LOST_CONNECTIVITY;
  }

  /**
   * Whether a tenant in the scope of the request is registered and still reaches XTM Hub, unlike
   * {@link #isNewsFeedServed(Set)} that also holds for a tenant that lost its connectivity.
   */
  private static boolean isHubConnected(Set<XtmHubRegistrationStatus> statuses) {
    return statuses.contains(XtmHubRegistrationStatus.REGISTERED);
  }

  public TenantXtmHubRegistration register(
      TxCtx ctx, @NotBlank final String token, final String organizationName) {
    String tenantId = tenantWriteScopeResolver.tenantForWrite(ctx, null);
    User currentUser = userService.currentUser();

    TenantXtmHubRegistration registration = findOrCreateRegistration(tenantId);
    registration.setToken(token);
    registration.setRegistrationDate(LocalDateTime.now());
    registration.setRegistrationStatus(XtmHubRegistrationStatus.REGISTERED);
    registration.setRegistrationUserId(currentUser.getId());
    registration.setRegistrationUserName(currentUser.getNameOrEmail());
    registration.setOrganizationName(truncateOrganizationName(organizationName));
    registration.setLastConnectivityCheck(LocalDateTime.now());
    registration.setConnectivityEmailEligible(true);
    return tenantXtmHubRegistrationRepository.save(registration);
  }

  public void autoRegister(TxCtx ctx, @NotBlank final String token, final String organizationName) {
    PlatformSettings settings = platformSettingsService.findSettings();
    Long usersCount = userService.globalCount();
    String tenantId = tenantWriteScopeResolver.tenantForWrite(ctx, null);
    String tenantName = tenantRepository.findById(tenantId).map(Tenant::getName).orElse(tenantId);
    if (!xtmHubClient.autoRegister(
        token,
        LicenseUtils.computeXtmHubContractLevel(settings.getPlatformLicense()),
        settings.getPlatformId(),
        settings.getPlatformName(),
        settings.getPlatformBaseUrl(),
        settings.getPlatformVersion(),
        tenantId,
        tenantName,
        usersCount)) {
      throw new ResponseStatusException(
          HttpStatus.BAD_GATEWAY, "Failed to register the platform on XtmHub");
    }
    TenantXtmHubRegistration registration = findOrCreateRegistration(tenantId);
    registration.setToken(token);
    registration.setRegistrationDate(LocalDateTime.now());
    registration.setRegistrationStatus(XtmHubRegistrationStatus.REGISTERED);
    registration.setOrganizationName(truncateOrganizationName(organizationName));
    registration.setLastConnectivityCheck(LocalDateTime.now());
    registration.setConnectivityEmailEligible(true);
    tenantXtmHubRegistrationRepository.save(registration);
  }

  public void unregister(TxCtx ctx) {
    tenantXtmHubRegistrationRepository.deleteByTenantId(
        tenantWriteScopeResolver.tenantForWrite(ctx, null));
  }

  public TenantXtmHubRegistration refreshConnectivity(TxCtx ctx) {
    String tenantId = singleTenantScope(ctx, "Refreshing XTM Hub connectivity");
    Optional<TenantXtmHubRegistration> registration =
        tenantXtmHubRegistrationRepository.findByTenantId(tenantId);

    if (registration.isEmpty()) {
      return null;
    }

    PlatformSettings settings = platformSettingsService.findSettings();
    ConnectivityCheckResult checkResult =
        checkConnectivityStatus(settings, registration.get(), tenantId);
    if (checkResult.status() == XtmHubConnectivityStatus.NOT_FOUND) {
      log.warn("Platform was not found on XTM Hub");
      tenantXtmHubRegistrationRepository.deleteByTenantId(tenantId);
      return null;
    }

    return updateRegistrationStatus(registration.get(), checkResult);
  }

  public void refreshConnectivityAllTenants() {
    PlatformSettings settings = platformSettingsService.findSettings();

    List<TenantXtmHubRegistration> registrations =
        tenantTx.execute(
            TxCtx.allTenants(),
            () -> new ArrayList<>(tenantXtmHubRegistrationRepository.findAllByTenantNotDeleted()));

    if (registrations.isEmpty()) {
      return;
    }

    Map<String, TenantRegistrationDetails> tenants = new HashMap<>();
    for (TenantXtmHubRegistration registration : registrations) {
      String tenantId = registration.getTenant().getId();
      String tenantName = registration.getTenant().getName();
      tenants.put(
          tenantId,
          new TenantRegistrationDetails(
              registration.getToken(), tenantSettingsService.buildTenantUrl(tenantId), tenantName));
    }

    Map<String, XtmHubConnectivityResult> hubResults =
        xtmHubClient.refreshRegistrationStatusAllTenants(
            settings.getPlatformId(),
            settings.getPlatformVersion(),
            LicenseUtils.computeXtmHubEdition(settings.getPlatformLicense()),
            tenants);

    List<ConnectivityCheckResult> allCheckResults = new ArrayList<>();
    List<String> tenantsToNotify = new ArrayList<>();

    try {
      tenantTx.forEachTenant(
          tenantId -> {
            if (!tenants.containsKey(tenantId)) {
              return;
            }
            TenantXtmHubRegistration registration =
                tenantXtmHubRegistrationRepository.findByTenantId(tenantId).orElse(null);
            if (registration == null) {
              return;
            }

            XtmHubConnectivityResult hubResult =
                hubResults.getOrDefault(tenantId, XtmHubConnectivityResult.INACTIVE);

            if (hubResult.status() == XtmHubConnectivityStatus.NOT_FOUND) {
              log.warn("Platform was not found on XTM Hub for tenant {}", tenantId);
              tenantXtmHubRegistrationRepository.deleteByTenantId(tenantId);
              return;
            }

            ConnectivityCheckResult checkResult =
                new ConnectivityCheckResult(
                    hubResult.status(),
                    hubResult.commercialModel(),
                    hubResult.organizationName(),
                    parseLastConnectivityCheck(registration),
                    registration);
            updateRegistrationStatus(registration, checkResult);
            allCheckResults.add(checkResult);
            if (shouldNotifyTenantOfConnectivityLoss(checkResult)) {
              tenantsToNotify.add(tenantId);
            }
          });
    } finally {
      notifyTenantsOfConnectivityLoss(tenantsToNotify, tenants);
    }

    handleConnectivityLossNotification(settings, allCheckResults);
  }

  /**
   * Synchronizes the news feed of the platform with XTM Hub: consumes the items the Hub provisioned
   * for the platform, which is one call per run whatever the number of tenants, and applies them to
   * the users' items: new ones are created for the users of the registered tenants, changed ones
   * are updated and deleted ones are removed (see {@link
   * NewsFeedItemService#applyProvisionedItems}). Registered tenants are tried in registration order
   * until one token is accepted.
   *
   * <p>The run ends with the cleanup of the items older than the configured retention (see {@link
   * NewsFeedItemService#cleanOldItems}), whether or not the Hub could be consumed: it only depends
   * on the items the platform holds. Running it at the end of this task rather than as a task of
   * its own is deliberate: the news feed has a single scheduled task.
   *
   * <p>Nothing is thrown: the Hub removes the items it returns, so those of a failed run are not
   * delivered again, and the run must not stop the scheduled task.
   */
  public void syncNewsFeed() {
    try {
      consumeAndApplyNewsFeedItems();
    } catch (Exception e) {
      log.error("The XTM Hub news feed items could not be applied: {}", e.getMessage(), e);
    }
    cleanOldNewsFeedItems();
  }

  private void cleanOldNewsFeedItems() {
    try {
      Optional<Instant> cutoffOrNone = xtmHubCollectorConfig.newsFeedCleanupCutoff(Instant.now());
      if (cutoffOrNone.isEmpty()) {
        log.debug("The news feed retention is too long to have a cutoff, nothing is cleaned");
        return;
      }
      Instant cutoff = cutoffOrNone.get();
      int deleted = newsFeedItemService.cleanOldItems(cutoff);
      if (deleted > 0) {
        log.info("Cleaned {} news feed items created before {}", deleted, cutoff);
      }
    } catch (Exception e) {
      log.error("The old news feed items could not be cleaned: {}", e.getMessage(), e);
    }
  }

  private void consumeAndApplyNewsFeedItems() {
    List<TenantXtmHubRegistration> registrations =
        tenantTx
            .execute(
                TxCtx.allTenants(),
                () ->
                    new ArrayList<>(tenantXtmHubRegistrationRepository.findAllByTenantNotDeleted()))
            .stream()
            .filter(r -> r.getRegistrationStatus() == XtmHubRegistrationStatus.REGISTERED)
            .sorted(
                Comparator.comparing(
                        TenantXtmHubRegistration::getRegistrationDate,
                        Comparator.nullsLast(Comparator.naturalOrder()))
                    .thenComparing(r -> r.getTenant().getId()))
            .toList();
    if (registrations.isEmpty()) {
      log.info("No tenant is registered on XTM Hub, the news feed items are not consumed");
      return;
    }

    Set<String> registeredTenantIds =
        registrations.stream().map(r -> r.getTenant().getId()).collect(Collectors.toSet());
    String platformId = platformSettingsService.findSettings().getPlatformId();
    for (TenantXtmHubRegistration registration : registrations) {
      switch (xtmHubClient.consumeProvisionedNewsFeedItems(registration.getToken(), platformId)) {
        case NewsFeedFetchResult.Fetched fetched -> {
          newsFeedTokensRejectedLogged.set(false);
          saveAvailableNewsFeedTypes(registrations, fetched.payload().availableTypes());
          newsFeedItemService.applyProvisionedItems(fetched.payload().items(), registeredTenantIds);
          return;
        }
        case NewsFeedFetchResult.TokenRejected rejected ->
            log.warn(
                "XTM Hub rejected the registration token of tenant {}, trying the next tenant",
                registration.getTenant().getId());
        case NewsFeedFetchResult.Failed failed -> {
          return;
        }
      }
    }
    if (newsFeedTokensRejectedLogged.compareAndSet(false, true)) {
      log.error("XTM Hub rejected the registration token of every registered tenant");
    }
  }

  /**
   * Stores the news feed types the Hub provisions on the registrations whose users receive the
   * items, those whose stored types differ only, each in the transaction of its tenant. A tenant
   * that cannot be written keeps its previous types and does not stop the others nor the items.
   */
  private void saveAvailableNewsFeedTypes(
      List<TenantXtmHubRegistration> registrations, List<String> availableTypes) {
    String[] types = availableTypes.toArray(String[]::new);
    // As a set: the order the Hub lists them in means nothing, a reordered list is not a change.
    Set<String> typeSet = new HashSet<>(availableTypes);
    for (TenantXtmHubRegistration registration : registrations) {
      if (new HashSet<>(Arrays.asList(availableTypesOf(registration))).equals(typeSet)) {
        continue;
      }
      String tenantId = registration.getTenant().getId();
      try {
        tenantTx.execute(
            TxCtx.forTenant(tenantId),
            () ->
                tenantXtmHubRegistrationRepository
                    .findByTenantId(tenantId)
                    .ifPresent(
                        current -> {
                          current.setAvailableNewsFeedTypes(types);
                          tenantXtmHubRegistrationRepository.save(current);
                        }));
      } catch (Exception e) {
        log.error(
            "Could not store the news feed types XTM Hub provisions for tenant {}: {}",
            tenantId,
            e.getMessage(),
            e);
      }
    }
  }

  private TenantXtmHubRegistration findOrCreateRegistration(String tenantId) {
    return tenantXtmHubRegistrationRepository
        .findByTenantId(tenantId)
        .orElseGet(
            () -> {
              TenantXtmHubRegistration registration = new TenantXtmHubRegistration();
              registration.setTenant(new Tenant(tenantId));
              return registration;
            });
  }

  private ConnectivityCheckResult checkConnectivityStatus(
      PlatformSettings settings, TenantXtmHubRegistration registration, String tenantId) {
    String url = tenantSettingsService.buildTenantUrl(tenantId);
    String tenantName = registration.getTenant().getName();

    XtmHubConnectivityResult hubResult =
        xtmHubClient.refreshRegistrationStatusSingleTenant(
            settings.getPlatformId(),
            settings.getPlatformVersion(),
            LicenseUtils.computeXtmHubEdition(settings.getPlatformLicense()),
            registration.getToken(),
            url,
            tenantId,
            tenantName);

    LocalDateTime lastCheck = parseLastConnectivityCheck(registration);

    return new ConnectivityCheckResult(
        hubResult.status(),
        hubResult.commercialModel(),
        hubResult.organizationName(),
        lastCheck,
        registration);
  }

  public Boolean contactUs(String message) {
    // Deliberately reads the DEFAULT tenant's own registration, regardless of the caller's tenant
    // scope (this endpoint is skipRBAC and callable from any tenant). tenant_xtmhub_registrations
    // is v2-active, so the read must carry its own narrower scope. setScopeOnCurrentTransaction
    // joins the ambient request transaction already opened by the controller (rather than
    // executeNew's REQUIRES_NEW, which would open a second connection unable to see rows written
    // earlier, uncommitted, in this same transaction).
    tenantTx.setScopeOnCurrentTransaction(TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID));
    Optional<TenantXtmHubRegistration> registration =
        tenantXtmHubRegistrationRepository.findByTenantId(Tenant.DEFAULT_TENANT_UUID);
    if (registration.isEmpty()) {
      throw new ResponseStatusException(
          HttpStatus.BAD_REQUEST, "Default tenant is not registered on XtmHub");
    }
    String token = registration.get().getToken();
    String platformId = platformSettingsService.findSettings().getPlatformId();
    return xtmHubClient.contactUs(message, token, platformId);
  }

  private LocalDateTime parseLastConnectivityCheck(TenantXtmHubRegistration registration) {
    LocalDateTime lastCheck = registration.getLastConnectivityCheck();
    return lastCheck != null ? lastCheck : LocalDateTime.now();
  }

  private String singleTenantScope(TxCtx ctx, String operation) {
    Set<String> tenantIds = TxCtxScopeUtils.tenantIdsFromHTTPCtx(ctx);
    if (tenantIds.size() != 1) {
      throw new TenantWriteScopeException(
          operation + " requires a single-tenant scope. Provide an explicit" + " tenant selector.");
    }
    return tenantIds.iterator().next();
  }

  private void handleConnectivityLossNotification(
      PlatformSettings settings, List<ConnectivityCheckResult> checkResults) {
    if (checkResults.isEmpty()) {
      return;
    }

    boolean connectivityRestored =
        checkResults.stream().anyMatch(r -> r.status() == XtmHubConnectivityStatus.ACTIVE);

    if (connectivityRestored) {
      updateEmailNotificationFlag(true);
      return;
    }

    if (shouldSendConnectivityLossEmail(settings, checkResults)) {
      xtmHubEmailService.sendLostConnectivityEmail();
      updateEmailNotificationFlag(false);
    }
  }

  /**
   * The flag is a platform row of the settings table: the scheduled run has no request and no
   * transaction around it, so the write opens its own platform-write one, kept apart from the HTTP
   * and SMTP calls around it.
   */
  private void updateEmailNotificationFlag(boolean shouldSendConnectivityEmail) {
    tenantTx.executeAsPlatformWrite(
        TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
        () -> platformSettingsService.updateXTMHubEmailNotification(shouldSendConnectivityEmail));
  }

  /**
   * Decides inside the tenant's transaction, which also re-arms a tenant that is reachable again.
   * The email itself is sent afterwards, outside every transaction: see {@link
   * #notifyTenantsOfConnectivityLoss}.
   */
  private boolean shouldNotifyTenantOfConnectivityLoss(ConnectivityCheckResult checkResult) {
    TenantXtmHubRegistration registration = checkResult.registration();
    if (checkResult.status() == XtmHubConnectivityStatus.ACTIVE) {
      if (!registration.isConnectivityEmailEligible()) {
        registration.setConnectivityEmailEligible(true);
        tenantXtmHubRegistrationRepository.save(registration);
      }
      return false;
    }

    return registration.isConnectivityEmailEligible()
        && hasConnectivityBeenLostForTooLong(checkResult.lastCheck())
        && xtmHubConfig.getConnectivityEmailEnable();
  }

  /**
   * One tenant at a time: a tenant whose email cannot be sent (no administrator, no email contract)
   * stays eligible for the next run and does not stop the others.
   */
  private void notifyTenantsOfConnectivityLoss(
      List<String> tenantIds, Map<String, TenantRegistrationDetails> tenants) {
    for (String tenantId : tenantIds) {
      try {
        xtmHubEmailService.sendTenantLostConnectivityEmail(tenantId, tenants.get(tenantId).url());
        markTenantNotified(tenantId);
      } catch (RuntimeException e) {
        log.error(
            "The XTM Hub lost connectivity email of tenant {} was not sent: {}",
            tenantId,
            e.getMessage(),
            e);
      }
    }
  }

  private void markTenantNotified(String tenantId) {
    tenantTx.execute(
        TxCtx.forTenant(tenantId),
        () ->
            tenantXtmHubRegistrationRepository
                .findByTenantId(tenantId)
                .ifPresent(
                    registration -> {
                      registration.setConnectivityEmailEligible(false);
                      tenantXtmHubRegistrationRepository.save(registration);
                    }));
  }

  private boolean shouldSendConnectivityLossEmail(
      PlatformSettings settings, List<ConnectivityCheckResult> checkResults) {

    return isEmailNotificationEnabled(settings)
        && checkResults.stream()
            .allMatch(
                r ->
                    r.status() != XtmHubConnectivityStatus.ACTIVE
                        && hasConnectivityBeenLostForTooLong(r.lastCheck()));
  }

  private boolean hasConnectivityBeenLostForTooLong(LocalDateTime lastCheck) {
    return lastCheck.isBefore(LocalDateTime.now().minusHours(CONNECTIVITY_EMAIL_THRESHOLD_HOURS));
  }

  private boolean isEmailNotificationEnabled(PlatformSettings settings) {
    return Boolean.parseBoolean(settings.getXtmHubShouldSendConnectivityEmail())
        && xtmHubConfig.getConnectivityEmailEnable();
  }

  private TenantXtmHubRegistration updateRegistrationStatus(
      TenantXtmHubRegistration registration, ConnectivityCheckResult checkResult) {

    XtmHubRegistrationStatus newStatus =
        checkResult.status() == XtmHubConnectivityStatus.ACTIVE
            ? XtmHubRegistrationStatus.REGISTERED
            : XtmHubRegistrationStatus.LOST_CONNECTIVITY;

    LocalDateTime updatedLastCheck =
        checkResult.status() == XtmHubConnectivityStatus.ACTIVE
            ? LocalDateTime.now()
            : checkResult.lastCheck();

    registration.setRegistrationStatus(newStatus);
    registration.setLastConnectivityCheck(updatedLastCheck);
    // An older or unreachable hub returns no commercial model: keep the last known one.
    if (checkResult.commercialModel() != null) {
      registration.setCommercialModel(checkResult.commercialModel());
    }
    // Same for the organization name: an older or unreachable hub returns none.
    if (checkResult.organizationName() != null) {
      registration.setOrganizationName(truncateOrganizationName(checkResult.organizationName()));
    }

    return tenantXtmHubRegistrationRepository.save(registration);
  }

  /** Encapsulates the result of a connectivity check */
  /** The hub does not bound the name: a longer one would fail the save of the registration. */
  private static String truncateOrganizationName(String organizationName) {
    if (organizationName == null || organizationName.length() <= ORGANIZATION_NAME_MAX_LENGTH) {
      return organizationName;
    }
    return organizationName.substring(0, ORGANIZATION_NAME_MAX_LENGTH);
  }

  private record ConnectivityCheckResult(
      XtmHubConnectivityStatus status,
      XtmHubCommercialModel commercialModel,
      String organizationName,
      LocalDateTime lastCheck,
      TenantXtmHubRegistration registration) {}
}
