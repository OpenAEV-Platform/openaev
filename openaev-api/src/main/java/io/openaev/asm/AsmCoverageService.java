package io.openaev.asm;

import static io.openaev.database.model.CustomDashboardParameters.CustomDashboardParameterType.scenario;

import io.openaev.database.model.*;
import io.openaev.injectors.manual.ManualContract;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.inject.service.InjectAssistantService;
import io.openaev.rest.inject.service.InjectService;
import io.openaev.rest.injector_contract.InjectorContractService;
import io.openaev.rest.scenario.form.ScenarioInput;
import io.openaev.rest.vulnerability.service.VulnerabilityService;
import io.openaev.service.AssetService;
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
  private final AssetService assetService;
  private final VulnerabilityService vulnerabilityService;
  private final ScenarioService scenarioService;
  private final InjectService injectService;
  private final InjectAssistantService injectAssistantService;

  @Transactional
  public Scenario coverAsmFindingsForTarget(@NotBlank String tenantId, String assetId) {
    Asset asset = assetService.asset(assetId);
    return coverAsmFindingsForTarget(tenantId, asset);
  }

  @Transactional
  public Scenario coverAsmFindingsForTarget(@NotBlank String tenantId, Asset target) {
    return coverAsmFindingsForTarget(tenantId, target, target.getAsmFindings());
  }

  @Transactional
  public Scenario coverAsmFindingsForTarget(
      @NotBlank String tenantId, Asset target, List<AsmFinding> asmFindings) {
    Set<Inject> injects = new HashSet<>();
    Scenario scenario = scenarioService.createScenario(tenantId, initialiseScenarioInput(target));
    for (AsmFindingType type : supportedTypes) {
      switch (type) {
        case CVE ->
            injects.addAll(
                injectAssistantService.generateInjectsWithTargetsByVulnerabilities(
                    scenario,
                    resolveVulnerabilities(asmFindings),
                    Map.of(),
                    List.of(target),
                    1,
                    getPlaceholderContract(tenantId)));
      }
    }
    scenario.setInjects(injects);
    injectService.saveAll(injects.stream().toList());
    return scenarioService.createScenario(scenario);
  }

  private Set<Vulnerability> resolveVulnerabilities(List<AsmFinding> findings) {
    if (findings == null) {
      return Set.of();
    }
    return vulnerabilityService.getVulnerabilitiesByExternalIds(
        findings.stream().map(asmf -> asmf.getExternalId()).collect(Collectors.toSet()));
  }

  private InjectorContract getPlaceholderContract(String tenantId) {
    return injectorContractService
        .injectorContractByIdInTenant(ManualContract.MANUAL_DEFAULT, tenantId)
        .orElseThrow(() -> new ElementNotFoundException("Threat arsenal item not found"));
  }

  private final InjectorContractService injectorContractService;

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
