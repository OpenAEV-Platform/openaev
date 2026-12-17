package io.openaev.security;

import io.openaev.config.OpenAEVConfig;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.StringUtils;

/**
 * Decides whether an address saved before an SSO sign-in may be used as the return address once the
 * sign-in completes.
 *
 * <p>Only addresses on the platform itself are accepted: a path relative to the current host, or an
 * absolute http(s) address whose origin (scheme, host, port) is the origin of the current request
 * or of the configured base URL or frontend URL. Anything else falls back to the default target of
 * the handler.
 */
@Slf4j
public final class SsoReturnUrlPolicy {

  private static final String NO_ORIGIN = "(none)";
  private static final int UNDEFINED_PORT = -1;
  private static final int INVALID_PORT = -2;
  private static final int MIN_PORT = 1;
  private static final int MAX_PORT = 65535;
  private static final int DEFAULT_HTTP_PORT = 80;
  private static final int DEFAULT_HTTPS_PORT = 443;

  private SsoReturnUrlPolicy() {}

  public static boolean isAllowed(
      final String target, final HttpServletRequest request, final OpenAEVConfig config) {
    if (!StringUtils.hasText(target)) {
      return false;
    }
    final boolean allowed = evaluate(target, request, config);
    if (!allowed) {
      log.warn(
          "SSO return address ignored: origin {} is not one of {}; check openaev.base-url /"
              + " frontend-url",
          describeOrigin(target),
          platformOrigins(request, config));
    }
    return allowed;
  }

  private static boolean evaluate(
      final String target, final HttpServletRequest request, final OpenAEVConfig config) {
    if (hasForbiddenCharacters(target)) {
      return false;
    }
    final URI uri;
    try {
      uri = new URI(target);
    } catch (URISyntaxException e) {
      return false;
    }
    if (uri.getScheme() == null && uri.getRawAuthority() == null) {
      return target.startsWith("/") && !target.startsWith("//");
    }
    String origin = originOf(uri);
    return origin != null && platformOrigins(request, config).contains(origin);
  }

  /** Only scheme://host:port of a refused address, never its path or query. */
  private static String describeOrigin(final String target) {
    if (hasForbiddenCharacters(target)) {
      return NO_ORIGIN;
    }
    try {
      String origin = originOf(new URI(target));
      return origin != null ? origin : NO_ORIGIN;
    } catch (URISyntaxException e) {
      return NO_ORIGIN;
    }
  }

  private static boolean hasForbiddenCharacters(final String target) {
    for (int i = 0; i < target.length(); i++) {
      char c = target.charAt(i);
      if (c == '\\' || Character.isISOControl(c) || Character.isWhitespace(c)) {
        return true;
      }
    }
    return false;
  }

  private static List<String> platformOrigins(
      final HttpServletRequest request, final OpenAEVConfig config) {
    List<String> origins = new ArrayList<>();
    if (request != null) {
      origins.add(origin(request.getScheme(), request.getServerName(), request.getServerPort()));
    }
    if (config != null) {
      origins.add(originOf(config.getBaseUrl()));
      origins.add(originOf(config.getFrontendUrl()));
    }
    return origins.stream().filter(Objects::nonNull).toList();
  }

  private static String originOf(final String url) {
    if (!StringUtils.hasText(url)) {
      return null;
    }
    try {
      return originOf(new URI(url.trim()));
    } catch (URISyntaxException e) {
      return null;
    }
  }

  private static String originOf(final URI uri) {
    if (uri.getHost() == null || uri.getRawUserInfo() != null) {
      return null;
    }
    return origin(uri.getScheme(), uri.getHost(), uri.getPort());
  }

  private static String origin(final String scheme, final String host, final int port) {
    if (scheme == null || host == null) {
      return null;
    }
    String normalizedScheme = scheme.toLowerCase(Locale.ROOT);
    if (!"http".equals(normalizedScheme) && !"https".equals(normalizedScheme)) {
      return null;
    }
    int effectivePort = effectivePort(normalizedScheme, port);
    if (effectivePort == INVALID_PORT) {
      return null;
    }
    return normalizedScheme + "://" + host.toLowerCase(Locale.ROOT) + ":" + effectivePort;
  }

  /**
   * The port a browser connects to: the default port of the scheme when none is written, the
   * written port when it is in the valid range, and no port at all for an explicit 0 or a value out
   * of range.
   */
  private static int effectivePort(final String scheme, final int port) {
    if (port == UNDEFINED_PORT) {
      return "https".equals(scheme) ? DEFAULT_HTTPS_PORT : DEFAULT_HTTP_PORT;
    }
    if (port >= MIN_PORT && port <= MAX_PORT) {
      return port;
    }
    return INVALID_PORT;
  }
}
