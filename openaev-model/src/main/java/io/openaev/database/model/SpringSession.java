package io.openaev.database.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

/**
 * A row of the table Spring Session writes for each HTTP session. The application only reads it
 * (and deletes the expired rows): Spring Session owns every other write, so the entity is immutable
 * and has no setter. The table has no tenant column.
 */
@Entity
@Immutable
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "spring_session")
public class SpringSession {

  /** The primary key of the row: distinct from {@link #sessionId}, unchanged when that one is. */
  @Id
  @Column(name = "primary_id")
  private String primaryId;

  /** The identifier held by the session cookie. */
  @Column(name = "session_id")
  private String sessionId;

  /** Epoch milliseconds. */
  @Column(name = "creation_time")
  private long creationTime;

  /** Epoch milliseconds. */
  @Column(name = "last_access_time")
  private long lastAccessTime;

  /** Epoch milliseconds: the session is live while this instant lies in the future. */
  @Column(name = "expiry_time")
  private long expiryTime;

  @Column(name = "principal_name")
  private String principalName;
}
