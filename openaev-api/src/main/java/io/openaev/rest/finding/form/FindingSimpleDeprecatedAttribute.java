package io.openaev.rest.finding.form;

import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * The components of {@link FindingSimpleDeprecatedFields}, which a search fills only when its
 * {@code included_attribute_values} names them (all of them when it is absent). Naming a component
 * never filters on it: the filters and sorts of a search are independent of this list.
 */
@Getter
@RequiredArgsConstructor
public enum FindingSimpleDeprecatedAttribute {
  CREATED_AT("finding_created_at"),
  UPDATED_AT("finding_updated_at"),
  ASSETS("finding_assets"),
  ASSET_GROUPS("finding_asset_groups"),
  INJECT("finding_inject"),
  SIMULATION("finding_simulation"),
  SCENARIO("finding_scenario"),
  TEAMS("finding_teams"),
  USERS("finding_users");

  @JsonValue private final String jsonName;
}
