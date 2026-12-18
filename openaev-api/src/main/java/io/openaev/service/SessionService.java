package io.openaev.service;

import static io.openaev.service.UserService.USER_IDS_PER_QUERY;

import io.openaev.config.SessionManager;
import io.openaev.context.TxCtx;
import io.openaev.database.model.SpringSession;
import io.openaev.database.raw.RawUserIdentity;
import io.openaev.database.repository.SpringSessionRepository;
import io.openaev.database.repository.SpringSessionRepository.ExpiredSession;
import io.openaev.utils.TxCtxScopeUtils;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.apache.commons.collections4.ListUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What the session screens do: list the live sessions, and kill one session or every session of a
 * user. It also reads and deletes the expired sessions for the cleanup of {@link SessionManager}.
 * The tenant form applies the tenant rule itself: sessions are platform-global (keyed only by user
 * id), so a tenant sees the sessions of the users of the tenants of its scope. The platform form
 * has its own methods and no scope.
 *
 * <p>A session is designated by its reference, the primary key of its stored row: a value of its
 * own, distinct from the identifier held by the session cookie. The session store gives neither the
 * reference nor a listing of every session, which is why the table is read through {@link
 * SpringSessionRepository}.
 */
@Service
@RequiredArgsConstructor
@Transactional(rollbackFor = Exception.class)
public class SessionService {

  /** Sessions with the identity of their owners, keyed by user id. */
  public record SessionsWithOwners(
      List<SpringSession> sessions, Map<String, RawUserIdentity> owners) {}

  private final SpringSessionRepository springSessionRepository;
  private final SessionManager sessionManager;
  private final UserService userService;

  // -- LIST --

  /**
   * Lists the live sessions of the users of the tenants of the request's scope, most recent first.
   * One query per list of {@link UserService#USER_IDS_PER_QUERY} users.
   */
  @Transactional(readOnly = true)
  public SessionsWithOwners listTenantSessions(TxCtx ctx) {
    long now = now();
    return withOwners(
        ListUtils.partition(tenantUserIds(ctx), USER_IDS_PER_QUERY).stream()
            .flatMap(userIds -> springSessionRepository.findLiveOfUsers(userIds, now).stream())
            .sorted(Comparator.comparingLong(SpringSession::getCreationTime).reversed())
            .toList());
  }

  /** Lists the live sessions of a user, none when the user is outside the request's tenants. */
  @Transactional(readOnly = true)
  public SessionsWithOwners listTenantUserSessions(TxCtx ctx, String userId) {
    if (!tenantUserIds(ctx).contains(userId)) {
      return new SessionsWithOwners(List.of(), Map.of());
    }
    return withOwners(springSessionRepository.findLiveOfUsers(List.of(userId), now()));
  }

  /** Lists the live authenticated sessions of every user of the platform. */
  @Transactional(readOnly = true)
  public SessionsWithOwners listPlatformSessions() {
    return withOwners(springSessionRepository.findLive(now()));
  }

  /** The sessions expired before the instant, with the stored attribute of the given name. */
  @Transactional(readOnly = true)
  public List<ExpiredSession> findExpiredSessions(String attributeName, long before) {
    return springSessionRepository.findExpired(attributeName, before);
  }

  /** The sessions created before the instant, with the stored attribute of the given name. */
  @Transactional(readOnly = true)
  public List<ExpiredSession> findOverAgeSessions(String attributeName, long createdBefore) {
    return springSessionRepository.findOverAge(attributeName, createdBefore);
  }

  // -- DELETE --

  /**
   * Kills the session a reference designates among the sessions of the users of the request's
   * tenants. The session is read by its primary key, then its owner is checked against the users of
   * the tenants, so the query size does not grow with the tenants.
   *
   * @return true when the session existed
   */
  public boolean killTenantSession(TxCtx ctx, String reference) {
    if (reference == null || reference.isBlank()) {
      return false;
    }
    Set<String> userIds = new HashSet<>(tenantUserIds(ctx));
    if (userIds.isEmpty()) {
      return false;
    }
    return kill(
        springSessionRepository
            .findLiveByReference(reference, now())
            .filter(session -> userIds.contains(session.getPrincipalName())));
  }

  /**
   * Kills every session of a user of the request's tenants.
   *
   * @return true when the user belongs to one of the request's tenants
   */
  public boolean killTenantUserSessions(TxCtx ctx, String userId) {
    if (!tenantUserIds(ctx).contains(userId)) {
      return false;
    }
    sessionManager.invalidateUserSession(userId);
    return true;
  }

  /**
   * Kills the session a reference designates among every session of the platform.
   *
   * @return true when the session existed
   */
  public boolean killPlatformSession(String reference) {
    if (reference == null || reference.isBlank()) {
      return false;
    }
    return kill(springSessionRepository.findLiveByReference(reference, now()));
  }

  /** Kills every session of a user of the platform. */
  public void killPlatformUserSessions(String userId) {
    sessionManager.invalidateUserSession(userId);
  }

  /** Deletes the sessions expired before the instant, in the transaction of the caller. */
  public int deleteExpiredSessions(long before) {
    return springSessionRepository.deleteExpired(before);
  }

  /** Deletes the sessions created before the instant, in the transaction of the caller. */
  public int deleteOverAgeSessions(long createdBefore) {
    return springSessionRepository.deleteOverAge(createdBefore);
  }

  // -- SCOPE --

  /** The users of the tenants of the request's scope. */
  private List<String> tenantUserIds(TxCtx ctx) {
    return userService.findUserIdsInTenants(TxCtxScopeUtils.tenantIdsFromHTTPCtx(ctx));
  }

  private SessionsWithOwners withOwners(List<SpringSession> sessions) {
    List<String> userIds =
        sessions.stream().map(SpringSession::getPrincipalName).distinct().toList();
    Map<String, RawUserIdentity> owners =
        userService.findUserIdentities(userIds).stream()
            .collect(Collectors.toMap(RawUserIdentity::getUser_id, Function.identity()));
    return new SessionsWithOwners(sessions, owners);
  }

  private boolean kill(Optional<SpringSession> session) {
    return session
        .map(found -> sessionManager.invalidateSession(found.getSessionId()))
        .orElse(false);
  }

  private static long now() {
    return Instant.now().toEpochMilli();
  }
}
