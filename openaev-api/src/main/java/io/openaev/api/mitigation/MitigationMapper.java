package io.openaev.api.mitigation;

import io.openaev.api.mitigation.dto.MitigationInput;
import io.openaev.api.mitigation.dto.MitigationOutput;
import io.openaev.database.model.ActionMitigation;
import io.openaev.database.model.Asset;
import io.openaev.database.model.AttackPattern;
import io.openaev.database.model.CollectorMitigation;
import io.openaev.database.model.InjectMitigation;
import io.openaev.database.model.Mitigation;
import io.openaev.database.model.SecurityPlatform;
import java.util.List;
import java.util.Optional;

public class MitigationMapper {

  private MitigationMapper() {}

  public static MitigationOutput toOutput(Mitigation mitigation) {
    String externalId = null;
    String source = null;
    List<String> attackPatternIds = null;
    String assetId = null;
    String type = ActionMitigation.TYPE;
    if (mitigation instanceof CollectorMitigation collector) {
      type = CollectorMitigation.TYPE;
      externalId = collector.getExternalId();
      source = collector.getSource();
      attackPatternIds = collector.getAttackPatterns().stream().map(AttackPattern::getId).toList();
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
        mitigation.getDetails(),
        mitigation.getAuthor(),
        mitigation.isOutdated(),
        mitigation.getBaseCriticality(),
        mitigation.getCriticality(),
        externalId,
        source,
        attackPatternIds,
        assetId,
        mitigation.getUpdatedAt());
  }

  /**
   * Copies the plain fields of the input onto the mitigation. The vendor, the asset and the attack
   * patterns are ids, so they are resolved in the tenant of the mitigation; the author and the
   * criticality are set by the server.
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
    target.setDetails(input.details());
    if (target instanceof CollectorMitigation collector) {
      collector.setExternalId(input.externalId());
      collector.setSource(input.source());
    }
  }
}
