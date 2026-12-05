package io.openaev.rest.payload.output_parser;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.openaev.database.model.Command;
import io.openaev.database.model.ContractOutputElement;
import io.openaev.database.model.ContractOutputType;
import io.openaev.database.model.OutputParser;
import io.openaev.database.model.ParserMode;
import io.openaev.database.model.ParserType;
import io.openaev.database.model.Payload;
import io.openaev.database.model.Tenant;
import io.openaev.rest.payload.contract_output_element.ContractOutputElementInput;
import io.openaev.rest.payload.contract_output_element.ContractOutputElementService;
import io.openaev.rest.payload.regex_group.RegexGroupService;
import io.openaev.rest.tag.TagService;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("An output parser is updated by id only when it belongs to the payload written")
class OutputParserServiceTest {

  private final TagService tagService = mock(TagService.class);
  private final OutputParserService service =
      new OutputParserService(
          new ContractOutputElementService(new RegexGroupService(), tagService));

  OutputParserServiceTest() {
    when(tagService.tagsInTenant(any(), any())).thenReturn(List.of());
  }

  private static Payload payload() {
    Payload payload = new Command();
    payload.setTenant(new Tenant("tenant-id"));
    return payload;
  }

  private static OutputParser parser(String id, ParserMode mode) {
    OutputParser parser = new OutputParser();
    parser.setId(id);
    parser.setMode(mode);
    parser.setType(ParserType.REGEX);
    return parser;
  }

  private static OutputParserInput input(String id, ParserMode mode) {
    OutputParserInput input = new OutputParserInput();
    input.setId(id);
    input.setMode(mode);
    input.setType(ParserType.REGEX);
    return input;
  }

  private static ContractOutputElementInput elementInput(String id) {
    ContractOutputElementInput input = new ContractOutputElementInput();
    input.setId(id);
    input.setRule("new-(.*)");
    input.setName("name");
    input.setKey("key");
    input.setType(ContractOutputType.Text);
    return input;
  }

  @Test
  @DisplayName("given an id of a current parser when copying then the same parser is updated")
  void given_idOfCurrentParser_should_updateItInPlace() {
    Payload target = payload();
    OutputParser own = parser("own-id", ParserMode.STDOUT);
    target.setOutputParsers(Set.of(own));

    service.copyOutputParsersFromInput(Set.of(input("own-id", ParserMode.STDERR)), target);

    assertThat(target.getOutputParsers()).containsExactly(own);
    assertThat(own.getId()).isEqualTo("own-id");
    assertThat(own.getMode()).isEqualTo(ParserMode.STDERR);
  }

  @Test
  @DisplayName(
      "given an id of a parser of another payload when copying then a new parser is created")
  void given_idOfParserOfOtherPayload_should_createNewParserAndLeaveTheOtherOne() {
    Payload otherPayload = payload();
    OutputParser other = parser("other-id", ParserMode.READ_FILE);
    otherPayload.setOutputParsers(Set.of(other));
    Payload target = payload();

    service.copyOutputParsersFromInput(Set.of(input("other-id", ParserMode.STDERR)), target);

    assertThat(target.getOutputParsers())
        .singleElement()
        .satisfies(
            created -> {
              assertThat(created).isNotSameAs(other);
              assertThat(created.getId()).isNull();
              assertThat(created.getMode()).isEqualTo(ParserMode.STDERR);
            });
    assertThat(other.getMode()).isEqualTo(ParserMode.READ_FILE);
    assertThat(other.getPayload()).isSameAs(otherPayload);
  }

  @Test
  @DisplayName("given an unknown id when copying then a new parser is created")
  void given_unknownId_should_createNewParser() {
    Payload target = payload();

    service.copyOutputParsersFromInput(Set.of(input("unknown-id", ParserMode.STDERR)), target);

    assertThat(target.getOutputParsers())
        .singleElement()
        .satisfies(created -> assertThat(created.getId()).isNull());
  }

  @Test
  @DisplayName("given no id when copying then a new parser is created")
  void given_noId_should_createNewParser() {
    Payload target = payload();

    service.copyOutputParsersFromInput(Set.of(input(null, ParserMode.STDERR)), target);

    assertThat(target.getOutputParsers())
        .singleElement()
        .satisfies(created -> assertThat(created.getMode()).isEqualTo(ParserMode.STDERR));
  }

  @Test
  @DisplayName(
      "given an element of another parser under a new parser when copying then the element is not moved")
  void given_elementIdOfOtherParser_should_createNewElementUnderTheNewParser() {
    OutputParser otherParser = parser("other-parser", ParserMode.READ_FILE);
    ContractOutputElement other = new ContractOutputElement();
    other.setId("other-element");
    other.setRule("other-(.*)");
    otherParser.setContractOutputElements(Set.of(other));
    Payload target = payload();
    OutputParserInput input = input(null, ParserMode.STDERR);
    input.setContractOutputElements(Set.of(elementInput("other-element")));

    service.copyOutputParsersFromInput(Set.of(input), target);

    assertThat(target.getOutputParsers())
        .singleElement()
        .satisfies(
            created ->
                assertThat(created.getContractOutputElements())
                    .singleElement()
                    .satisfies(element -> assertThat(element).isNotSameAs(other)));
    assertThat(other.getRule()).isEqualTo("other-(.*)");
    assertThat(other.getOutputParser()).isSameAs(otherParser);
  }

  @Test
  @DisplayName("given a null set when copying then the parsers of the payload are left as they are")
  void given_nullSet_should_leaveTheParsers() {
    Payload target = payload();
    OutputParser own = parser("own-id", ParserMode.STDOUT);
    target.setOutputParsers(Set.of(own));

    service.copyOutputParsersFromInput(null, target);

    assertThat(target.getOutputParsers()).containsExactly(own);
  }
}
