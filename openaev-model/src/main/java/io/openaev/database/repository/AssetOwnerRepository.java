package io.openaev.database.repository;

import io.openaev.database.model.AssetOwner;
import io.openaev.database.model.AssetOwnerRole;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/**
 * Data access of {@link AssetOwner}, private to {@code AssetOwnerService}. Every read joins the
 * asset (and the team to the asset's tenant), so the tenant and marking inspectors scope it and an
 * owner of an asset the caller cannot read is never returned.
 */
@Repository
public interface AssetOwnerRepository extends CrudRepository<AssetOwner, String> {

  /** The people owning an asset, by last name, first name and email. */
  @Query(
      "SELECT o FROM AssetOwner o JOIN FETCH o.asset a JOIN FETCH o.user u"
          + " WHERE a.id = :assetId ORDER BY u.lastname, u.firstname, u.email")
  List<AssetOwner> findUserOwnersOfAsset(@Param("assetId") String assetId, Pageable page);

  /** The teams owning an asset, by name; a team outside the asset's tenant is never returned. */
  @Query(
      "SELECT o FROM AssetOwner o JOIN FETCH o.asset a JOIN FETCH o.team t"
          + " WHERE a.id = :assetId AND t.tenant.id = a.tenant.id ORDER BY t.name")
  List<AssetOwner> findTeamOwnersOfAsset(@Param("assetId") String assetId, Pageable page);

  /** The ownerships of a person, by asset name. */
  @Query(
      "SELECT o FROM AssetOwner o JOIN FETCH o.asset a JOIN FETCH o.user u"
          + " WHERE u.id = :userId ORDER BY a.name")
  List<AssetOwner> findByOwnerUser(@Param("userId") String userId, Pageable page);

  /** The ownerships of a team, by asset name. */
  @Query(
      "SELECT o FROM AssetOwner o JOIN FETCH o.asset a JOIN FETCH o.team t"
          + " WHERE t.id = :teamId AND t.tenant.id = a.tenant.id ORDER BY a.name")
  List<AssetOwner> findByOwnerTeam(@Param("teamId") String teamId, Pageable page);

  Optional<AssetOwner> findFirstByAssetIdAndRoleAndUserId(
      String assetId, AssetOwnerRole role, String userId);

  Optional<AssetOwner> findFirstByAssetIdAndRoleAndTeamId(
      String assetId, AssetOwnerRole role, String teamId);

  Optional<AssetOwner> findByIdAndAssetId(String id, String assetId);
}
