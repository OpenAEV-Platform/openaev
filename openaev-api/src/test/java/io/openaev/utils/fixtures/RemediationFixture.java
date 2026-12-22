package io.openaev.utils.fixtures;

import io.openaev.api.threat_arsenal.dto.ThreatArsenalRemediationInput;
import io.openaev.database.model.AssetCriticality;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.guidance.GuidanceAuthor;
import io.openaev.database.model.guidance.GuidanceContent;
import io.openaev.database.model.guidance.GuidanceReference;
import io.openaev.database.model.guidance.GuidanceStep;
import io.openaev.database.model.remediation.Remediation;
import io.openaev.database.model.remediation.RemediationPatchStatus;
import java.util.List;

public class RemediationFixture {

  public static final String REMEDIATION_TITLE = "Apply the vendor patch";

  public static ThreatArsenalRemediationInput createDefaultRemediationInput() {
    return new ThreatArsenalRemediationInput(
        REMEDIATION_TITLE,
        RemediationPatchStatus.PATCH,
        null,
        new GuidanceContent(
            "Install the security update that fixes the weakness",
            List.of(
                new GuidanceStep(
                    "Install the update",
                    "Run the vendor installer",
                    "apt-get install --only-upgrade openssl",
                    GuidanceStep.ChangeRisk.LOW,
                    "Patch release only")),
            null,
            List.of("Admin rights"),
            "One reboot",
            "Uninstall the update",
            List.of(new GuidanceReference("Vendor advisory", "https://example.com/advisory"))),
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
        input.title(), patchStatus, noPatchReason, input.content(), input.baseCriticality());
  }

  /** The default remediation with another content, valid or not. */
  public static ThreatArsenalRemediationInput withContent(GuidanceContent content) {
    ThreatArsenalRemediationInput input = createDefaultRemediationInput();
    return new ThreatArsenalRemediationInput(
        input.title(),
        input.patchStatus(),
        input.noPatchReason(),
        content,
        input.baseCriticality());
  }

  public static ThreatArsenalRemediationInput withTitle(String title) {
    ThreatArsenalRemediationInput input = createDefaultRemediationInput();
    return new ThreatArsenalRemediationInput(
        title,
        input.patchStatus(),
        input.noPatchReason(),
        input.content(),
        input.baseCriticality());
  }

  /** An AI-written remediation, which only the server can create. */
  public static Remediation createAiRemediation(InjectorContract action) {
    Remediation remediation = new Remediation();
    remediation.setTenant(action.getTenant());
    remediation.setInjectorContract(action);
    remediation.setTitle(REMEDIATION_TITLE);
    remediation.setAuthor(GuidanceAuthor.AI);
    return remediation;
  }
}
