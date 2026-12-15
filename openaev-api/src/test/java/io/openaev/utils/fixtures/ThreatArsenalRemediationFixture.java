package io.openaev.utils.fixtures;

import io.openaev.api.threat_arsenal.dto.ThreatArsenalRemediationInput;
import io.openaev.database.model.AssetCriticality;
import io.openaev.database.model.DetectionRemediation;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.guidance.GuidanceReference;
import io.openaev.database.model.guidance.GuidanceStep;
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

  /** An AI-written remediation, which only the server can create. */
  public static ThreatArsenalRemediation createAiRemediation(InjectorContract action) {
    ThreatArsenalRemediation remediation = new ThreatArsenalRemediation();
    remediation.setTenant(action.getTenant());
    remediation.setInjectorContract(action);
    remediation.setTitle(REMEDIATION_TITLE);
    remediation.setAuthor(DetectionRemediation.AUTHOR_RULE.AI);
    return remediation;
  }
}
