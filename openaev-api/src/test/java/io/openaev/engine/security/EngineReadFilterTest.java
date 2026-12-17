package io.openaev.engine.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.openaev.database.model.Filters;
import io.openaev.engine.model.EsBase;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import org.apache.commons.lang3.StringUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Engine read filter: a filter on asset references only sees the visible ones")
class EngineReadFilterTest {

  private static final String FIELD = "base_assets_side.keyword";
  private static final String VISIBLE = "asset-visible";
  private static final String HIDDEN = "asset-hidden";
  private static final Set<String> HIDDEN_IDS = Set.of(HIDDEN);

  @Test
  @DisplayName("given an unrestricted reader, should add no filter")
  void given_anUnrestrictedReader_should_addNoFilter() {
    // Act
    JsonNode filter = EngineReadFilter.readerFilter(EngineReadScope.unrestricted(null));

    // Assert
    assertThat(filter).isNull();
  }

  @Test
  @DisplayName("given 400 tenants with identical rules, should write the rules once")
  void given_manyTenantsWithEqualRules_should_writeTheRulesOnce() {
    // Arrange
    String marker = "granted-simulation";
    EngineReadScope.TenantRules rules = rulesGrantedOn(marker);
    Map<String, EngineReadScope.TenantRules> manyTenants = new HashMap<>();
    IntStream.range(0, 400).forEach(i -> manyTenants.put("tenant-" + i, rules));

    // Act
    String one = EngineReadFilter.readerFilter(scopeOf(Map.of("tenant-0", rules))).toString();
    String many = EngineReadFilter.readerFilter(scopeOf(manyTenants)).toString();

    // Assert
    assertThat(StringUtils.countMatches(many, marker))
        .isEqualTo(StringUtils.countMatches(one, marker));
    assertThat(many).contains("tenant-0", "tenant-399");
  }

  @Test
  @DisplayName("given tenants with different rules, should keep a clause per rules")
  void given_tenantsWithDifferentRules_should_keepOneClauseEach() {
    // Arrange
    Map<String, EngineReadScope.TenantRules> tenants =
        Map.of("tenant-a", rulesGrantedOn("sim-a"), "tenant-b", rulesGrantedOn("sim-b"));

    // Act
    String filter = EngineReadFilter.readerFilter(scopeOf(tenants)).toString();

    // Assert
    assertThat(filter).contains("sim-a", "sim-b");
  }

  private static EngineReadScope scopeOf(Map<String, EngineReadScope.TenantRules> tenantRules) {
    return new EngineReadScope(false, tenantRules, null);
  }

  private static EngineReadScope.TenantRules rulesGrantedOn(String simulationId) {
    return new EngineReadScope.TenantRules(
        false,
        EngineSecurityRegistry.entities().keySet(),
        Map.of(
            EsBase.SIMULATION_ENTITY,
            List.of(new EngineReadScope.GrantKey("base_id", Set.of(simulationId)))),
        Set.of(),
        EngineSecurityRegistry.PARENT_REQUIRED_ENTITIES);
  }

  @Test
  @DisplayName("given eq on a visible and a hidden id, should match the visible one only")
  void given_eqOnVisibleAndHiddenId_should_matchTheVisibleOnly() {
    // Arrange
    Filters.Filter eq = filter(Filters.FilterOperator.eq, Filters.FilterMode.or, VISIBLE, HIDDEN);

    // Act
    String query = visibleReferences(eq).toString();

    // Assert
    assertThat(query).contains(VISIBLE).doesNotContain(HIDDEN);
  }

  @Test
  @DisplayName("given eq in and mode with a hidden id, should match nothing")
  void given_eqInAndModeWithHiddenId_should_matchNothing() {
    // Arrange
    Filters.Filter eq = filter(Filters.FilterOperator.eq, Filters.FilterMode.and, VISIBLE, HIDDEN);

    // Act
    JsonNode query = visibleReferences(eq);

    // Assert
    assertThat(query.toString()).isEqualTo("{\"match_none\":{}}");
  }

  @Test
  @DisplayName("given not_eq on a hidden id only, should drop the filter")
  void given_notEqOnHiddenIdOnly_should_dropTheFilter() {
    // Arrange
    Filters.Filter notEq = filter(Filters.FilterOperator.not_eq, Filters.FilterMode.and, HIDDEN);

    // Act
    JsonNode query = visibleReferences(notEq);

    // Assert
    assertThat(query.toString()).isEqualTo("{\"bool\":{}}");
  }

  @Test
  @DisplayName("given empty, should script over the visible values with the hidden ids")
  void given_empty_should_scriptOverTheVisibleValues() {
    // Arrange
    Filters.Filter empty = filter(Filters.FilterOperator.empty, Filters.FilterMode.and);

    // Act
    String query = visibleReferences(empty).toString();

    // Assert
    assertThat(query)
        .contains("\"lang\":\"painless\"", "\"negate\":true", "\"hidden\":[\"" + HIDDEN + "\"]");
  }

  private static JsonNode visibleReferences(Filters.Filter filter) {
    return EngineReadFilter.visibleReferences(filter, FIELD, Map.of(), true, HIDDEN_IDS);
  }

  private static Filters.Filter filter(
      Filters.FilterOperator operator, Filters.FilterMode mode, String... values) {
    Filters.Filter filter = new Filters.Filter();
    filter.setKey("base_assets_side");
    filter.setOperator(operator);
    filter.setMode(mode);
    filter.setValues(List.of(values));
    return filter;
  }
}
