package io.openaev.notification.engine;

import io.openaev.security.ssrf.HostResolver;
import io.openaev.security.ssrf.PublicAddressPolicy;
import io.openaev.security.ssrf.TimeoutHostResolver;
import io.openaev.security.ssrf.TimeoutHostResolver.LookupTimeoutException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Guards webhook notifiers against SSRF: only http(s) URLs targeting public addresses are allowed,
 * with a small allow-list of HTTP verbs. Applied both when a notifier is saved and again at
 * dispatch time (the configuration is raw JSON and could bypass the API-time check).
 *
 * <p>On-premise deployments that legitimately post to internal endpoints can opt out with {@code
 * openaev.notification.webhook-allow-internal-targets}. That switch disables target checking
 * entirely, not only the RFC1918 ranges.
 */
@Component
public class WebhookTargetValidator {

  private static final Set<String> ALLOWED_VERBS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE");

  /** The budget of a host lookup, for this early check and for the connection. */
  static final Duration DNS_LOOKUP_TIMEOUT = Duration.ofSeconds(3);

  /**
   * Lookups running at once, per resolver (an abandoned lookup cannot be interrupted, so the number
   * of lookup threads is bounded). The threads that can dispatch or save a webhook at once are the
   * request threads (Tomcat default 200), the notification engine executor (4) and the Quartz pool
   * (10): 214. The bound is well above that, so it is not the limit in practice; the threads are
   * daemons, started on demand and released after 10 s idle.
   */
  static final int MAX_CONCURRENT_DNS_LOOKUPS = 512;

  private final boolean allowInternalTargets;
  private final HostResolver lookup;

  @Autowired
  public WebhookTargetValidator(
      @Value("${openaev.notification.webhook-allow-internal-targets:false}")
          boolean allowInternalTargets) {
    this(
        allowInternalTargets,
        InetAddress::getAllByName,
        DNS_LOOKUP_TIMEOUT,
        MAX_CONCURRENT_DNS_LOOKUPS);
  }

  /** Visible for tests: they choose the lookup and its budget; it is always bounded. */
  WebhookTargetValidator(
      boolean allowInternalTargets, HostResolver lookup, Duration timeout, int maxLookups) {
    this.allowInternalTargets = allowInternalTargets;
    this.lookup = new TimeoutHostResolver(lookup, timeout, maxLookups);
  }

  /** Whether the opt-in for internal targets is on: the connection then accepts any address. */
  public boolean allowsInternalTargets() {
    return allowInternalTargets;
  }

  /** Validates a webhook URL, throwing {@link IllegalArgumentException} when it is not allowed. */
  public URI validateUrl(String url) {
    URI uri;
    try {
      uri = URI.create(url);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("Webhook notifier url is not a valid URI");
    }
    String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : "";
    if (!"http".equals(scheme) && !"https".equals(scheme)) {
      throw new IllegalArgumentException("Webhook notifier url must be http(s)");
    }
    String host = uri.getHost();
    if (host == null || host.isBlank()) {
      throw new IllegalArgumentException("Webhook notifier url must have a host");
    }
    if (!allowInternalTargets) {
      requirePublicTarget(host);
    }
    return uri;
  }

  /** Validates the webhook HTTP verb, defaulting to POST when blank. */
  public String validateVerb(String verb) {
    String normalized =
        verb == null || verb.isBlank() ? "POST" : verb.trim().toUpperCase(Locale.ROOT);
    if (!ALLOWED_VERBS.contains(normalized)) {
      throw new IllegalArgumentException("Webhook notifier verb must be one of " + ALLOWED_VERBS);
    }
    return normalized;
  }

  private void requirePublicTarget(String host) {
    InetAddress[] addresses;
    try {
      addresses = lookup.resolve(host);
    } catch (LookupTimeoutException e) {
      // A host that cannot be checked in time is refused, on both paths: with a proxy the proxy
      // resolves the host, so this is the only check of the address.
      throw new IllegalArgumentException(
          "Webhook notifier url host could not be checked in time, try again later");
    } catch (UnknownHostException e) {
      // A host that does not exist is not decided here: on the direct path the connection
      // refuses it, and with a proxy the proxy resolves it, as it always did.
      return;
    }
    for (InetAddress address : addresses) {
      if (PublicAddressPolicy.isInternal(address)) {
        throw new IllegalArgumentException(
            "Webhook notifier url resolves to a private or internal address, which is not"
                + " allowed on this platform");
      }
    }
  }
}
