package io.openaev.api.asm.dto;

import io.openaev.database.model.Scenario;
import io.openaev.utils.mapper.ScenarioMapper;

public class AsmCoverageResultMapper {
  private static final ScenarioMapper scenarioMapper = new ScenarioMapper();

  private AsmCoverageResultMapper() {}

  public static AsmCoverageRequestOutput toOutput(Scenario scenario) {
    return AsmCoverageRequestOutput.builder()
        .scenario(scenarioMapper.toScenarioSimple(scenario))
        .build();
  }
}
