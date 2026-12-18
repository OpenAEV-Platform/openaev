package io.openaev.api.chaining;

import io.openaev.api.chaining.dto.WorkflowActionDetailsOutput;
import io.openaev.api.threat_arsenal.dto.ThreatArsenalAction;
import io.openaev.api.threat_arsenal.dto.ThreatArsenalActionFullOutput;
import io.openaev.service.chaining.WorkflowActionDetailsService.WorkflowActionDetails;
import io.openaev.utils.mapper.ThreatArsenalMapper;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class WorkflowActionDetailsMapper {

  private final ThreatArsenalMapper threatArsenalMapper;

  public WorkflowActionDetailsOutput toOutput(WorkflowActionDetails details) {
    // The action drawer of a workflow does not show the remediation.
    ThreatArsenalActionFullOutput fullOutput =
        threatArsenalMapper.toThreatArsenalActionFullOutput(
            details.injectorContract(), details.payload(), null);
    ThreatArsenalAction action =
        threatArsenalMapper.toThreatArsenalAction(details.injectorContract());
    // The summary mapper leaves the attack patterns to the search projection: take them from the
    // full output, which resolves them from the payload.
    action.setAttackPatterns(
        new HashSet<>(Optional.ofNullable(fullOutput.attackPatterns()).orElseGet(List::of)));
    return new WorkflowActionDetailsOutput(action, fullOutput);
  }
}
