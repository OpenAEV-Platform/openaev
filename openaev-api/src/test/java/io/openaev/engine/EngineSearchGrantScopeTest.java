package io.openaev.engine;

import static io.openaev.engine.EngineSearchTestHelper.ATOMIC_TESTING_GRANT;
import static io.openaev.engine.EngineSearchTestHelper.OUTER;
import static io.openaev.engine.EngineSearchTestHelper.SCENARIO_GRANT;
import static io.openaev.engine.EngineSearchTestHelper.SIMULATION_GRANT;
import static io.openaev.engine.EngineSearchTestHelper.assertScopeShape;
import static io.openaev.engine.EngineSearchTestHelper.clauses;
import static io.openaev.engine.EngineSearchTestHelper.queryOf;
import static io.openaev.engine.EngineSearchTestHelper.scopes;
import static io.openaev.engine.EngineSearchTestHelper.sentBy;
import static io.openaev.engine.EngineSearchTestHelper.termsOn;
import static io.openaev.engine.EngineSearchTestHelper.termsValues;
import static io.openaev.engine.EngineSearchTestHelper.user;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import io.openaev.context.TxCtx;
import io.openaev.engine.EngineSearchTestHelper.Engine;
import io.openaev.engine.facade.EngineService.SearchScope;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Rule: the global search of every engine family matches a scenario or a simulation when the user
 * holds a grant of that type on its id, matches the documents tied to them through their simulation
 * (or, when they have none, their scenario, or when they have neither, the atomic testing granted
 * on their inject), and leaves the other entities and the users who read everything unscoped. The
 * three families build the same query. {@link EngineSearchInScopesTest} covers a search in several
 * scopes.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("engine search scopes scenarios and simulations by the grants of the user")
class EngineSearchGrantScopeTest {

  @Nested
  @DisplayName("a search scope")
  class Scope {

    @Test
    @DisplayName("a scope is built for a context and, to be granted, for a user")
    void given_noContextOrNoUser_should_refuseTheScope() {
      // Arrange
      TxCtx ctx = TxCtx.missing();

      // Act
      SearchScope everything = SearchScope.everything(ctx);

      // Assert
      assertThatThrownBy(() -> SearchScope.granted(ctx, null))
          .isInstanceOf(NullPointerException.class);
      assertThatThrownBy(() -> SearchScope.granted(null, user(false)))
          .isInstanceOf(NullPointerException.class);
      assertThatThrownBy(() -> SearchScope.everything(null))
          .isInstanceOf(NullPointerException.class);
      assertThat(everything.user()).isNull();
    }
  }

  @Nested
  @DisplayName("the grant scope of a search")
  class GrantScope {

    @ParameterizedTest(name = "{0}")
    @EnumSource(Engine.class)
    @DisplayName("a user with grants is scoped by them, an admin or an unscoped search is not")
    void given_userWithGrants_should_scopeTheSearchByThem(Engine engine) throws Exception {
      // Arrange
      SearchScope granted = SearchScope.granted(TxCtx.allTenants(), user(false));
      SearchScope admin = SearchScope.granted(TxCtx.allTenants(), user(true));
      SearchScope everything = SearchScope.everything(TxCtx.allTenants());

      // Act
      String grantedQuery = searchedBy(engine, granted);
      String adminQuery = searchedBy(engine, admin);
      String everythingQuery = searchedBy(engine, everything);
      String unscopedQuery = sentBy(engine, s -> s.searchUnscoped(TxCtx.missing(), "alpha", null));

      // Assert
      assertScoped(grantedQuery);
      assertNotScoped(adminQuery);
      assertNotScoped(everythingQuery);
      assertNotScoped(unscopedQuery);
    }

    @Test
    @DisplayName("the three engine families build the same query for the same search")
    void given_theSameSearch_should_buildTheSameQueryInEveryEngine() throws Exception {
      // Arrange
      SearchScope granted = SearchScope.granted(TxCtx.allTenants(), user(false));
      List<SearchScope> scopes = scopes();

      // Act
      JsonNode es9 = queryOf(searchedBy(Engine.ES9, granted));
      JsonNode es8 = queryOf(searchedBy(Engine.ES8, granted));
      JsonNode os3 = queryOf(searchedBy(Engine.OS3, granted));
      JsonNode es9Scoped = inScopes(Engine.ES9, scopes);
      JsonNode es8Scoped = inScopes(Engine.ES8, scopes);
      JsonNode os3Scoped = inScopes(Engine.OS3, scopes);

      // Assert
      assertThat(es8).isEqualTo(es9);
      assertThat(os3).isEqualTo(es9);
      assertThat(es8Scoped).isEqualTo(es9Scoped);
      assertThat(os3Scoped).isEqualTo(es9Scoped);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Engine.class)
    @DisplayName(
        "expectations and observations follow their simulation or scenario, not a grant of their own")
    void given_expectationOrObservation_should_followItsSimulationOrScenario(Engine engine)
        throws Exception {
      // Arrange
      SearchScope granted = SearchScope.granted(TxCtx.allTenants(), user(false));

      // Act
      JsonNode anyScope = clauses(queryOf(searchedBy(engine, granted)), "filter").get(0);

      // Assert
      JsonNode scope = clauses(clauses(anyScope, "should").get(0), "filter").get(0);
      List<JsonNode> should = clauses(scope, "should");
      for (String tied :
          List.of(
              "expectation-inject",
              "snapshot-attack-observation",
              "snapshot-vulnerability-observation")) {
        assertThat(termsValues(clauses(should.get(3), "filter").get(0), "base_entity.keyword"))
            .contains(tied);
        assertThat(termsValues(clauses(should.get(1), "filter").get(0), "base_entity.keyword"))
            .doesNotContain(tied);
        assertThat(termsValues(clauses(should.get(2), "filter").get(0), "base_entity.keyword"))
            .doesNotContain(tied);
      }
    }
  }

  /** A search of one scope that names no tenant: the request, then one part holding the scope. */
  private static String searchedBy(Engine engine, SearchScope scope) throws Exception {
    return sentBy(engine, s -> s.searchInScopes(TxCtx.allTenants(), List.of(scope), "alpha", null));
  }

  private static JsonNode inScopes(Engine engine, List<SearchScope> scopes) throws Exception {
    return queryOf(sentBy(engine, s -> s.searchInScopes(OUTER, scopes, "a", null)));
  }

  private static void assertScoped(String query) throws Exception {
    JsonNode root = queryOf(query);
    assertThat(clauses(root, "must")).hasSize(1);
    List<JsonNode> filter = clauses(root, "filter");
    assertThat(filter).hasSize(1);
    List<JsonNode> parts = clauses(filter.get(0), "should");
    assertThat(parts).hasSize(1);
    List<JsonNode> grantScope = clauses(parts.get(0), "filter");
    assertThat(grantScope).hasSize(1);
    assertScopeShape(grantScope.get(0));
    assertThat(termsOn(query, "base_id.keyword"))
        .containsExactly(
            List.of(SCENARIO_GRANT), List.of(SIMULATION_GRANT), List.of(ATOMIC_TESTING_GRANT));
    assertThat(termsOn(query, "base_inject_side.keyword"))
        .containsExactly(List.of(ATOMIC_TESTING_GRANT));
  }

  private static void assertNotScoped(String query) throws Exception {
    assertThat(termsOn(query, "base_entity.keyword")).isEmpty();
    assertThat(termsOn(query, "base_id.keyword")).isEmpty();
    assertThat(query)
        .doesNotContain("base_simulation_side", "base_scenario_side", "base_inject_side");
  }
}
