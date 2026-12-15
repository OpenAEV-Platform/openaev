package io.openaev.api.threat_arsenal;

import static java.util.Objects.requireNonNullElse;

import io.openaev.api.threat_arsenal.dto.ThreatArsenalRemediationInput;
import io.openaev.api.threat_arsenal.dto.ThreatArsenalRemediationOutput;
import io.openaev.database.model.AssetCriticality;
import io.openaev.database.model.remediation.RemediationPatchStatus;
import io.openaev.database.model.remediation.ThreatArsenalRemediation;
import java.util.ArrayList;
import java.util.List;

public class ThreatArsenalRemediationMapper {

  private ThreatArsenalRemediationMapper() {}

  public static ThreatArsenalRemediationOutput toOutput(ThreatArsenalRemediation remediation) {
    return new ThreatArsenalRemediationOutput(
        remediation.getId(),
        remediation.getTitle(),
        remediation.getSummary(),
        remediation.getImpact(),
        remediation.getRollback(),
        remediation.getPatchStatus(),
        remediation.getNoPatchReason(),
        remediation.getPrerequisites(),
        remediation.getSteps(),
        remediation.getReferences(),
        remediation.getBaseCriticality(),
        remediation.getAuthor(),
        remediation.getUpdatedAt());
  }

  /** Copies the content of the input onto the remediation. The author is left as it is. */
  public static void copyContent(
      ThreatArsenalRemediationInput input, ThreatArsenalRemediation target) {
    target.setTitle(input.title());
    target.setSummary(input.summary());
    target.setImpact(input.impact());
    target.setRollback(input.rollback());
    target.setPatchStatus(requireNonNullElse(input.patchStatus(), RemediationPatchStatus.PATCH));
    target.setNoPatchReason(input.noPatchReason());
    target.setPrerequisites(new ArrayList<>(requireNonNullElse(input.prerequisites(), List.of())));
    target.setSteps(new ArrayList<>(requireNonNullElse(input.steps(), List.of())));
    target.setReferences(new ArrayList<>(requireNonNullElse(input.references(), List.of())));
    target.setBaseCriticality(
        requireNonNullElse(input.baseCriticality(), AssetCriticality.UNKNOWN));
  }

  /** Copies the content of one remediation onto another. The author is left as it is. */
  public static void copyContent(ThreatArsenalRemediation source, ThreatArsenalRemediation target) {
    target.setTitle(source.getTitle());
    target.setSummary(source.getSummary());
    target.setImpact(source.getImpact());
    target.setRollback(source.getRollback());
    target.setPatchStatus(source.getPatchStatus());
    target.setNoPatchReason(source.getNoPatchReason());
    target.setPrerequisites(new ArrayList<>(source.getPrerequisites()));
    target.setSteps(new ArrayList<>(source.getSteps()));
    target.setReferences(new ArrayList<>(source.getReferences()));
    target.setBaseCriticality(source.getBaseCriticality());
  }
}
