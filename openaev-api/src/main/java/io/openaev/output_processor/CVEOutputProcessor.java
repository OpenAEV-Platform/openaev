package io.openaev.output_processor;

import com.fasterxml.jackson.databind.JsonNode;
import io.openaev.asm.AsmFindingService;
import io.openaev.database.model.*;
import io.openaev.database.repository.AsmFindingRepository;
import io.openaev.rest.finding.FindingService;
import io.openaev.rest.inject.service.ContractOutputContext;
import io.openaev.rest.inject.service.ExecutionProcessingContext;
import io.openaev.service.InjectExpectationService;
import java.util.List;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class CVEOutputProcessor extends FindingCapableOutputProcessor {

  // Public: InjectExpectationService reads the same fields to attribute vulnerability
  // verdicts per asset, so the expectation matching can never drift from the findings.
  public static final String ASSET_ID = "asset_id";
  public static final String ID = "id";
  public static final String HOST = "host";
  public static final String SEVERITY = "severity";

  private final InjectExpectationService injectExpectationService;
  private final AsmFindingService asmFindingService;
  private final AsmFindingRepository asmFindingRepository;

  public CVEOutputProcessor(
      FindingService findingService,
      InjectExpectationService injectExpectationService,
      AsmFindingService asmFindingService,
      AsmFindingRepository asmFindingRepository) {
    super(
        ContractOutputType.CVE,
        ContractOutputTechnicalType.Object,
        List.of(
            new ContractOutputField(ASSET_ID, ContractOutputTechnicalType.Text, false),
            new ContractOutputField(ID, ContractOutputTechnicalType.Text, true),
            new ContractOutputField(HOST, ContractOutputTechnicalType.Text, true),
            new ContractOutputField(SEVERITY, ContractOutputTechnicalType.Text, true)),
        findingService);
    this.injectExpectationService = injectExpectationService;
    this.asmFindingService = asmFindingService;
    this.asmFindingRepository = asmFindingRepository;
  }

  @Override
  public boolean validate(JsonNode jsonNode) {
    return jsonNode.hasNonNull(ID) && jsonNode.hasNonNull(HOST) && jsonNode.hasNonNull(SEVERITY);
  }

  /** Matches vulnerability expectations after findings are generated. */
  @Override
  protected void afterFindings(
      ExecutionProcessingContext executionContext, JsonNode structuredOutputNode) {
    injectExpectationService.matchesVulnerabilityExpectations(
        executionContext, structuredOutputNode);
  }

  @Override
  public String toFindingValue(JsonNode jsonNode) {
    return buildString(jsonNode, ID);
  }

  @Override
  @Transactional
  public void process(
      ExecutionProcessingContext executionContext,
      ContractOutputContext contractOutputContext,
      JsonNode structuredOutputNode) {
    List<Finding> findings =
        findingService.generateFindings(
            executionContext,
            contractOutputContext,
            structuredOutputNode,
            this::validate,
            this::toFindingValue,
            this::toFindingLocations);

    for (Finding finding : findings) {
      FindingLocation findingLocation = finding.getLocation();
      if (findingLocation.getAsset() != null) {
        Asset asset = findingLocation.getAsset();
        List<AsmFinding> asmFindings = asset.getAsmFindings();
        for (AsmFinding asmFinding : asmFindings) {
          if (asmFinding.getExternalId().equals(finding.getValue())) {
            asmFinding.setFinding(finding);
          }
        }
        asmFindingRepository.saveAll(asmFindings);
      }
    }
    afterFindings(executionContext, structuredOutputNode);
  }
}
