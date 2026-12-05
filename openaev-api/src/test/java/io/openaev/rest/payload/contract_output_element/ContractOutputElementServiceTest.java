package io.openaev.rest.payload.contract_output_element;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.openaev.database.model.ContractOutputElement;
import io.openaev.database.model.ContractOutputType;
import io.openaev.database.model.OutputParser;
import io.openaev.database.model.RegexGroup;
import io.openaev.rest.payload.regex_group.RegexGroupInput;
import io.openaev.rest.payload.regex_group.RegexGroupService;
import io.openaev.rest.tag.TagService;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName(
    "A contract output element is updated by id only when it belongs to the parser written")
class ContractOutputElementServiceTest {

  private static final String TENANT = "tenant-id";

  private final TagService tagService = mock(TagService.class);
  private final ContractOutputElementService service =
      new ContractOutputElementService(new RegexGroupService(), tagService);

  ContractOutputElementServiceTest() {
    when(tagService.tagsInTenant(any(), eq(TENANT))).thenReturn(List.of());
  }

  private static ContractOutputElement element(String id, String rule) {
    ContractOutputElement element = new ContractOutputElement();
    element.setId(id);
    element.setRule(rule);
    element.setName("name");
    element.setKey("key");
    element.setType(ContractOutputType.Text);
    return element;
  }

  private static ContractOutputElementInput input(String id, String rule) {
    ContractOutputElementInput input = new ContractOutputElementInput();
    input.setId(id);
    input.setRule(rule);
    input.setName("name");
    input.setKey("key");
    input.setType(ContractOutputType.Text);
    return input;
  }

  private static OutputParser parserWith(ContractOutputElement... elements) {
    OutputParser parser = new OutputParser();
    parser.setContractOutputElements(Set.of(elements));
    return parser;
  }

  @Test
  @DisplayName("given an id of a current element when copying then the same element is updated")
  void given_idOfCurrentElement_should_updateItInPlace() {
    ContractOutputElement own = element("own-id", "own-(.*)");
    OutputParser target = parserWith(own);

    service.copyContractOutputElementsFromInput(
        Set.of(input("own-id", "new-(.*)")), target, TENANT);

    assertThat(target.getContractOutputElements()).containsExactly(own);
    assertThat(own.getId()).isEqualTo("own-id");
    assertThat(own.getRule()).isEqualTo("new-(.*)");
  }

  @Test
  @DisplayName(
      "given an id of an element of another parser when copying then a new element is created")
  void given_idOfElementOfOtherParser_should_createNewElementAndLeaveTheOtherOne() {
    ContractOutputElement other = element("other-id", "other-(.*)");
    parserWith(other);
    OutputParser target = parserWith(element("own-id", "own-(.*)"));

    service.copyContractOutputElementsFromInput(
        Set.of(input("other-id", "new-(.*)")), target, TENANT);

    assertThat(target.getContractOutputElements())
        .singleElement()
        .satisfies(
            created -> {
              assertThat(created).isNotSameAs(other);
              assertThat(created.getId()).isNull();
              assertThat(created.getRule()).isEqualTo("new-(.*)");
            });
    assertThat(other.getRule()).isEqualTo("other-(.*)");
    assertThat(other.getOutputParser()).isNotSameAs(target);
  }

  @Test
  @DisplayName("given an unknown id when copying then a new element is created")
  void given_unknownId_should_createNewElement() {
    OutputParser target = parserWith(element("own-id", "own-(.*)"));

    service.copyContractOutputElementsFromInput(
        Set.of(input("unknown-id", "new-(.*)")), target, TENANT);

    assertThat(target.getContractOutputElements())
        .singleElement()
        .satisfies(created -> assertThat(created.getId()).isNull());
  }

  @Test
  @DisplayName("given no id when copying then a new element is created")
  void given_noId_should_createNewElement() {
    OutputParser target = new OutputParser();

    service.copyContractOutputElementsFromInput(Set.of(input(null, "new-(.*)")), target, TENANT);

    assertThat(target.getContractOutputElements())
        .singleElement()
        .satisfies(created -> assertThat(created.getRule()).isEqualTo("new-(.*)"));
  }

  @Test
  @DisplayName(
      "given a group of another element under an own element when copying then the group is not moved")
  void given_groupIdOfOtherElement_should_passTheCurrentGroupsOfTheElementWritten() {
    RegexGroup otherGroup = new RegexGroup();
    otherGroup.setId("other-group");
    otherGroup.setField("otherField");
    otherGroup.setIndexValues("$9");
    ContractOutputElement otherElement = element("other-element", "other-(.*)");
    otherElement.setRegexGroups(Set.of(otherGroup));
    ContractOutputElement own = element("own-id", "own-(.*)");
    OutputParser target = parserWith(own);
    ContractOutputElementInput input = input("own-id", "new-(.*)");
    RegexGroupInput groupInput = new RegexGroupInput();
    groupInput.setId("other-group");
    groupInput.setField("newField");
    groupInput.setIndexValues("$1");
    input.setRegexGroups(Set.of(groupInput));

    service.copyContractOutputElementsFromInput(Set.of(input), target, TENANT);

    assertThat(own.getRegexGroups())
        .singleElement()
        .satisfies(created -> assertThat(created).isNotSameAs(otherGroup));
    assertThat(otherGroup.getField()).isEqualTo("otherField");
    assertThat(otherGroup.getContractOutputElement()).isSameAs(otherElement);
  }
}
