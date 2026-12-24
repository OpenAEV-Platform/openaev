package io.openaev.api.threat_arsenal;

import static java.util.Objects.requireNonNullElse;

import io.openaev.api.threat_arsenal.dto.ThreatArsenalRemediationInput;
import io.openaev.api.threat_arsenal.dto.ThreatArsenalRemediationOutput;
import io.openaev.database.model.AssetCriticality;
import io.openaev.database.model.guidance.GuidanceContent;
import io.openaev.database.model.remediation.Remediation;
import io.openaev.database.model.remediation.RemediationPatchStatus;

public class ThreatArsenalRemediationMapper {

  private ThreatArsenalRemediationMapper() {}

  public static ThreatArsenalRemediationOutput toOutput(Remediation remediation) {
    return new ThreatArsenalRemediationOutput(
        remediation.getId(),
        remediation.getTitle(),
        remediation.getPatchStatus(),
        remediation.getNoPatchReason(),
        remediation.getContent(),
        remediation.getBaseCriticality(),
        remediation.getAuthor(),
        remediation.isOutdated(),
        remediation.getUpdatedAt());
  }

  /** Copies the content of the input onto the remediation. Author and outdated are left as is. */
  public static void copyContent(ThreatArsenalRemediationInput input, Remediation target) {
    target.setTitle(input.title());
    target.setPatchStatus(requireNonNullElse(input.patchStatus(), RemediationPatchStatus.PATCH));
    // A blank reason is no reason: the database check treats only spaces as blank.
    target.setNoPatchReason(
        input.noPatchReason() == null || input.noPatchReason().isBlank()
            ? null
            : input.noPatchReason());
    target.setContent(requireNonNullElse(input.content(), GuidanceContent.empty()));
    target.setBaseCriticality(
        requireNonNullElse(input.baseCriticality(), AssetCriticality.UNKNOWN));
  }

  /** Copies the content of one remediation onto another. Author and outdated are left as is. */
  public static void copyContent(Remediation source, Remediation target) {
    target.setTitle(source.getTitle());
    target.setPatchStatus(source.getPatchStatus());
    target.setNoPatchReason(source.getNoPatchReason());
    target.setContent(source.getContent());
    target.setBaseCriticality(source.getBaseCriticality());
  }
}
