package io.openaev.utils.fixtures;

import io.openaev.api.mitigation.dto.MitigationInput;
import io.openaev.database.model.MitigationControlType;
import io.openaev.database.model.guidance.GuidanceReference;
import io.openaev.database.model.guidance.GuidanceStep;
import io.openaev.database.model.guidance.MitigationContent;
import io.openaev.database.model.guidance.MitigationRule;
import java.util.List;
import java.util.UUID;

public class MitigationInputFixture {

  public static final String DEFAULT_MITIGATION_NAME = "Account Use Policies";
  public static final String DEFAULT_MITIGATION_EXTERNAL_ID = "M1036";
  public static final String DEFAULT_MITIGATION_DESCRIPTION =
      "Configure features related to account use like login attempt lockouts.";

  /** Create input with a unique external ID to avoid constraint conflicts across tests. */
  public static MitigationInput createDefaultMitigationInput() {
    return createMitigationInput(
        "mitigation-" + UUID.randomUUID(), "M-" + UUID.randomUUID().toString().substring(0, 8));
  }

  public static MitigationInput createMitigationInput(String name, String externalId) {
    return collectorInput(name, DEFAULT_MITIGATION_DESCRIPTION, externalId);
  }

  public static MitigationInput createDefaultMitigationUpdateInput() {
    return createMitigationUpdateInput(DEFAULT_MITIGATION_NAME, DEFAULT_MITIGATION_EXTERNAL_ID);
  }

  public static MitigationInput createMitigationUpdateInput(String name, String externalId) {
    return collectorInput(name, null, externalId);
  }

  /** A mitigation written by a person on an action or an inject, with one step and one link. */
  public static MitigationInput createMitigationWriteInput(String name, String assetId) {
    return new MitigationInput(
        name,
        DEFAULT_MITIGATION_DESCRIPTION,
        MitigationControlType.DETECTION,
        null,
        null,
        null,
        null,
        null,
        new MitigationContent(
            null,
            List.of(
                new GuidanceStep(
                    "Turn on process creation logs",
                    null,
                    "auditpol /set /subcategory:\"Process Creation\" /success:enable",
                    GuidanceStep.ChangeRisk.LOW,
                    null)),
            List.of(new MitigationRule("spl", "index=main EventCode=4688")),
            null,
            null,
            null,
            List.of(new GuidanceReference("Audit policy", "https://example.com/audit"))),
        null,
        assetId,
        null,
        null,
        null);
  }

  private static MitigationInput collectorInput(
      String name, String description, String externalId) {
    return new MitigationInput(
        name,
        description,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        externalId,
        "test-collector",
        null);
  }
}
