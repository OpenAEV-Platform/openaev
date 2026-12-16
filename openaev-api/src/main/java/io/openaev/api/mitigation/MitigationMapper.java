package io.openaev.api.mitigation;

import static java.util.Objects.requireNonNullElse;

import io.openaev.api.mitigation.dto.MitigationInput;
import io.openaev.api.mitigation.dto.MitigationOutput;
import io.openaev.database.model.ActionMitigation;
import io.openaev.database.model.Asset;
import io.openaev.database.model.CollectorMitigation;
import io.openaev.database.model.InjectMitigation;
import io.openaev.database.model.Mitigation;
import io.openaev.database.model.SecurityPlatform;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public class MitigationMapper {

  private MitigationMapper() {}

  public static MitigationOutput toOutput(Mitigation mitigation) {
    String externalId = null;
    String assetId = null;
    String type = ActionMitigation.TYPE;
    if (mitigation instanceof CollectorMitigation collector) {
      type = CollectorMitigation.TYPE;
      externalId = collector.getExternalId();
    } else if (mitigation instanceof InjectMitigation inject) {
      type = InjectMitigation.TYPE;
      assetId = Optional.ofNullable(inject.getAsset()).map(Asset::getId).orElse(null);
    }
    return new MitigationOutput(
        mitigation.getId(),
        type,
        mitigation.getName(),
        mitigation.getDescription(),
        mitigation.getControlType(),
        Optional.ofNullable(mitigation.getSecurityPlatform())
            .map(SecurityPlatform::getId)
            .orElse(null),
        mitigation.getPlatform(),
        mitigation.getArchitecture(),
        mitigation.getPrivilege(),
        mitigation.getOsVersion(),
        mitigation.getContent(),
        mitigation.getSteps(),
        mitigation.getReferences(),
        mitigation.getAuthor(),
        mitigation.isOutdated(),
        externalId,
        assetId,
        mitigation.getUpdatedAt());
  }

  /**
   * Copies the plain fields of the input onto the mitigation. The vendor and the asset are ids, so
   * the service resolves them in the tenant of the mitigation; the author is set by the server.
   */
  public static void copyContent(MitigationInput input, Mitigation target) {
    target.setName(input.name());
    target.setDescription(input.description());
    target.setControlType(input.controlType());
    target.setPlatform(input.platform());
    target.setArchitecture(input.architecture());
    target.setPrivilege(input.privilege());
    target.setOsVersion(input.osVersion());
    target.setContent(input.content());
    target.setSteps(new ArrayList<>(requireNonNullElse(input.steps(), List.of())));
    target.setReferences(new ArrayList<>(requireNonNullElse(input.references(), List.of())));
  }
}
