package io.openaev.api.asset;

import io.openaev.api.asset.dto.AssetOwnerOutput;
import io.openaev.api.graph.GraphExplorationService;
import io.openaev.database.model.Asset;
import io.openaev.database.model.AssetOwner;
import io.openaev.database.model.Team;
import io.openaev.database.model.User;
import java.util.List;
import org.springframework.stereotype.Component;

/** Maps an {@link AssetOwner} to its output, the asset and the owner named. */
@Component
public class AssetOwnerMapper {

  public AssetOwnerOutput toOutput(final AssetOwner owner) {
    Asset asset = owner.getAsset();
    User user = owner.getUser();
    Team team = owner.getTeam();
    boolean byUser = owner.getUserId() != null;
    String name =
        byUser
            ? GraphExplorationService.personLabel(
                owner.getUserId(),
                user == null ? null : user.getFirstname(),
                user == null ? null : user.getLastname(),
                user == null ? null : user.getEmail())
            : team == null ? null : team.getName();
    return new AssetOwnerOutput(
        owner.getId(),
        owner.getAssetId(),
        asset == null ? null : asset.getName(),
        byUser ? AssetOwnerOutput.KIND_USER : AssetOwnerOutput.KIND_TEAM,
        owner.getUserId(),
        owner.getTeamId(),
        name,
        owner.getRole(),
        owner.getSource(),
        owner.getCreatedAt());
  }

  public List<AssetOwnerOutput> toOutputs(final List<AssetOwner> owners) {
    return owners.stream().map(this::toOutput).toList();
  }
}
