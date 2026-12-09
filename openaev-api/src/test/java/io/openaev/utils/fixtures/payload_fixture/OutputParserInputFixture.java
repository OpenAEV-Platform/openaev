package io.openaev.utils.fixtures.payload_fixture;

import io.openaev.database.model.*;
import io.openaev.rest.payload.contract_output_element.ContractOutputElementInput;
import io.openaev.rest.payload.output_parser.OutputParserInput;
import java.util.Set;

public class OutputParserInputFixture {

  public static OutputParserInput createOutputParserInput(
      String id, ParserMode mode, Set<ContractOutputElementInput> contractOutputElements) {
    OutputParserInput outputParserInput = createDefaultOutputParseInput();
    outputParserInput.setId(id);
    outputParserInput.setMode(mode);
    outputParserInput.setContractOutputElements(contractOutputElements);
    return outputParserInput;
  }

  public static OutputParserInput createDefaultOutputParseInput() {
    OutputParserInput outputParserInput = new OutputParserInput();
    outputParserInput.setMode(ParserMode.STDOUT);
    outputParserInput.setType(ParserType.REGEX);
    return outputParserInput;
  }
}
