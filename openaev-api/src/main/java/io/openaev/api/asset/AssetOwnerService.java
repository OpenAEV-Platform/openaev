package io.openaev.api.asset;

import io.openaev.api.asset.dto.AssetOwnerInput;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Asset;
import io.openaev.database.model.AssetOwner;
import io.openaev.database.model.Team;
import io.openaev.database.model.User;
import io.openaev.database.repository.AssetOwnerRepository;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.service.AssetService;
import io.openaev.service.TeamService;
import io.openaev.service.tenants.TenantUserService;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

/** Owners of assets; a person or a team outside the asset's tenant is refused. */
@Service
@RequiredArgsConstructor
public class AssetOwnerService {

  /** Owners listed for one asset, at most. */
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
    return assetOwnerRepository.findOwnersOfAsset(assetId, FIRST_PAGE);
  }

  /** The assets a person owns or manages, by asset name. */
  public Page<AssetOwner> ownedByUser(String userId, Pageable page) {
    return assetOwnerRepository.findByOwnerUser(userId, page);
  }

  /** The assets a team owns or manages, by asset name; a team out of scope is "not found". */
  public Page<AssetOwner> ownedByTeam(TxCtx ctx, String teamId, Pageable page) {
    teamService.teamInScope(ctx, teamId);
    return assetOwnerRepository.findByOwnerTeam(teamId, page);
  }

  /**
   * Adds the owner once.
   *
   * @return the owner and whether this call created it
   */
  public Added addOwner(TxCtx ctx, String assetId, AssetOwnerInput input) {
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
      return new Added(stored, false);
    }
    AssetOwner owner = new AssetOwner();
    owner.setId(UUID.randomUUID().toString());
    owner.setAssetId(assetId);
    owner.setUserId(byUser ? input.userId() : null);
    owner.setTeamId(byTeam ? input.teamId() : null);
    owner.setRole(input.role());
    AssetOwner saved = assetOwnerRepository.save(owner);
    saved.setAsset(asset);
    saved.setUser(user);
    saved.setTeam(team);
    return new Added(saved, true);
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

  /** An owner, and whether the call created it. */
  public record Added(AssetOwner owner, boolean created) {}
}
