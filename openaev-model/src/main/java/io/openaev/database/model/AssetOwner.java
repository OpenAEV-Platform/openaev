package io.openaev.database.model;

import io.openaev.database.audit.Auditable;
import io.openaev.database.audit.AuditableListener;
import jakarta.persistence.*;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

/** A person or a team owning an asset; exactly one of the user and the team is set. */
@Getter
@Setter
@Entity
@Table(name = "assets_owners")
@EntityListeners(AuditableListener.class)
public class AssetOwner implements Auditable {

  @Id
  @Column(name = "asset_owner_id")
  private String id;

  @Column(name = "asset_id", nullable = false)
  private String assetId;

  @Column(name = "asset_owner_user_id")
  private String userId;

  @Column(name = "asset_owner_team_id")
  private String teamId;

  @Column(name = "asset_owner_role", nullable = false)
  @Enumerated(EnumType.STRING)
  private AssetOwnerRole role;

  @Column(name = "asset_owner_created_at", updatable = false)
  private Instant createdAt;

  @Column(name = "asset_owner_updated_at")
  private Instant updatedAt;

  // Read-only views of the id columns, so a read names the asset and the owner in one query.
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "asset_id", insertable = false, updatable = false)
  private Asset asset;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "asset_owner_user_id", insertable = false, updatable = false)
  private User user;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "asset_owner_team_id", insertable = false, updatable = false)
  private Team team;

  public AssetOwnerKind getKind() {
    return userId != null ? AssetOwnerKind.USER : AssetOwnerKind.TEAM;
  }

  public String getTargetId() {
    return userId != null ? userId : teamId;
  }
}
