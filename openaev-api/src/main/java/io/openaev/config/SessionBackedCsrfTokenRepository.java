package io.openaev.config;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.util.Collections;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.csrf.DeferredCsrfToken;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.web.util.WebUtils;

/**
 * Holds the CSRF token in the HTTP session and sends it to the browser in the {@code XSRF-TOKEN}
 * cookie, so the front end reads the cookie and sends the header.
 *
 * <p>The token is always loaded from the session, never from the request: the cookie only carries
 * it. The token is stored under the session id it is issued for, so a new session id gets a new
 * token. A request holding a session whose cookie does not show the session's token receives the
 * token again. A request without a session gets no token: no session is created for one.
 *
 * <p>Parallel requests of a stored session that holds no token yet all end with the first token
 * stored for it: a new token is written to the session store at once, only when the session holds
 * none, then read back. The request then saves the same attribute with its session, which relies on
 * the attribute insert of {@link SpringSessionConfig} leaving a stored value in place.
 */
public final class SessionBackedCsrfTokenRepository implements CsrfTokenRepository {

  public static final String CSRF_COOKIE_NAME = "XSRF-TOKEN";

  private static final String TOKEN_ATTRIBUTE_PREFIX =
      SessionBackedCsrfTokenRepository.class.getName() + ".CSRF_TOKEN.";

  private final SessionRepository<? extends Session> sessionStore;
  // Spring's cookie format and X-XSRF-TOKEN header are what the front end reads and sends.
  private final CookieCsrfTokenRepository cookieTransport =
      CookieCsrfTokenRepository.withHttpOnlyFalse();

  public SessionBackedCsrfTokenRepository(SessionRepository<? extends Session> sessionStore) {
    this.sessionStore = sessionStore;
    cookieTransport.setCookieName(CSRF_COOKIE_NAME);
  }

  private static String tokenAttribute(String sessionId) {
    return TOKEN_ATTRIBUTE_PREFIX + sessionId;
  }

  @Override
  public CsrfToken generateToken(HttpServletRequest request) {
    return cookieTransport.generateToken(request);
  }

  /** Drops the tokens of earlier ids of the session too. */
  @Override
  public void saveToken(CsrfToken token, HttpServletRequest request, HttpServletResponse response) {
    HttpSession session = request.getSession(false);
    if (session != null) {
      Collections.list(session.getAttributeNames()).stream()
          .filter(name -> name.startsWith(TOKEN_ATTRIBUTE_PREFIX))
          .forEach(session::removeAttribute);
      if (token != null) {
        session.setAttribute(tokenAttribute(session.getId()), token);
      }
    }
    cookieTransport.saveToken(token, request, response);
  }

  @Override
  public CsrfToken loadToken(HttpServletRequest request) {
    HttpSession session = request.getSession(false);
    return session == null
        ? null
        : (CsrfToken) session.getAttribute(tokenAttribute(session.getId()));
  }

  @Override
  public DeferredCsrfToken loadDeferredToken(
      HttpServletRequest request, HttpServletResponse response) {
    return new SessionDeferredCsrfToken(request, response);
  }

  /**
   * The token the stored session holds, after writing {@code candidate} to it when it holds none.
   * {@code candidate} when the session is not stored under that id yet.
   */
  private static <S extends Session> CsrfToken storeIfAbsent(
      SessionRepository<S> sessionStore, String sessionId, CsrfToken candidate) {
    String attribute = tokenAttribute(sessionId);
    S stored = sessionStore.findById(sessionId);
    if (stored != null && stored.getAttribute(attribute) == null) {
      stored.setAttribute(attribute, candidate);
      sessionStore.save(stored);
      stored = sessionStore.findById(sessionId);
    }
    CsrfToken token = stored == null ? null : stored.getAttribute(attribute);
    return token == null ? candidate : token;
  }

  private static boolean carriesToken(HttpServletRequest request, CsrfToken token) {
    Cookie cookie = WebUtils.getCookie(request, CSRF_COOKIE_NAME);
    return cookie != null && token.getToken().equals(cookie.getValue());
  }

  private final class SessionDeferredCsrfToken implements DeferredCsrfToken {

    private final HttpServletRequest request;
    private final HttpServletResponse response;
    private CsrfToken token;
    private boolean generated;

    private SessionDeferredCsrfToken(HttpServletRequest request, HttpServletResponse response) {
      this.request = request;
      this.response = response;
    }

    @Override
    public CsrfToken get() {
      if (token == null) {
        token = loadToken(request);
        generated = token == null;
        HttpSession session = request.getSession(false);
        if (generated && session != null) {
          token = storeIfAbsent(sessionStore, session.getId(), generateToken(request));
          saveToken(token, request, response);
        } else if (generated) {
          token = generateToken(request);
        } else if (!carriesToken(request, token)) {
          cookieTransport.saveToken(token, request, response);
        }
      }
      return token;
    }

    @Override
    public boolean isGenerated() {
      get();
      return generated;
    }
  }
}
