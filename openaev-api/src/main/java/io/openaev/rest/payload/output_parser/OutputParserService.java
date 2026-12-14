package io.openaev.rest.payload.output_parser;

import io.openaev.database.model.OutputParser;
import io.openaev.database.model.Payload;
import io.openaev.rest.payload.contract_output_element.ContractOutputElementService;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@RequiredArgsConstructor
@Service
@Slf4j
public class OutputParserService {

  private final ContractOutputElementService contractOutputElementService;

  // -- ENTITY --

  /**
   * Copies a set of {@link OutputParser} entities and attaches them to the given {@link Payload}.
   *
   * <p>Each {@link OutputParser} is deeply copied along with its {@link
   * io.openaev.database.model.ContractOutputElement}s.
   */
  public void copyOutputParsersFromEntity(Set<OutputParser> source, Payload targetElement) {
    if (source == null) {
      return;
    }
    Set<OutputParser> outputParsers =
        source.stream()
            .filter(Objects::nonNull)
            .map(this::copyOutputParser)
            .peek(parser -> parser.setPayload(targetElement))
            .collect(Collectors.toSet());

    targetElement.setOutputParsers(outputParsers);
  }

  /**
   * Deep copies a single {@link OutputParser}, including its {@link
   * io.openaev.database.model.ContractOutputElement}s.
   */
  private OutputParser copyOutputParser(OutputParser source) {
    OutputParser copy = OutputParserUtils.copyFromEntity(source);
    contractOutputElementService.copyContractOutputElementsFromEntity(
        source.getContractOutputElements(), copy);
    return copy;
  }

  // -- INPUT --

  /**
   * Converts a set of {@link OutputParserInput} into {@link OutputParser} entities and attaches
   * them to the given {@link Payload}.
   *
   * <p>For each input:
   *
   * <ul>
   *   <li>If {@code id} names a current parser of the payload, that parser is updated in place.
   *   <li>Any other {@code id}, or none, creates a new parser: the id of a row of another payload
   *       is ignored.
   * </ul>
   */
  public void copyOutputParsersFromInput(Set<OutputParserInput> source, Payload targetElement) {
    if (source == null) {
      return;
    }
    // The tag ids of the output elements resolve in the tenant of the payload written,
    // so the payload must carry its tenant before its output parsers are copied.
    String tenantId =
        Objects.requireNonNull(
                targetElement.getTenant(),
                "Set the payload tenant before copying its output parsers")
            .getId();
    // Read before the payload's set is replaced: only these rows may be updated by id.
    Map<String, OutputParser> currentParsers = new HashMap<>();
    targetElement.getOutputParsers().stream()
        .filter(parser -> parser.getId() != null)
        .forEach(parser -> currentParsers.put(parser.getId(), parser));
    Set<OutputParser> outputParsers =
        source.stream()
            .filter(Objects::nonNull)
            .map(input -> mapFromInput(input, tenantId, currentParsers))
            .peek(parser -> parser.setPayload(targetElement))
            .collect(Collectors.toSet());

    targetElement.setOutputParsers(outputParsers);
  }

  /**
   * Converts a single {@link OutputParserInput} into an {@link OutputParser} entity.
   *
   * <p>If the input names one of the payload's current parsers, that entity is updated, once.
   * Otherwise a new instance is created. Contract output elements are copied accordingly.
   */
  private OutputParser mapFromInput(
      OutputParserInput input, String tenantId, Map<String, OutputParser> currentParsers) {
    OutputParser current = input.getId() == null ? null : currentParsers.remove(input.getId());
    OutputParser parser =
        OutputParserUtils.copyFromInput(input, current == null ? new OutputParser() : current);
    contractOutputElementService.copyContractOutputElementsFromInput(
        input.getContractOutputElements(), parser, tenantId);
    return parser;
  }
}
