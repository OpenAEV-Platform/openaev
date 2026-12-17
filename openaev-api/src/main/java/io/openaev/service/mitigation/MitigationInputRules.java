package io.openaev.service.mitigation;

import io.openaev.api.mitigation.dto.MitigationInput;
import io.openaev.rest.exception.BadRequestException;

/**
 * Every kind of mitigation shares one input, so each kind checks it takes only its own fields. A
 * field of another kind is refused rather than dropped: a person must not set the external id a
 * collector matches on, or a later import could overwrite their text.
 */
public final class MitigationInputRules {

  private MitigationInputRules() {}

  /** An action template applies to every host, so it names none. */
  public static void checkAction(MitigationInput input) {
    refuse(input.assetId() != null, "mitigation_asset_id");
    refuseCollectorFields(input);
    requireControlType(input);
  }

  public static void checkInject(MitigationInput input) {
    refuseCollectorFields(input);
    requireControlType(input);
  }

  /** A collector mitigation is matched on its external id and is about no host and no vendor. */
  public static void checkCollector(MitigationInput input) {
    refuse(input.assetId() != null, "mitigation_asset_id");
    refuse(input.securityPlatformId() != null, "mitigation_security_platform");
    if (input.externalId() == null || input.externalId().isBlank()) {
      throw new BadRequestException(
          "mitigation_external_id is required for a collector mitigation");
    }
  }

  private static void refuseCollectorFields(MitigationInput input) {
    refuse(input.externalId() != null, "mitigation_external_id");
    refuse(input.source() != null, "mitigation_source");
    refuse(!input.attackPatternsIds().isEmpty(), "mitigation_attack_patterns");
  }

  private static void requireControlType(MitigationInput input) {
    if (input.controlType() == null) {
      throw new BadRequestException("mitigation_control_type is required");
    }
  }

  private static void refuse(boolean present, String field) {
    if (present) {
      throw new BadRequestException(field + " is not allowed for this kind of mitigation");
    }
  }
}
