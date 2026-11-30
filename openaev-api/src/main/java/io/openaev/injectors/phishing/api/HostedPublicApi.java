package io.openaev.injectors.phishing.api;

import io.openaev.aop.AccessControl;
import io.openaev.api.custom_domain.CustomDomainService;
import io.openaev.context.TxCtx;
import io.openaev.database.audit.BaseEvent;
import io.openaev.database.model.Base;
import io.openaev.database.model.PhishingLandingPage;
import io.openaev.database.model.PhishingResult;
import io.openaev.injectors.phishing.form.PhishingConfirmInput;
import io.openaev.injectors.phishing.form.PhishingSubmitInput;
import io.openaev.injectors.phishing.response.PhishingLandingPageReader;
import io.openaev.injectors.phishing.service.PhishingTrackingService;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.service.phishing.PhishingLandingPagePublicLookupService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public, unauthenticated endpoints hit by the victim's browser, using a benign, tenant-less URL
 * shape so the address bar and email link read like {@code https://&lt;host&gt;/auth/&lt;token&gt;}
 * rather than exposing the word "phishing" and a duplicated tenant id. Every route is authenticated
 * solely by the opaque, globally-unique per-recipient token: the owning tenant is recovered from
 * the token by {@link #resolveTenantAndAttributeEvents} and passed to every tenant-scoped call as
 * an argument.
 *
 * <p>None of these routes carry a {@code {tenantId}} path segment, so {@code TxCtxArgumentResolver}
 * resolves every {@code ctx} parameter here to {@link TxCtx#missing()}. The routes open no
 * transaction of their own ({@code Propagation.SUPPORTS}): the token lookup and each write run in
 * their own short transaction, one after the other, so a request holds one database connection at a
 * time. A lazy load of {@code phishing_landing_pages} (v2 isolation) must never be touched directly
 * from these methods: {@link #page} and {@link #submit} resolve it explicitly through {@link
 * PhishingLandingPagePublicLookupService}, scoped to the one tenant {@link
 * #resolveTenantAndAttributeEvents} already recovered from the token - same shape as {@code
 * domain-check} below, but narrowed to that single tenant since the token already resolved it.
 *
 * <p>Registered under the {@code /api/hosted/**} prefix that {@code AppSecurityConfig} permits and
 * exempts from CSRF. The legacy {@code /api/phishing/tracking/**} endpoints remain for links in
 * already-sent emails.
 */
@RestController
@RequiredArgsConstructor
public class HostedPublicApi extends RestBehavior {

  public static final String HOSTED_URI = "/api/hosted";

  /** Benign, human-readable path segment used in the victim-facing landing URL. */
  public static final String LANDING_PATH_PREFIX = "auth";

  /**
   * A confirmation arriving sooner than this after the page rendered cannot be a human. The landing
   * page receives this value with its content and waits that long before confirming, so the page
   * and {@link #confirm} can never disagree.
   */
  static final long MIN_HUMAN_DWELL_MS = 800L;

  /** 1x1 transparent GIF returned by the open-tracking pixel. */
  private static final byte[] TRACKING_PIXEL =
      Base64.getDecoder().decode("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7");

  private final PhishingTrackingService phishingTrackingService;
  private final CustomDomainService customDomainService;
  private final PhishingLandingPagePublicLookupService phishingLandingPageLookupService;

  /** Open-tracking pixel embedded (invisibly) in the lure email. */
  @GetMapping(HOSTED_URI + "/o/{token}")
  @Transactional(propagation = Propagation.SUPPORTS)
  @AccessControl(skipRBAC = true)
  public ResponseEntity<byte[]> open(
      TxCtx ctx, @PathVariable String token, HttpServletRequest request) {
    Optional<String> tenantId = resolveTenantAndAttributeEvents(token);
    if (tenantId.isEmpty()) {
      return pixelResponse();
    }
    phishingTrackingService.markOpened(
        TxCtx.forTenant(tenantId.get()), token, clientIp(request), request.getHeader("User-Agent"));
    return pixelResponse();
  }

  /**
   * Serves the sanitized landing page content for the token. Fetching it is not a click by itself
   * (see {@link #confirm}); a fetch identified as an automated probe is only logged, never scored.
   */
  @GetMapping(HOSTED_URI + "/page/{token}")
  @Transactional(propagation = Propagation.SUPPORTS)
  @AccessControl(skipRBAC = true)
  public PhishingLandingPageReader page(
      TxCtx ctx, @PathVariable String token, HttpServletRequest request) {
    Optional<String> tenantId = resolveTenantAndAttributeEvents(token);
    if (tenantId.isEmpty()) {
      return null;
    }
    TxCtx resolved = TxCtx.forTenant(tenantId.get());
    PhishingResult result =
        phishingTrackingService.resolveAndBackfillByToken(resolved, token).orElse(null);
    if (result == null) {
      return null;
    }
    // Id-only access on the lazy proxy: never triggers a DB load (same idiom as MonoIdSerializer),
    // so it is safe to read here even though this request's own scope is TxCtx.missing().
    String landingPageId = result.getLandingPage() == null ? null : result.getLandingPage().getId();
    PhishingLandingPage landingPage =
        phishingLandingPageLookupService.byId(tenantId.get(), landingPageId).orElse(null);
    if (landingPage == null) {
      return null;
    }
    phishingTrackingService.markPageFetched(
        resolved, token, clientIp(request), request.getHeader("User-Agent"));
    return new PhishingLandingPageReader(landingPage, MIN_HUMAN_DWELL_MS);
  }

  /**
   * Called by the landing page once the visitor interacted with it. This, not the page fetch, is
   * what counts as a click: a scanner that renders the page never moves a mouse, scrolls or taps.
   * Signals the page itself flags as automated (webdriver, or a confirmation faster than a human
   * could react) are logged as automated and never scored.
   */
  @PostMapping(HOSTED_URI + "/confirm/{token}")
  @Transactional(propagation = Propagation.SUPPORTS)
  @AccessControl(skipRBAC = true)
  public ResponseEntity<Void> confirm(
      TxCtx ctx,
      @PathVariable String token,
      @RequestBody PhishingConfirmInput input,
      HttpServletRequest request) {
    Optional<String> tenantId = resolveTenantAndAttributeEvents(token);
    if (tenantId.isPresent()) {
      TxCtx resolved = TxCtx.forTenant(tenantId.get());
      String ip = clientIp(request);
      String userAgent = request.getHeader("User-Agent");
      if (input.isWebdriver() || input.getDwellMs() < MIN_HUMAN_DWELL_MS) {
        phishingTrackingService.markBotClicked(resolved, token, ip, userAgent);
      } else {
        phishingTrackingService.markClicked(resolved, token, ip, userAgent);
      }
    }
    return ResponseEntity.noContent().build();
  }

  /** Records the credentials submitted by the victim and returns the configured redirect URL. */
  @PostMapping(HOSTED_URI + "/s/{token}")
  @Transactional(propagation = Propagation.SUPPORTS)
  @AccessControl(skipRBAC = true)
  public Map<String, String> submit(
      TxCtx ctx,
      @PathVariable String token,
      @RequestBody PhishingSubmitInput input,
      HttpServletRequest request) {
    Optional<String> tenantId = resolveTenantAndAttributeEvents(token);
    if (tenantId.isEmpty()) {
      return Collections.singletonMap("redirect_url", null);
    }
    TxCtx resolved = TxCtx.forTenant(tenantId.get());
    PhishingResult result =
        phishingTrackingService.resolveAndBackfillByToken(resolved, token).orElse(null);
    // Id-only access on the lazy proxy: never triggers a DB load (same idiom as MonoIdSerializer),
    // so it is safe to read here even though this request's own scope is TxCtx.missing().
    String landingPageId =
        result == null || result.getLandingPage() == null ? null : result.getLandingPage().getId();
    PhishingLandingPage landingPage =
        phishingLandingPageLookupService.byId(tenantId.get(), landingPageId).orElse(null);
    phishingTrackingService.markSubmitted(
        resolved,
        token,
        submittedFields(input),
        clientIp(request),
        request.getHeader("User-Agent"),
        landingPage);
    String redirectUrl = landingPage != null ? landingPage.getRedirectUrl() : null;
    return Collections.singletonMap("redirect_url", redirectUrl);
  }

  /**
   * Ownership check for a hostname, used by an on-demand-TLS edge (e.g. Caddy {@code on_demand_tls
   * ask}) to decide whether it may obtain a certificate for an inbound custom domain: 200 only for
   * a VERIFIED custom domain, 404 otherwise. No token, no tenant - a pure hostname allow-list gate.
   */
  @GetMapping(HOSTED_URI + "/domain-check")
  @Transactional(propagation = Propagation.SUPPORTS)
  @AccessControl(skipRBAC = true)
  public ResponseEntity<Void> domainCheck(TxCtx ctx, @RequestParam("domain") String domain) {
    return customDomainService.isHostnameVerified(domain)
        ? ResponseEntity.ok().build()
        : ResponseEntity.notFound().build();
  }

  /**
   * Resolves the token's owning tenant. The tracking calls take it as an explicit {@link TxCtx},
   * the landing page lookup as an argument, and the change events of the request are attributed to
   * it: the request names no tenant, and an expectation the tracking flips carries none of its own.
   */
  private Optional<String> resolveTenantAndAttributeEvents(final String token) {
    Optional<String> tenantId = phishingTrackingService.resolveTenantIdByToken(token);
    tenantId.ifPresent(id -> BaseEvent.attributeRequestEventsTo(id, Base.class));
    return tenantId;
  }

  private ResponseEntity<byte[]> pixelResponse() {
    return ResponseEntity.ok()
        .contentType(MediaType.IMAGE_GIF)
        .header("Cache-Control", "no-store, no-cache, must-revalidate, private")
        .body(TRACKING_PIXEL);
  }

  /**
   * Flattens the submitted payload into a single field map: the free-form {@code data} map plus the
   * explicit {@code username} / {@code password} fields (when present). The tracking service
   * resolves the credential out of this map and keeps every field as the completeness record. Blank
   * {@code data} values are dropped so an empty {@code data.username} / {@code data.password} never
   * blocks the non-blank dedicated fields from being captured.
   */
  private Map<String, String> submittedFields(PhishingSubmitInput input) {
    Map<String, String> fields = new LinkedHashMap<>();
    if (input.getData() != null) {
      input
          .getData()
          .forEach(
              (key, value) -> {
                if (value != null && !value.isBlank()) {
                  fields.put(key, value);
                }
              });
    }
    if (input.getUsername() != null && !input.getUsername().isBlank()) {
      fields.putIfAbsent("username", input.getUsername());
    }
    if (input.getPassword() != null && !input.getPassword().isBlank()) {
      fields.putIfAbsent("password", input.getPassword());
    }
    return fields;
  }

  /** Best-effort client IP, honoring a single X-Forwarded-For hop. */
  private String clientIp(HttpServletRequest request) {
    String forwarded = request.getHeader("X-Forwarded-For");
    if (forwarded != null && !forwarded.isBlank()) {
      return forwarded.split(",")[0].trim();
    }
    return request.getRemoteAddr();
  }
}
