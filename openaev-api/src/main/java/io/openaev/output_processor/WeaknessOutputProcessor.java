package io.openaev.output_processor;

import com.fasterxml.jackson.databind.JsonNode;
import io.openaev.database.model.ContractOutputField;
import io.openaev.database.model.ContractOutputTechnicalType;
import io.openaev.database.model.ContractOutputType;
import io.openaev.rest.finding.FindingService;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * A weakness that is not a CVE: a weak certificate, a weak protocol setting, a weak configuration.
 * The finding value is the weakness name, so a severity change keeps the same finding; the severity
 * and the details travel with the output for chaining.
 */
@Component
public class WeaknessOutputProcessor extends FindingCapableOutputProcessor {

  private static final String ASSET_ID = "asset_id";
  private static final String NAME = "name";
  private static final String SEVERITY = "severity";
  private static final String DETAILS = "details";
  private static final String HOST = "host";

  public WeaknessOutputProcessor(FindingService findingService) {
    super(
        ContractOutputType.Weakness,
        ContractOutputTechnicalType.Object,
        List.of(
            new ContractOutputField(ASSET_ID, ContractOutputTechnicalType.Text, false),
            new ContractOutputField(NAME, ContractOutputTechnicalType.Text, true),
            new ContractOutputField(SEVERITY, ContractOutputTechnicalType.Text, true),
            new ContractOutputField(DETAILS, ContractOutputTechnicalType.Text, false),
            new ContractOutputField(HOST, ContractOutputTechnicalType.Text, false)),
        findingService);
  }

  @Override
  public boolean validate(JsonNode jsonNode) {
    return hasText(jsonNode, NAME) && hasText(jsonNode, SEVERITY);
  }

  @Override
  public String toFindingValue(JsonNode jsonNode) {
    return buildString(jsonNode, NAME);
  }

  private static boolean hasText(JsonNode jsonNode, String field) {
    return jsonNode.hasNonNull(field) && !jsonNode.get(field).asText().isBlank();
  }
}
