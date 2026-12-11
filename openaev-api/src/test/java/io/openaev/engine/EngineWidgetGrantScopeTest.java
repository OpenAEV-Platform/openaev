package io.openaev.engine;

import static io.openaev.engine.EngineSearchTestHelper.SCENARIO_GRANT;
import static io.openaev.engine.EngineSearchTestHelper.queryOf;
import static io.openaev.engine.EngineSearchTestHelper.sentBy;
import static io.openaev.engine.EngineSearchTestHelper.user;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.openaev.context.TxCtx;
import io.openaev.database.model.Grant;
import io.openaev.database.raw.RawGrant;
import io.openaev.engine.EngineSearchTestHelper.Engine;
import io.openaev.engine.EngineSearchTestHelper.Request;
import io.openaev.engine.api.CountRuntime;
import io.openaev.engine.api.FlatConfiguration;
import io.openaev.engine.facade.EngineService.SearchScope;
import io.openaev.engine.model.EsBase;
import io.openaev.utils.fixtures.WidgetFixture;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

/**
 * Rule: each engine family sends the grant scope of the caller with a widget query, matches no
 * document for an empty list of scopes and refuses a null one. {@code
 * DashboardWidgetGrantScopeApiTest} covers the rule on the widget routes.
 */
@ExtendWith(MockitoExtension.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("engine widget queries carry the grant scope of the caller")
class EngineWidgetGrantScopeTest {

  @Nested
  @DisplayName("on each search engine")
  class OnEachEngine {

    @ParameterizedTest(name = "{0}")
    @EnumSource(Engine.class)
    @DisplayName("given a grant scope, should send it with the widget query")
    void given_aGrantScope_should_sendItWithTheWidgetQuery(Engine engine) throws Exception {
      // Arrange
      RawGrant grant = mock(RawGrant.class);
      when(grant.getGrant_resource()).thenReturn(SCENARIO_GRANT);
      when(grant.getGrant_resource_type()).thenReturn(Grant.GRANT_RESOURCE_TYPE.SCENARIO);
      List<SearchScope> scopes =
          List.of(SearchScope.granted(TxCtx.forTenant("t1"), user(false, Set.of(grant))));
      CountRuntime runtime = scenarioCount();

      // Act
      String sent =
          sentBy(engine, Request.COUNT, s -> s.count(TxCtx.allTenants(), scopes, runtime));

      // Assert
      assertThat(sent).contains(EsBase.SCENARIO_ENTITY).contains(SCENARIO_GRANT);
    }
  }

  @Nested
  @DisplayName("with no scope, on each search engine")
  // The client stub of the shared engine builder is not reached when the query is refused.
  @MockitoSettings(strictness = Strictness.LENIENT)
  class WithNoScope {

    @ParameterizedTest(name = "{0}")
    @EnumSource(Engine.class)
    @DisplayName("given an empty list of scopes, should match no document")
    void given_anEmptyListOfScopes_should_matchNoDocument(Engine engine) throws Exception {
      // Arrange
      CountRuntime runtime = scenarioCount();

      // Act
      String sent =
          sentBy(engine, Request.COUNT, s -> s.count(TxCtx.allTenants(), List.of(), runtime));

      // Assert
      assertThat(queryOf(sent).findValues("match_none")).isNotEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Engine.class)
    @DisplayName("given a null list of scopes, should refuse the query")
    void given_aNullListOfScopes_should_refuseTheQuery(Engine engine) {
      // Arrange
      CountRuntime runtime = scenarioCount();

      // Act and Assert
      assertThatThrownBy(
              () -> sentBy(engine, Request.COUNT, s -> s.count(TxCtx.allTenants(), null, runtime)))
          .isInstanceOf(NullPointerException.class);
    }
  }

  private static CountRuntime scenarioCount() {
    FlatConfiguration config =
        (FlatConfiguration)
            WidgetFixture.createNumberWidgetWithEntity(EsBase.SCENARIO_ENTITY)
                .getWidgetConfiguration();
    return new CountRuntime(config, Map.of(), Map.of());
  }
}
