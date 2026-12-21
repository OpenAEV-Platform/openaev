package io.openaev.service.attackpath.ingestion;

import io.openaev.database.model.MarkingDefinition;
import io.openaev.database.model.MarkingPaths;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.PreviewFeatureService;
import io.openaev.service.chaining.ChainingMarkings;
import io.openaev.service.marking_definition.MarkingDefinitionService;
import java.util.List;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Freezes the marking of a step into the level paths its attack-path rows store, one per path
 * ({@link ChainingMarkings#levelPathsOf}, ADR-027), from the definitions as they are when the row
 * is written. An id with no definition left (deleted while the run went on) adds no level, as the
 * scrub of a deleted definition removes it from every marked row. Nothing is frozen while the
 * MARKING feature is off, whatever a step readied before carries.
 */
@Component
@RequiredArgsConstructor
public class AttackPathMarkingLevels {

  private final MarkingDefinitionService markingDefinitionService;
  private final PreviewFeatureService previewFeatureService;

  /**
   * @param marking the marking of the step
   * @return the frozen level paths, empty when unmarked or when the MARKING feature is off
   */
  public List<List<String>> levelsOf(MarkingPaths marking, String tenantId) {
    if (marking.isUnmarked() || !previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING)) {
      return List.of();
    }
    return ChainingMarkings.levelPathsOf(
        markingDefinitionService.findAllByIds(marking.ids(), tenantId).stream()
            .collect(Collectors.toMap(MarkingDefinition::getId, definition -> definition)),
        marking);
  }
}
