package io.openaev.database.repository;

import io.openaev.database.model.SpringSession;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * The reads of the table Spring Session writes for each HTTP session, and the delete of its expired
 * rows and of its rows older than a given creation time. A session is live while its expiry time
 * lies in the future, as for the session repository. The rules on who may read which session live
 * in {@code SessionService}. The attribute insert of the session store is here too, set through its
 * customizer in {@code SpringSessionConfig}.
 */
public interface SpringSessionRepository extends Repository<SpringSession, String> {

  // Atomic insert-if-absent (ON CONFLICT); attribute rows are not indexed, audited or streamed.
  String CREATE_SESSION_ATTRIBUTE_IF_ABSENT_QUERY =
      """
      INSERT INTO %TABLE_NAME%_ATTRIBUTES (SESSION_PRIMARY_ID, ATTRIBUTE_NAME, ATTRIBUTE_BYTES)
      VALUES (?, ?, ?)
      ON CONFLICT (SESSION_PRIMARY_ID, ATTRIBUTE_NAME) DO NOTHING
      """;

  /** An expired session with the stored bytes of the requested attribute, when present. */
  interface ExpiredSession {
    String getSessionId();

    String getPrincipalName();

    long getCreationTime();

    long getLastAccessTime();

    byte[] getAuthContextBytes();
  }

  /** The select of an expired session row, shared by the queries that end sessions. */
  String SELECT_WITH_ATTRIBUTE =
      "select s.sessionId as sessionId, s.principalName as principalName,"
          + " s.creationTime as creationTime, s.lastAccessTime as lastAccessTime,"
          + " a.bytes as authContextBytes"
          + " from SpringSession s left join SpringSessionAttribute a"
          + " on a.id.sessionPrimaryId = s.primaryId and a.id.attributeName = :attributeName";

  Optional<SpringSession> findBySessionId(String sessionId);

  /** Every live authenticated session, most recent first. */
  @Query(
      "select s from SpringSession s where s.principalName is not null and s.expiryTime > :now"
          + " order by s.creationTime desc")
  List<SpringSession> findLive(@Param("now") long now);

  /** The live sessions of the given users only, most recent first. */
  @Query(
      "select s from SpringSession s where s.principalName in :userIds and s.expiryTime > :now"
          + " order by s.creationTime desc")
  List<SpringSession> findLiveOfUsers(
      @Param("userIds") Collection<String> userIds, @Param("now") long now);

  /** The live authenticated session with the given reference, among every user. */
  @Query(
      "select s from SpringSession s where s.primaryId = :reference"
          + " and s.principalName is not null and s.expiryTime > :now")
  Optional<SpringSession> findLiveByReference(
      @Param("reference") String reference, @Param("now") long now);

  /** The sessions expired before the instant, with the stored attribute of the given name. */
  @Query(SELECT_WITH_ATTRIBUTE + " where s.expiryTime < :before")
  List<ExpiredSession> findExpired(
      @Param("attributeName") String attributeName, @Param("before") long before);

  /** The sessions created before the instant, with the stored attribute of the given name. */
  @Query(SELECT_WITH_ATTRIBUTE + " where s.creationTime < :createdBefore")
  List<ExpiredSession> findOverAge(
      @Param("attributeName") String attributeName, @Param("createdBefore") long createdBefore);

  // Bulk JPQL delete, run in the transaction of the caller: the rows are neither indexed nor
  // streamed (the entity has no listener), so no session side effect is lost; the attributes go
  // by the database cascade.
  @Modifying
  @Query("delete from SpringSession s where s.expiryTime < :before")
  int deleteExpired(@Param("before") long before);

  // Same bulk delete as above, by creation time: no session side effect is lost.
  @Modifying
  @Query("delete from SpringSession s where s.creationTime < :createdBefore")
  int deleteOverAge(@Param("createdBefore") long createdBefore);
}
