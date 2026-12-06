package io.openaev.database.repository;

import io.openaev.annotation.AllowRawJdbc;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/**
 * The reads of the Spring Session table, one method per query. The table belongs to Spring Session,
 * so it is read with plain SQL rather than through a JPA repository. The rules that apply to what
 * is read live in {@code SessionManager}.
 */
@Repository
@AllowRawJdbc(
    reason =
        "reads spring_session and spring_session_attributes only: Spring Session infrastructure"
            + " tables with no tenant_id column, never tenant business data")
public class SpringSessionRepository {

  private static final String LIVE_SESSIONS =
      "SELECT primary_id, session_id, principal_name, creation_time, last_access_time, expiry_time"
          + " FROM spring_session WHERE ";

  private static final String LIVE_ORDER = " AND expiry_time > ? ORDER BY creation_time DESC";

  private static final RowMapper<SessionRow> SESSION_ROW_MAPPER =
      (rs, rowNum) ->
          new SessionRow(
              rs.getString("session_id"),
              rs.getString("primary_id"),
              rs.getString("principal_name"),
              Instant.ofEpochMilli(rs.getLong("creation_time")),
              Instant.ofEpochMilli(rs.getLong("last_access_time")),
              Instant.ofEpochMilli(rs.getLong("expiry_time")));

  /** A live session row: the reference is the primary key of the stored row. */
  public record SessionRow(
      String sessionId,
      String reference,
      String userId,
      Instant createdAt,
      Instant lastAccessAt,
      Instant expiresAt) {}

  /** An expired session row with the stored bytes of the requested attribute, when present. */
  public record ExpiredSessionRow(
      String sessionId,
      String principalName,
      long creationTime,
      long lastAccessTime,
      byte[] authContextBytes) {}

  private final JdbcTemplate jdbcTemplate;

  public SpringSessionRepository(JdbcTemplate jdbcTemplate) {
    this.jdbcTemplate = jdbcTemplate;
  }

  /**
   * Reads the live authenticated sessions of every user, most recent first. A session is live while
   * its expiry time lies in the future, as for the session repository.
   */
  public List<SessionRow> findLiveSessions() {
    return jdbcTemplate.query(
        LIVE_SESSIONS + "principal_name IS NOT NULL" + LIVE_ORDER, SESSION_ROW_MAPPER, now());
  }

  /** Reads the live sessions of the given users only, most recent first. */
  public List<SessionRow> findLiveSessionsOfUsers(Collection<String> userIds) {
    return jdbcTemplate.query(
        LIVE_SESSIONS + "principal_name = ANY(?)" + LIVE_ORDER,
        SESSION_ROW_MAPPER,
        userIds.toArray(String[]::new),
        now());
  }

  /** Reads the live session with the given reference, among the sessions of every user. */
  public List<SessionRow> findLiveSessionByReference(String reference) {
    return jdbcTemplate.query(
        LIVE_SESSIONS + "primary_id = ? AND principal_name IS NOT NULL" + LIVE_ORDER,
        SESSION_ROW_MAPPER,
        reference,
        now());
  }

  /** Reads the live session with the given reference, among the sessions of the given users. */
  public List<SessionRow> findLiveSessionOfUsersByReference(
      String reference, Collection<String> userIds) {
    return jdbcTemplate.query(
        LIVE_SESSIONS + "primary_id = ? AND principal_name = ANY(?)" + LIVE_ORDER,
        SESSION_ROW_MAPPER,
        reference,
        userIds.toArray(String[]::new),
        now());
  }

  /** Reads the sessions expired before the instant, with the stored attribute of the given name. */
  public List<ExpiredSessionRow> findExpiredSessions(String attributeName, long before) {
    return jdbcTemplate.query(
        "SELECT s.session_id, s.creation_time, s.last_access_time, s.principal_name,"
            + " a.attribute_bytes"
            + " FROM spring_session s"
            + " LEFT JOIN spring_session_attributes a"
            + " ON a.session_primary_id = s.primary_id AND a.attribute_name = ?"
            + " WHERE s.expiry_time < ?",
        (rs, rowNum) ->
            new ExpiredSessionRow(
                rs.getString("session_id"),
                rs.getString("principal_name"),
                rs.getLong("creation_time"),
                rs.getLong("last_access_time"),
                rs.getBytes("attribute_bytes")),
        attributeName,
        before);
  }

  private static long now() {
    return Instant.now().toEpochMilli();
  }
}
