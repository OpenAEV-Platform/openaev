package io.openaev.rest.session;

import io.openaev.database.model.SpringSession;
import io.openaev.database.raw.RawUserIdentity;
import io.openaev.rest.session.response.SessionOutput;
import io.openaev.service.SessionService.SessionsWithOwners;
import java.time.Instant;
import java.util.List;

public class SessionMapper {

  private SessionMapper() {}

  public static List<SessionOutput> toSessionOutputs(final SessionsWithOwners listing) {
    return listing.sessions().stream()
        .map(session -> toSessionOutput(session, listing.owners().get(session.getPrincipalName())))
        .toList();
  }

  private static SessionOutput toSessionOutput(SpringSession session, RawUserIdentity owner) {
    return SessionOutput.builder()
        .sessionReference(session.getPrimaryId())
        .userId(session.getPrincipalName())
        .userName(owner == null ? null : owner.getUser_name())
        .createdAt(Instant.ofEpochMilli(session.getCreationTime()))
        .lastAccessAt(Instant.ofEpochMilli(session.getLastAccessTime()))
        .expiresAt(Instant.ofEpochMilli(session.getExpiryTime()))
        .build();
  }
}
