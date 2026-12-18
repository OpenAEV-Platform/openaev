package io.openaev.engine;

import static io.openaev.engine.EngineSearchTestHelper.ATOMIC_TESTING_GRANT;
import static io.openaev.engine.EngineSearchTestHelper.OUTER;
import static io.openaev.engine.EngineSearchTestHelper.SCENARIO_GRANT;
import static io.openaev.engine.EngineSearchTestHelper.SIMULATION_GRANT;
import static io.openaev.engine.EngineSearchTestHelper.assertScopeShape;
import static io.openaev.engine.EngineSearchTestHelper.clauseCount;
import static io.openaev.engine.EngineSearchTestHelper.clauses;
import static io.openaev.engine.EngineSearchTestHelper.partsOf;
import static io.openaev.engine.EngineSearchTestHelper.queryOf;
import static io.openaev.engine.EngineSearchTestHelper.queryOfSearch;
import static io.openaev.engine.EngineSearchTestHelper.scopes;
import static io.openaev.engine.EngineSearchTestHelper.sentBy;
import static io.openaev.engine.EngineSearchTestHelper.termsOn;
import static io.openaev.engine.EngineSearchTestHelper.user;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.openaev.context.TxCtx;
import io.openaev.engine.EngineSearchTestHelper.Engine;
import io.openaev.engine.facade.EngineService.SearchScope;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Rule: a search in several scopes is one query, in every engine family, with one part for each
 * distinct set of grants: the tenants that carry the same grants share a part, whatever their
 * number, and a tenant without grants is a part of its own.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("engine search in several scopes builds one part for each grant set")
class EngineSearchInScopesTest {

  private static final int MANY = 400;

  @Nested
  @DisplayName("the parts of the query")
  class Parts {

    @ParameterizedTest(name = "{0}")
    @EnumSource(Engine.class)
    @DisplayName("a search in several scopes is one query with one part for each scope")
    void given_severalScopes_should_buildOnePartForEachScope(Engine engine) throws Exception {
      // Arrange
      List<SearchScope> scopes = scopes();

      // Act
      JsonNode root = queryOf(sentBy(engine, s -> s.searchInScopes(OUTER, scopes, "a", null)));

      // Assert
      List<JsonNode> must = clauses(root, "must");
      assertThat(must).hasSize(1);
      assertThat(must.get(0).toString())
          .as("the request scope applies to every document")
          .contains("base_tenant_side.keyword", "t1", "t2");
      List<JsonNode> filter = clauses(root, "filter");
      assertThat(filter).hasSize(1);
      JsonNode anyScope = filter.get(0);
      assertThat(anyScope.get("bool").get("minimum_should_match").asText()).isEqualTo("1");
      List<JsonNode> parts = clauses(anyScope, "should");
      assertThat(parts).hasSize(2);

      List<JsonNode> readsAll = clauses(parts.get(0), "filter");
      assertThat(readsAll).as("the tenant filter only").hasSize(1);
      assertThat(readsAll.get(0).toString()).contains("t1").doesNotContain("t2", "base_id");

      List<JsonNode> granted = clauses(parts.get(1), "filter");
      assertThat(granted).as("the tenant filter, then the grant scope").hasSize(2);
      assertThat(granted.get(0).toString()).contains("t2").doesNotContain("t1");
      assertScopeShape(granted.get(1));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Engine.class)
    @DisplayName("a search in no scope sends no query")
    void given_noScope_should_sendNoQuery(Engine engine) throws Exception {
      // Arrange
      List<SearchScope> none = List.of();

      // Act
      String sent = sentBy(engine, s -> s.searchInScopes(OUTER, none, "a", null));

      // Assert
      assertThat(sent).isNull();
    }
  }

  @Nested
  @DisplayName("the tenants taken together")
  class Merging {

    @ParameterizedTest(name = "{0}")
    @EnumSource(Engine.class)
    @DisplayName("the tenants that carry the same grants are one part, whatever their number")
    void given_tenantsWithTheSameGrants_should_takeThemTogether(Engine engine) throws Exception {
      // Arrange
      List<SearchScope> oneTenant = grantedInEachTenant(1, false);
      List<SearchScope> manyTenants = grantedInEachTenant(MANY, false);
      List<SearchScope> both = new ArrayList<>(grantedInEachTenant(MANY, false));
      for (int i = 0; i < MANY; i++) {
        both.add(SearchScope.everything(TxCtx.forTenant("r-" + i)));
      }

      // Act
      JsonNode one = queryOfSearch(engine, oneTenant);
      JsonNode many = queryOfSearch(engine, manyTenants);
      JsonNode grantedAndEverything = queryOfSearch(engine, both);

      // Assert
      List<JsonNode> parts = partsOf(many);
      assertThat(parts).hasSize(1);
      assertThat(termsOn(parts.get(0).toString(), "base_tenant_side.keyword"))
          .singleElement()
          .satisfies(ids -> assertThat(ids).hasSize(MANY).doesNotHaveDuplicates());
      assertScopeShape(clauses(parts.get(0), "filter").get(1));
      assertThat(clauseCount(many)).isEqualTo(clauseCount(one));
      assertThat(partsOf(grantedAndEverything)).hasSize(2);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Engine.class)
    @DisplayName(
        "tenants with different grants are not merged: one part each, a grant stays in its own")
    void given_tenantsWithDistinctGrants_should_keepOnePartForEachGrantSet(Engine engine)
        throws Exception {
      // Arrange
      List<SearchScope> oneTenant = grantedInEachTenant(1, true);
      List<SearchScope> manyTenants = grantedInEachTenant(MANY, true);

      // Act
      JsonNode one = queryOfSearch(engine, oneTenant);
      JsonNode many = queryOfSearch(engine, manyTenants);

      // Assert
      List<JsonNode> parts = partsOf(many);
      assertThat(parts).hasSize(MANY);
      for (int i = 0; i < MANY; i++) {
        String part = parts.get(i).toString();
        assertThat(termsOn(part, "base_tenant_side.keyword")).containsExactly(List.of("t-" + i));
        assertThat(termsOn(part, "base_id.keyword"))
            .containsExactly(
                List.of("scenario-" + i),
                List.of("simulation-" + i),
                List.of(ATOMIC_TESTING_GRANT));
      }
      // Proportional to the number of distinct grant sets: each part adds its own clauses.
      assertThat(clauseCount(many) - clauseCount(one))
          .isEqualTo((MANY - 1) * clauseCount(parts.get(0)));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Engine.class)
    @DisplayName(
        "tenants with the same grants are one part, a tenant without grants is its own part")
    void given_tenantWithoutGrants_should_keepItApart(Engine engine) throws Exception {
      // Arrange
      List<SearchScope> scopes =
          List.of(
              SearchScope.granted(TxCtx.forTenant("x-1"), user(false)),
              SearchScope.granted(TxCtx.forTenant("x-2"), user(false)),
              SearchScope.granted(TxCtx.forTenant("x-3"), user(false, Set.of())));

      // Act
      List<JsonNode> parts = partsOf(queryOfSearch(engine, scopes));

      // Assert
      assertThat(parts).hasSize(2);
      String granted = parts.get(0).toString();
      assertThat(termsOn(granted, "base_tenant_side.keyword"))
          .containsExactly(List.of("x-1", "x-2"));
      assertThat(termsOn(granted, "base_id.keyword"))
          .containsExactly(
              List.of(SCENARIO_GRANT), List.of(SIMULATION_GRANT), List.of(ATOMIC_TESTING_GRANT));
      String withoutGrants = parts.get(1).toString();
      assertThat(termsOn(withoutGrants, "base_tenant_side.keyword"))
          .containsExactly(List.of("x-3"));
      assertThat(termsOn(withoutGrants, "base_id.keyword")).flatMap(ids -> ids).isEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Engine.class)
    @DisplayName("tenants whose grants differ on an atomic testing only are not merged")
    void given_tenantsWithDistinctAtomicTestingGrants_should_keepOnePartEach(Engine engine)
        throws Exception {
      // Arrange
      List<SearchScope> scopes =
          List.of(
              SearchScope.granted(
                  TxCtx.forTenant("y-1"), user(false, SCENARIO_GRANT, SIMULATION_GRANT, "at-1")),
              SearchScope.granted(
                  TxCtx.forTenant("y-2"), user(false, SCENARIO_GRANT, SIMULATION_GRANT, "at-2")));

      // Act
      List<JsonNode> parts = partsOf(queryOfSearch(engine, scopes));

      // Assert
      assertThat(parts).hasSize(2);
      assertThat(termsOn(parts.get(0).toString(), "base_inject_side.keyword"))
          .containsExactly(List.of("at-1"));
      assertThat(termsOn(parts.get(1).toString(), "base_inject_side.keyword"))
          .containsExactly(List.of("at-2"));
    }
  }

  private static List<SearchScope> grantedInEachTenant(int tenants, boolean distinctGrants) {
    List<SearchScope> scopes = new ArrayList<>();
    for (int i = 0; i < tenants; i++) {
      scopes.add(
          SearchScope.granted(
              TxCtx.forTenant("t-" + i),
              distinctGrants ? user(false, "scenario-" + i, "simulation-" + i) : user(false)));
    }
    return scopes;
  }
}
