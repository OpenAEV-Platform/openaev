package io.openaev.database.repository;

import io.openaev.database.model.AssetOwner;
import io.openaev.database.model.AssetOwnerRole;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** Asset owners; every read joins the asset, so the tenant and marking inspectors scope it. */
@Repository
public interface AssetOwnerRepository
    extends org.springframework.data.repository.Repository<AssetOwner, String> {

  AssetOwner save(AssetOwner owner);

  void delete(AssetOwner owner);

  /** The owners of an asset, people first; a team outside the asset's tenant is never returned. */
  @Query(
      "SELECT o FROM AssetOwner o JOIN FETCH o.asset a LEFT JOIN FETCH o.user u"
          + " LEFT JOIN FETCH o.team t WHERE a.id = :assetId"
          + " AND (o.teamId IS NULL OR t.tenant.id = a.tenant.id)"
          + " ORDER BY CASE WHEN o.userId IS NULL THEN 1 ELSE 0 END,"
          + " u.lastname, u.firstname, u.email, t.name")
  List<AssetOwner> findOwnersOfAsset(@Param("assetId") String assetId, Pageable page);

  /** The ownerships of a person, by asset name. */
  @Query(
      value =
          "SELECT o FROM AssetOwner o JOIN FETCH o.asset a JOIN FETCH o.user u"
              + " WHERE u.id = :userId ORDER BY a.name",
      countQuery =
          "SELECT count(o) FROM AssetOwner o JOIN o.asset a JOIN o.user u WHERE u.id = :userId")
  Page<AssetOwner> findByOwnerUser(@Param("userId") String userId, Pageable page);

  /** The ownerships of a team, by asset name. */
  @Query(
      value =
          "SELECT o FROM AssetOwner o JOIN FETCH o.asset a JOIN FETCH o.team t"
              + " WHERE t.id = :teamId AND t.tenant.id = a.tenant.id ORDER BY a.name",
      countQuery =
          "SELECT count(o) FROM AssetOwner o JOIN o.asset a JOIN o.team t"
              + " WHERE t.id = :teamId AND t.tenant.id = a.tenant.id")
  Page<AssetOwner> findByOwnerTeam(@Param("teamId") String teamId, Pageable page);

  Optional<AssetOwner> findFirstByAssetIdAndRoleAndUserId(
      String assetId, AssetOwnerRole role, String userId);

  Optional<AssetOwner> findFirstByAssetIdAndRoleAndTeamId(
      String assetId, AssetOwnerRole role, String teamId);

  Optional<AssetOwner> findByIdAndAssetId(String id, String assetId);
}
