package io.openaev.utils.fixtures;

import io.openaev.database.model.AsmFinding;
import io.openaev.database.model.AsmFindingType;
import io.openaev.database.model.AsmSeverity;

public class AsmFindingFixture {
  public static AsmFinding getDefaultAsmFinding() {
    AsmFinding finding = new AsmFinding();
    finding.setType(AsmFindingType.CVE);
    finding.setTitle("A vulnerability title");
    finding.setDescription("A critical vuln here");
    finding.setSeverity(AsmSeverity.CRITICAL);
    return finding;
  }

  public static AsmFinding getAsmFindingWithExternalId(String externalId) {
    AsmFinding finding = getDefaultAsmFinding();
    finding.setExternalId(externalId);
    return finding;
  }
}
