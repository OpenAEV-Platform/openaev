package io.openaev.api.asset;

import io.openaev.api.asset.dto.AssetOwnerOutput;
import io.openaev.api.graph.GraphExplorationService;
import io.openaev.database.model.AssetOwner;
import io.openaev.database.model.AssetOwnerKind;
import io.openaev.database.model.Team;
import io.openaev.database.model.User;
import java.util.List;
import org.springframework.stereotype.Component;

/** Maps an {@link AssetOwner} to its output, the owner named. */
@Component
public class AssetOwnerMapper {

  public AssetOwnerOutput toOutput(final AssetOwner owner) {
    return new AssetOwnerOutput(
        owner.getId(),
        owner.getAssetId(),
        owner.getKind(),
        owner.getTargetId(),
        name(owner),
        owner.getRole());
  }

  public List<AssetOwnerOutput> toOutputs(final List<AssetOwner> owners) {
    return owners.stream().map(this::toOutput).toList();
  }

  private static String name(final AssetOwner owner) {
    if (owner.getKind() == AssetOwnerKind.TEAM) {
      Team team = owner.getTeam();
      return team == null ? null : team.getName();
    }
    User user = owner.getUser();
    return GraphExplorationService.personLabel(
        owner.getUserId(),
        user == null ? null : user.getFirstname(),
        user == null ? null : user.getLastname(),
        user == null ? null : user.getEmail());
  }
}
