package io.openaev.output_processor;

import com.fasterxml.jackson.databind.JsonNode;
import io.openaev.database.model.ContractOutputField;
import io.openaev.database.model.ContractOutputTechnicalType;
import io.openaev.database.model.ContractOutputType;
import io.openaev.rest.finding.FindingService;
import io.openaev.rest.inject.service.ExecutionProcessingContext;
import io.openaev.service.InjectExpectationService;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class CVEOutputProcessor extends FindingCapableOutputProcessor {

  // Public: InjectExpectationService reads the same fields to attribute vulnerability
  // verdicts per asset, so the expectation matching can never drift from the findings.
  public static final String ASSET_ID = "asset_id";
  public static final String ID = "id";
  public static final String HOST = "host";
  public static final String SEVERITY = "severity";

  private final InjectExpectationService injectExpectationService;

  public CVEOutputProcessor(
      FindingService findingService, InjectExpectationService injectExpectationService) {
    super(
        ContractOutputType.CVE,
        ContractOutputTechnicalType.Object,
        List.of(
            new ContractOutputField(ASSET_ID, ContractOutputTechnicalType.Text, false),
            new ContractOutputField(ID, ContractOutputTechnicalType.Text, true),
            new ContractOutputField(HOST, ContractOutputTechnicalType.Text, true),
            new ContractOutputField(SEVERITY, ContractOutputTechnicalType.Text, true),
            new ContractOutputField(
                FindingService.OBSERVED_AT, ContractOutputTechnicalType.Text, false),
            new ContractOutputField(
                FindingService.OBSERVATION, ContractOutputTechnicalType.Text, false)),
        findingService);
    this.injectExpectationService = injectExpectationService;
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
}
