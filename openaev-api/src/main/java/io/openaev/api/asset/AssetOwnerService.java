package io.openaev.api.asset;

import io.openaev.api.asset.dto.AssetOwnerInput;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Asset;
import io.openaev.database.model.AssetOwner;
import io.openaev.database.model.AssetOwnerRole;
import io.openaev.database.model.AssetRelationSource;
import io.openaev.database.model.Team;
import io.openaev.database.model.User;
import io.openaev.database.repository.AssetOwnerRepository;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.service.AssetService;
import io.openaev.service.TeamService;
import io.openaev.service.tenants.TenantUserService;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

/**
 * Owners of assets: a person or a team, as business owner ({@link AssetOwnerRole#OWNED_BY}) or
 * technical owner ({@link AssetOwnerRole#MANAGED_BY}), several per asset.
 *
 * <p>{@code assets_owners} has no tenant column: every read and write goes through the asset, whose
 * reads the tenant and marking inspectors scope, so an asset the caller cannot read is "not found".
 * A team must belong to the asset's tenant (read in the request's scope) and a person must be a
 * member of it; anything else is refused, so an owner never reaches across tenants. The asset, the
 * team and the membership are asked to their own services; only the owner rows are read here.
 */
@Service
@RequiredArgsConstructor
public class AssetOwnerService {

  /** Owners listed for one asset, or assets listed for one owner, at most. */
  static final int MAX_OWNERS = 500;

  private static final Pageable FIRST_PAGE = PageRequest.of(0, MAX_OWNERS);

  private static final String NOT_A_MEMBER = "The person is not a member of the asset's tenant";

  private final AssetOwnerRepository assetOwnerRepository;
  private final AssetService assetService;
  private final TeamService teamService;
  private final TenantUserService tenantUserService;

  /** The owners of an asset: people first, then teams, each by name. */
  public List<AssetOwner> owners(String assetId) {
    assetService.asset(assetId);
    return Stream.concat(
            assetOwnerRepository.findUserOwnersOfAsset(assetId, FIRST_PAGE).stream(),
            assetOwnerRepository.findTeamOwnersOfAsset(assetId, FIRST_PAGE).stream())
        .limit(MAX_OWNERS)
        .toList();
  }

  /** The assets a person owns or manages, by asset name. */
  public List<AssetOwner> ownedByUser(String userId) {
    return assetOwnerRepository.findByOwnerUser(userId, FIRST_PAGE);
  }

  /** The assets a team owns or manages, by asset name; a team out of scope is "not found". */
  public List<AssetOwner> ownedByTeam(TxCtx ctx, String teamId) {
    teamService.teamInScope(ctx, teamId);
    return assetOwnerRepository.findByOwnerTeam(teamId, FIRST_PAGE);
  }

  /** Adds the owner once: adding it again returns the stored owner, its source kept. */
  public AssetOwner addOwner(TxCtx ctx, String assetId, AssetOwnerInput input) {
    boolean byUser = input.userId() != null && !input.userId().isBlank();
    boolean byTeam = input.teamId() != null && !input.teamId().isBlank();
    if (byUser == byTeam) {
      throw new BadRequestException("An owner is either a person or a team");
    }
    Asset asset = assetService.asset(assetId);
    String tenantId = asset.getTenant().getId();
    User user = null;
    Team team = null;
    if (byUser) {
      user =
          tenantUserService.findMembers(tenantId, List.of(input.userId())).stream()
              .findFirst()
              .orElseThrow(() -> new BadRequestException(NOT_A_MEMBER));
    } else {
      team = teamService.teamInScope(ctx, input.teamId());
      if (!tenantId.equals(team.getTenant().getId())) {
        throw new BadRequestException("The team must belong to the asset's tenant");
      }
    }
    AssetOwner stored =
        (byUser
                ? assetOwnerRepository.findFirstByAssetIdAndRoleAndUserId(
                    assetId, input.role(), input.userId())
                : assetOwnerRepository.findFirstByAssetIdAndRoleAndTeamId(
                    assetId, input.role(), input.teamId()))
            .orElse(null);
    if (stored != null) {
      return stored;
    }
    AssetOwner owner = new AssetOwner();
    owner.setId(UUID.randomUUID().toString());
    owner.setAssetId(assetId);
    owner.setUserId(byUser ? input.userId() : null);
    owner.setTeamId(byTeam ? input.teamId() : null);
    owner.setRole(input.role());
    owner.setSource(input.source() == null ? AssetRelationSource.MANUAL : input.source());
    owner.setCreatedAt(Instant.now());
    AssetOwner saved = assetOwnerRepository.save(owner);
    saved.setAsset(asset);
    saved.setUser(user);
    saved.setTeam(team);
    return saved;
  }

  /** Removes one owner of the asset; an owner of another asset, or none, is "not found". */
  public void deleteOwner(String assetId, String ownerId) {
    assetService.asset(assetId);
    AssetOwner owner =
        assetOwnerRepository
            .findByIdAndAssetId(ownerId, assetId)
            .orElseThrow(() -> new ElementNotFoundException("Asset owner not found"));
    assetOwnerRepository.delete(owner);
  }
}
