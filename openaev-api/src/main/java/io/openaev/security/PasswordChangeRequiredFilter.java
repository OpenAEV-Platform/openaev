package io.openaev.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.config.SessionManager;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;

/**
 * Refuses every API call of a session whose user must change its password first, except the ones
 * that change needs. The session is marked at login ({@link SessionManager#requirePasswordChange}),
 * so an API token of the user keeps working.
 */
@RequiredArgsConstructor
public class PasswordChangeRequiredFilter extends OncePerRequestFilter {

  /** Message of the refusal, read by the frontend. */
  public static final String PASSWORD_CHANGE_REQUIRED = "PASSWORD_CHANGE_REQUIRED";

  private static final String API_PREFIX = "/api/";
  private static final String ME = "/api/(tenants/[^/]+/)?me";
  private static final Pattern ALLOWED =
      Pattern.compile(
          "GET "
              + ME
              + "(/tenants)?"
              + "|PUT "
              + ME
              + "/password"
              + "|POST /api/login"
              + "|(GET|POST) /api/reset(/[^/]+)?"
              + "|GET /api/settings/public"
              + "|GET /api/health");

  private final ObjectMapper objectMapper;

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    String path = UrlPathHelper.defaultInstance.getPathWithinApplication(request);
    if (path.startsWith(API_PREFIX)
        && SessionManager.isPasswordChangeRequired(request)
        && !ALLOWED.matcher(request.getMethod() + " " + path).matches()) {
      response.setStatus(HttpServletResponse.SC_FORBIDDEN);
      response.setContentType(MediaType.APPLICATION_JSON_VALUE);
      objectMapper.writeValue(
          response.getOutputStream(), Map.of("message", PASSWORD_CHANGE_REQUIRED));
      return;
    }
    filterChain.doFilter(request, response);
  }
}
