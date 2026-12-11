package io.openaev.xtmhub;

import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.UserRepository;
import io.openaev.rest.settings.response.PlatformSettings;
import io.openaev.service.MailingService;
import io.openaev.service.PlatformEmailLayout;
import io.openaev.service.PlatformSettingsService;
import java.util.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
@Slf4j
public class XtmHubEmailService {
  private static final String EMAIL_SUBJECT =
      "Action Required: Re-register OpenAEV Platform Due to Lost Connectivity with XTM Hub";

  private final UserRepository userRepository;
  private final MailingService mailingService;
  private final PlatformSettingsService platformSettingsService;
  private final PlatformEmailLayout platformEmailLayout;
  private final TenantScopedTransaction tenantTx;

  public void sendLostConnectivityEmail() {
    List<User> administrators = findPlatformAdmins();
    if (administrators.isEmpty()) {
      log.error("No platform administrators found to send XTM Hub lost connectivity email");
      throw new RuntimeException(
          "No platform administrators found to send lost connectivity email");
    }

    try {
      // Background scheduled path (no ambient transaction, no v2 scope): sendEmail resolves the
      // tenant-scoped injectors table for the email notifier. This notification is platform-wide
      // (sent to platform admins), so it uses the platform default tenant's email integration and
      // theme.
      tenantTx.execute(
          TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
          () ->
              mailingService.sendEmail(
                  EMAIL_SUBJECT, buildEmailBody(Tenant.DEFAULT_TENANT_UUID), administrators));
      log.info(
          "XTM Hub lost connectivity email sent to {} platform administrators",
          administrators.size());
    } catch (Exception e) {
      log.error("Failed to send lost connectivity email: {}", e.getMessage(), e);
      throw new RuntimeException(e);
    }
  }

  public void sendTenantLostConnectivityEmail(String tenantId, String tenantUrl) {

    List<User> administrators = findTenantAdmins(tenantId);
    if (administrators.isEmpty()) {
      log.error(
          "No tenant administrators found to send XTM Hub lost connectivity email for tenant {}",
          tenantId);
      throw new RuntimeException("No tenant administrators found to send lost connectivity email");
    }

    try {
      // Called outside any transaction: MailingService reads the email contract of the tenant it
      // is given, and the layout its theme, both tenant-scoped, so the send runs in a short
      // transaction scoped to it.
      tenantTx.execute(
          TxCtx.forTenant(tenantId),
          () ->
              mailingService.sendEmail(
                  EMAIL_SUBJECT, buildEmailBody(tenantId, tenantUrl), administrators, tenantId));
      log.info(
          "XTM Hub lost connectivity email sent to {} tenant administrators for tenant {}",
          administrators.size(),
          tenantId);
    } catch (Exception e) {
      log.error(
          "Failed to send tenant lost connectivity email for tenant {}: {}",
          tenantId,
          e.getMessage(),
          e);
      throw new RuntimeException(e);
    }
  }

  private String buildEmailBody(String tenantId) {
    PlatformSettings settings = platformSettingsService.findSettings();
    return buildEmailBody(tenantId, settings.getPlatformBaseUrl());
  }

  private String buildEmailBody(String tenantId, String url) {
    PlatformSettings settings = platformSettingsService.findSettings();
    return platformEmailLayout.render(tenantId, settings.getPlatformName(), createBodyContent(url));
  }

  private String createBodyContent(String baseUrl) {
    return String.format(
        """
      <p>We wanted to inform you that the connectivity between OpenAEV and the XTM Hub has been lost.
      As a result, the integration is currently inactive.</p>
      <p>To restore the functionality, please navigate to the <strong>Settings</strong> section and
      re-initiate the registration process for the OpenAEV platform. This will re-establish the
      connection and allow continued use of the integrated features.</p>
      <p>If you need assistance during the process, don't hesitate to reach out.</p>
      <p>
        <a href="%s">Access OpenAEV</a><br />
        Best,<br />
        Filigran Team<br />
      </p>
      """,
        baseUrl);
  }

  /**
   * Runs outside any transaction, on the scheduler thread. The roles joined by the lookup are read
   * through the statement inspector, which returns the platform roles and those of the tenants in
   * the transaction's scope only: scoped to the tenant, the lookup reads that tenant's roles and
   * the platform's, never another tenant's.
   */
  private List<User> findTenantAdmins(String tenantId) {
    return tenantTx.executeReadOnly(
        TxCtx.forTenant(tenantId),
        () ->
            userRepository.findTenantAdministrators(
                tenantId, List.of(Capability.MANAGE_TENANT_SETTINGS, Capability.BYPASS)));
  }

  /**
   * Platform administrators hold their capabilities through platform groups and platform roles,
   * which are read in any scope: the platform default tenant carries the scope, as for the send of
   * the platform email.
   */
  private List<User> findPlatformAdmins() {
    return tenantTx.executeReadOnly(
        TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
        () ->
            userRepository.findPlatformAdministrators(
                List.of(Capability.MANAGE_PLATFORM_SETTINGS, Capability.BYPASS)));
  }
}
