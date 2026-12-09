package io.openaev.rest.finding.form;

import com.fasterxml.jackson.annotation.JsonValue;
import io.openaev.rest.exception.BadRequestException;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.Set;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * The components of {@link FindingOutputDeprecatedFields}, which the read of a finding fills only
 * when its {@code included_attribute_values} names them (all of them when it is absent).
 */
@Getter
@RequiredArgsConstructor
public enum FindingOutputDeprecatedAttribute {
  FIELD("finding_field"),
  SIMULATION("finding_simulation"),
  SCENARIO("finding_scenario"),
  ASSET_GROUPS("finding_asset_groups"),
  ASSETS("finding_assets"),
  TEAMS("finding_teams"),
  USERS("finding_users");

  @JsonValue private final String jsonName;

  /**
   * The attributes named by a query parameter, whose values Spring cannot bind to this enum by its
   * JSON names.
   *
   * @return null when the parameter is absent, which means every attribute
   * @throws BadRequestException when a value names no deprecated attribute
   */
  public static Set<FindingOutputDeprecatedAttribute> fromJsonNames(Collection<String> jsonNames) {
    if (jsonNames == null) {
      return null;
    }
    Set<FindingOutputDeprecatedAttribute> attributes =
        EnumSet.noneOf(FindingOutputDeprecatedAttribute.class);
    for (String jsonName : jsonNames) {
      attributes.add(
          Arrays.stream(values())
              .filter(attribute -> attribute.jsonName.equals(jsonName))
              .findFirst()
              .orElseThrow(
                  () ->
                      new BadRequestException(
                          "Unknown included attribute value: '" + jsonName + "'")));
    }
    return attributes;
  }
}
