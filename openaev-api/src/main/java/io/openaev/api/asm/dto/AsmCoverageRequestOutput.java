package io.openaev.api.asm.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.rest.scenario.form.ScenarioSimple;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.NoArgsConstructor;

@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AsmCoverageRequestOutput {
  @JsonProperty("asm_coverage_request_output_scenario")
  private ScenarioSimple scenario;
}
