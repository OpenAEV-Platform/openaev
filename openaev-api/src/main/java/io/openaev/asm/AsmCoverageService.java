package io.openaev.asm;

import static io.openaev.database.model.CustomDashboardParameters.CustomDashboardParameterType.scenario;

import io.openaev.database.model.*;
import io.openaev.injectors.manual.ManualContract;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.inject.service.InjectAssistantService;
import io.openaev.rest.injector_contract.InjectorContractService;
import io.openaev.rest.scenario.form.ScenarioInput;
import io.openaev.rest.vulnerability.service.VulnerabilityService;
import io.openaev.service.scenario.ScenarioService;
import jakarta.validation.constraints.NotBlank;
import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AsmCoverageService {
  private static final List<AsmFindingType> supportedTypes = List.of(AsmFindingType.CVE);
  private final VulnerabilityService vulnerabilityService;
  private final ScenarioService scenarioService;
  private final InjectAssistantService injectAssistantService;
  private final InjectorContractService injectorContractService;

  @Transactional
  public List<Inject> coverAsmFindingsForTarget(
      @NotBlank String tenantId, Endpoint target, List<AsmFinding> asmFindings) {
    List<Inject> injects = new ArrayList<>();
    Scenario scenario = scenarioService.createScenario(tenantId, initialiseScenarioInput(target));
    for (AsmFindingType type : supportedTypes) {
      switch (type) {
        case CVE ->
            injects.addAll(
                injectAssistantService.generateInjectsWithTargetsByVulnerabilities(
                    scenario,
                    resolveVulnerabilities(asmFindings),
                    Map.of(),
                    1,
                    getPlaceholderContract(tenantId)));
      }
    }
    return injects;
  }

  private Set<Vulnerability> resolveVulnerabilities(List<AsmFinding> findings) {
    return vulnerabilityService.getVulnerabilitiesByExternalIds(
        findings.stream().map(AsmFinding::getExternalId).collect(Collectors.toSet()));
  }

  private InjectorContract getPlaceholderContract(String tenantId) {
    return injectorContractService
        .injectorContractByIdInTenant(ManualContract.MANUAL_DEFAULT, tenantId)
        .orElseThrow(() -> new ElementNotFoundException("Threat arsenal item not found"));
  }

  private ScenarioInput initialiseScenarioInput(Asset target) {
    return ScenarioInput.builder()
        .name("ASM Finding Coverage (%s)".formatted(target.getName()))
        .category("ASM Coverage")
        .description("Assess reality of ASM findings for endpoint: %s".formatted(target.getName()))
        .isChaining(false)
        .mainFocus("Attack surface management")
        .severity(Scenario.SEVERITY.high)
        .lessonsEnabled(false)
        .build();
  }
}
