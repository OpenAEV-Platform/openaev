package io.openaev.utils.fixtures;

import io.openaev.api.threat_arsenal.dto.ThreatArsenalRemediationInput;
import io.openaev.database.model.AssetCriticality;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.guidance.GuidanceAuthor;
import io.openaev.database.model.guidance.GuidanceReference;
import io.openaev.database.model.guidance.GuidanceStep;
import io.openaev.database.model.remediation.RemediationPatchStatus;
import io.openaev.database.model.remediation.ThreatArsenalRemediation;
import java.util.List;

public class ThreatArsenalRemediationFixture {

  public static final String REMEDIATION_TITLE = "Apply the vendor patch";

  public static ThreatArsenalRemediationInput createDefaultRemediationInput() {
    return new ThreatArsenalRemediationInput(
        REMEDIATION_TITLE,
        "Install the security update that fixes the weakness",
        "One reboot",
        "Uninstall the update",
        RemediationPatchStatus.PATCH,
        null,
        List.of("Admin rights"),
        List.of(
            new GuidanceStep(
                "Install the update",
                "Run the vendor installer",
                "apt-get install --only-upgrade openssl",
                GuidanceStep.ChangeRisk.LOW,
                "Patch release only")),
        List.of(new GuidanceReference("Vendor advisory", "https://example.com/advisory")),
        AssetCriticality.HIGH);
  }

  public static final String NO_PATCH_REASON = "The action abuses a normal feature of the system";

  public static ThreatArsenalRemediationInput createNoPatchRemediationInput() {
    return withPatchStatus(RemediationPatchStatus.NO_PATCH, NO_PATCH_REASON);
  }

  /** The default remediation with another patch status and reason, valid or not. */
  public static ThreatArsenalRemediationInput withPatchStatus(
      RemediationPatchStatus patchStatus, String noPatchReason) {
    ThreatArsenalRemediationInput input = createDefaultRemediationInput();
    return new ThreatArsenalRemediationInput(
        input.title(),
        input.summary(),
        input.impact(),
        input.rollback(),
        patchStatus,
        noPatchReason,
        input.prerequisites(),
        input.steps(),
        input.references(),
        input.baseCriticality());
  }

  /** An AI-written remediation, which only the server can create. */
  public static ThreatArsenalRemediation createAiRemediation(InjectorContract action) {
    ThreatArsenalRemediation remediation = new ThreatArsenalRemediation();
    remediation.setTenant(action.getTenant());
    remediation.setInjectorContract(action);
    remediation.setTitle(REMEDIATION_TITLE);
    remediation.setAuthor(GuidanceAuthor.AI);
    return remediation;
  }
}
