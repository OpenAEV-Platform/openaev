package io.openaev.rest.payload.regex_group;

import io.openaev.database.model.ContractOutputElement;
import io.openaev.database.model.RegexGroup;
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
public class RegexGroupService {

  // -- ENTITY --

  /**
   * Copy a set of existing RegexGroup entities and associate the copies with the given
   * ContractOutputElement.
   */
  public void copyRegexGroupsFromEntity(
      Set<RegexGroup> sourceGroups, ContractOutputElement targetElement) {
    if (sourceGroups == null || targetElement == null) {
      return;
    }

    Set<RegexGroup> copiedGroups =
        sourceGroups.stream()
            .filter(Objects::nonNull)
            .map(RegexGroupUtils::copyFromEntity)
            .peek(regexGroup -> regexGroup.setContractOutputElement(targetElement))
            .collect(Collectors.toSet());

    targetElement.setRegexGroups(copiedGroups);
  }

  // -- INPUT --

  /**
   * Create or update RegexGroup entities based on the input DTOs and associate them with the given
   * ContractOutputElement. An input whose id names a current group of the element updates that
   * group in place; any other id, or none, creates a new group.
   */
  public void copyRegexGroupsFromInput(
      Set<RegexGroupInput> inputs, ContractOutputElement targetElement) {
    if (inputs == null || targetElement == null) {
      return;
    }

    // Read before the element's set is replaced: only these rows may be updated by id.
    Map<String, RegexGroup> currentGroups = new HashMap<>();
    targetElement.getRegexGroups().stream()
        .filter(group -> group.getId() != null)
        .forEach(group -> currentGroups.put(group.getId(), group));
    Set<RegexGroup> regexGroups =
        inputs.stream()
            .filter(Objects::nonNull)
            .map(input -> mapFromInput(input, currentGroups))
            .peek(regexGroup -> regexGroup.setContractOutputElement(targetElement))
            .collect(Collectors.toSet());

    targetElement.setRegexGroups(regexGroups);
  }

  private RegexGroup mapFromInput(RegexGroupInput input, Map<String, RegexGroup> currentGroups) {
    RegexGroup current = input.getId() == null ? null : currentGroups.remove(input.getId());
    return RegexGroupUtils.copyFromInput(input, current == null ? new RegexGroup() : current);
  }
}
