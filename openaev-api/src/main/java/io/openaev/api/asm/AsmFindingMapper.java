package io.openaev.api.asm;

import io.openaev.api.asm.dto.AsmFindingOutput;
import io.openaev.api.asm.dto.AsmFindingStatus;
import io.openaev.database.model.AsmFinding;
import io.openaev.database.model.Finding;
import java.util.Optional;

public class AsmFindingMapper {

  private AsmFindingMapper() {}

  public static AsmFindingOutput toOutput(AsmFinding asmFinding) {
    Optional<String> findingId = Optional.ofNullable(asmFinding.getFinding()).map(Finding::getId);
    return AsmFindingOutput.builder()
        .id(asmFinding.getId())
        .title(asmFinding.getTitle())
        .severity(asmFinding.getSeverity())
        .type(asmFinding.getType())
        .externalId(asmFinding.getExternalId())
        .externalUri(asmFinding.getExternalUri())
        .lastSeen(asmFinding.getLastSeen())
        .assetId(asmFinding.getAsset().getId())
        .status(findingId.isPresent() ? AsmFindingStatus.VALIDATED : AsmFindingStatus.NOT_VALIDATED)
        .findingId(findingId.orElse(null))
        .build();
  }
}
