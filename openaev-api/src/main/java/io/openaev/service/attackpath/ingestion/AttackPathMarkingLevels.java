package io.openaev.service.attackpath.ingestion;

import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.PreviewFeatureService;
import io.openaev.service.chaining.ChainingMarkings;
import io.openaev.service.marking_definition.MarkingDefinitionService;
import java.util.Collection;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Freezes the marking of a step into the levels its attack-path rows store ({@link
 * ChainingMarkings#levelsOf}), from the definitions as they are when the row is written. An id with
 * no definition left (deleted while the run went on) adds no level, as the scrub of a deleted
 * definition removes it from every marked row. Nothing is frozen while the MARKING feature is off,
 * whatever a step readied before carries.
 */
@Component
@RequiredArgsConstructor
public class AttackPathMarkingLevels {

  private final MarkingDefinitionService markingDefinitionService;
  private final PreviewFeatureService previewFeatureService;

  /**
   * @param markingIds the marking of the step; empty = unmarked
   * @return the frozen levels, empty when unmarked or when the MARKING feature is off
   */
  public String[] levelsOf(Collection<String> markingIds, String tenantId) {
    if (markingIds.isEmpty() || !previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING)) {
      return new String[0];
    }
    return ChainingMarkings.levelsOf(markingDefinitionService.findAllByIds(markingIds, tenantId));
  }
}
