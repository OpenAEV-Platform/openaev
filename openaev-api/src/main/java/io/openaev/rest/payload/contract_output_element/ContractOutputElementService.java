package io.openaev.rest.payload.contract_output_element;

import static io.openaev.rest.payload.contract_output_element.ContractOutputElementUtils.copyFromEntity;
import static org.apache.commons.collections4.ListUtils.emptyIfNull;

import io.openaev.database.model.ContractOutputElement;
import io.openaev.database.model.OutputParser;
import io.openaev.rest.payload.regex_group.RegexGroupService;
import io.openaev.rest.tag.TagService;
import java.util.HashMap;
import java.util.HashSet;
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
public class ContractOutputElementService {

  private final RegexGroupService regexGroupService;
  private final TagService tagService;

  // -- ENTITY --

  /**
   * Copies a set of {@link ContractOutputElement} entities into a new set attached to the given
   * {@link OutputParser}.
   *
   * <p>This performs a deep copy of each element, including its regex groups.
   */
  public void copyContractOutputElementsFromEntity(
      Set<ContractOutputElement> source, OutputParser targetElement) {
    if (source == null || targetElement == null) {
      return;
    }
    Set<ContractOutputElement> contractOutputElements =
        source.stream()
            .filter(Objects::nonNull)
            .map(this::copyContractOutputElement)
            .peek(contractOutputElement -> contractOutputElement.setOutputParser(targetElement))
            .collect(Collectors.toSet());

    targetElement.setContractOutputElements(contractOutputElements);
  }

  /** Creates a deep copy of a single {@link ContractOutputElement} including its regex groups. */
  private ContractOutputElement copyContractOutputElement(ContractOutputElement source) {
    ContractOutputElement copy = copyFromEntity(source);
    regexGroupService.copyRegexGroupsFromEntity(source.getRegexGroups(), copy);
    return copy;
  }

  // -- INPUT --

  /**
   * Converts a set of {@link ContractOutputElementInput} into a set of {@link
   * ContractOutputElement} and attaches them to the given {@link OutputParser}.
   *
   * <p>For each input element:
   *
   * <ul>
   *   <li>If {@code id} names a current element of the parser, that element is updated in place.
   *   <li>Any other {@code id}, or none, creates a new element: the id of a row of another parser
   *       is ignored.
   * </ul>
   */
  public void copyContractOutputElementsFromInput(
      Set<ContractOutputElementInput> source, OutputParser targetElement, String tenantId) {
    if (source == null || targetElement == null) {
      return;
    }
    // Read before the parser's set is replaced: only these rows may be updated by id.
    Map<String, ContractOutputElement> currentElements = new HashMap<>();
    targetElement.getContractOutputElements().stream()
        .filter(e -> e.getId() != null)
        .forEach(e -> currentElements.put(e.getId(), e));
    Set<ContractOutputElement> contractOutputElements =
        source.stream()
            .filter(Objects::nonNull)
            .map(input -> mapFromInput(input, tenantId, currentElements))
            .peek(contractOutputElement -> contractOutputElement.setOutputParser(targetElement))
            .collect(Collectors.toSet());

    targetElement.setContractOutputElements(contractOutputElements);
  }

  /**
   * Converts a single {@link ContractOutputElementInput} into a {@link ContractOutputElement}.
   *
   * <p>If the input names one of the parser's current elements, that entity is updated, once. If
   * not, a new instance is created. Regex groups and tags are copied accordingly.
   */
  private ContractOutputElement mapFromInput(
      ContractOutputElementInput input,
      String tenantId,
      Map<String, ContractOutputElement> currentElements) {
    ContractOutputElement current =
        input.getId() == null ? null : currentElements.remove(input.getId());
    return fillFromInput(input, current == null ? new ContractOutputElement() : current, tenantId);
  }

  /**
   * Copies the fields, the regex groups and the tags of the input into the target. The tag ids are
   * resolved in the payload's tenant: an id of another tenant is ignored.
   */
  private ContractOutputElement fillFromInput(
      ContractOutputElementInput input, ContractOutputElement target, String tenantId) {
    ContractOutputElementUtils.copyFromInput(input, target);
    regexGroupService.copyRegexGroupsFromInput(input.getRegexGroups(), target);
    target.setTags(
        new HashSet<>(tagService.tagsInTenant(emptyIfNull(input.getTagIds()), tenantId)));
    return target;
  }
}
