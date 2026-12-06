package io.openaev.rest.payload.regex_group;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.database.model.ContractOutputElement;
import io.openaev.database.model.RegexGroup;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("A regex group is updated by id only when it belongs to the element written")
class RegexGroupServiceTest {

  private final RegexGroupService service = new RegexGroupService();

  private static RegexGroup group(String id, String field, String index) {
    RegexGroup group = new RegexGroup();
    group.setId(id);
    group.setField(field);
    group.setIndexValues(index);
    return group;
  }

  private static RegexGroupInput input(String id, String field, String index) {
    RegexGroupInput input = new RegexGroupInput();
    input.setId(id);
    input.setField(field);
    input.setIndexValues(index);
    return input;
  }

  private static ContractOutputElement elementWith(RegexGroup... groups) {
    ContractOutputElement element = new ContractOutputElement();
    element.setRegexGroups(Set.of(groups));
    return element;
  }

  @Test
  @DisplayName("given an id of a current group when copying then the same group is updated")
  void given_idOfCurrentGroup_should_updateItInPlace() {
    RegexGroup own = group("own-id", "ownField", "$1");
    ContractOutputElement target = elementWith(own);

    service.copyRegexGroupsFromInput(Set.of(input("own-id", "newField", "$2")), target);

    assertThat(target.getRegexGroups()).containsExactly(own);
    assertThat(own.getId()).isEqualTo("own-id");
    assertThat(own.getField()).isEqualTo("newField");
    assertThat(own.getIndexValues()).isEqualTo("$2");
  }

  @Test
  @DisplayName("given an id of a group of another element when copying then a new group is created")
  void given_idOfGroupOfOtherElement_should_createNewGroupAndLeaveTheOtherOne() {
    RegexGroup other = group("other-id", "otherField", "$9");
    elementWith(other);
    ContractOutputElement target = elementWith(group("own-id", "ownField", "$1"));

    service.copyRegexGroupsFromInput(Set.of(input("other-id", "newField", "$2")), target);

    assertThat(target.getRegexGroups())
        .singleElement()
        .satisfies(
            created -> {
              assertThat(created).isNotSameAs(other);
              assertThat(created.getId()).isNull();
              assertThat(created.getField()).isEqualTo("newField");
            });
    assertThat(other.getField()).isEqualTo("otherField");
    assertThat(other.getIndexValues()).isEqualTo("$9");
    assertThat(other.getContractOutputElement()).isNotSameAs(target);
  }

  @Test
  @DisplayName("given an unknown id when copying then a new group is created")
  void given_unknownId_should_createNewGroup() {
    ContractOutputElement target = elementWith(group("own-id", "ownField", "$1"));

    service.copyRegexGroupsFromInput(Set.of(input("unknown-id", "newField", "$2")), target);

    assertThat(target.getRegexGroups())
        .singleElement()
        .satisfies(created -> assertThat(created.getId()).isNull());
  }

  @Test
  @DisplayName("given no id when copying then a new group is created")
  void given_noId_should_createNewGroup() {
    ContractOutputElement target = new ContractOutputElement();

    service.copyRegexGroupsFromInput(Set.of(input(null, "newField", "$2")), target);

    assertThat(target.getRegexGroups())
        .singleElement()
        .satisfies(created -> assertThat(created.getField()).isEqualTo("newField"));
  }

  @Test
  @DisplayName("given the id of a current group twice when copying then it is updated once")
  void given_sameCurrentIdTwice_should_updateOnceAndCreateOne() {
    RegexGroup own = group("own-id", "ownField", "$1");
    ContractOutputElement target = elementWith(own);
    Set<RegexGroupInput> inputs = new HashSet<>();
    inputs.add(input("own-id", "first", "$2"));
    inputs.add(input("own-id", "second", "$3"));

    service.copyRegexGroupsFromInput(inputs, target);

    assertThat(target.getRegexGroups()).hasSize(2).contains(own);
    assertThat(target.getRegexGroups()).filteredOn(g -> g.getId() == null).hasSize(1);
  }
}
