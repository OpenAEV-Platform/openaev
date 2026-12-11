package io.openaev.output_processor;

import com.fasterxml.jackson.databind.JsonNode;
import io.openaev.database.model.ContractOutputTechnicalType;
import io.openaev.database.model.ContractOutputType;
import io.openaev.rest.finding.FindingService;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * A text note. An entry is either a plain string (the note, detected nowhere known) or an object
 * {@code {name, asset_id, host}}: the note is its name, and the finding is attached to the asset(s)
 * named by {@code asset_id} ({@link FindingCapableOutputProcessor#toFindingLocations}), as for the
 * object outputs (CVE, Weakness, Vulnerability).
 */
@Component
public class TextOutputProcessor extends FindingCapableOutputProcessor {

  static final String NAME = "name";

  public TextOutputProcessor(FindingService findingService) {
    super(ContractOutputType.Text, ContractOutputTechnicalType.Text, List.of(), findingService);
  }

  @Override
  public String toFindingValue(JsonNode jsonNode) {
    if (jsonNode.isObject()) {
      return buildString(jsonNode, NAME);
    }
    return buildString(jsonNode);
  }
}
