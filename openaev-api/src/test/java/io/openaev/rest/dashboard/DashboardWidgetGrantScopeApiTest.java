package io.openaev.rest.dashboard;

import static io.openaev.rest.dashboard.DashboardApi.AD_HOC_URI;
import static io.openaev.rest.dashboard.DashboardApi.ATTACK_PATHS_URI;
import static io.openaev.rest.dashboard.DashboardApi.AVERAGE_URI;
import static io.openaev.rest.dashboard.DashboardApi.COUNT_URI;
import static io.openaev.rest.dashboard.DashboardApi.DASHBOARD_URI;
import static io.openaev.rest.dashboard.DashboardApi.ENTITIES_RUNTIME_URI;
import static io.openaev.rest.dashboard.DashboardApi.ENTITIES_URI;
import static io.openaev.rest.dashboard.DashboardApi.SERIES_URI;
import static io.openaev.rest.dashboard.DashboardApi.TENANT_DASHBOARD_URI;
import static io.openaev.rest.dashboard.DashboardSearchTestHelper.TENANT_HEADER;
import static io.openaev.rest.exercise.ExerciseApi.TENANT_EXERCISE_URI;
import static io.openaev.rest.exercise.ExerciseDashboardApi.SIMULATION_DASHBOARD_URI;
import static io.openaev.rest.scenario.ScenarioApi.TENANT_SCENARIO_URI;
import static io.openaev.rest.scenario.ScenarioDashboardApi.SCENARIO_DASHBOARD_URI;
import static io.openaev.rest.settings.TenantSettingsApi.HOME_DASHBOARD_URI;
import static io.openaev.rest.settings.TenantSettingsApi.TENANT_SETTINGS_URI;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.BaseInjectExpectation;
import io.openaev.database.model.Capability;
import io.openaev.database.model.CustomDashboard;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Filters;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.model.Widget;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.database.repository.InjectExpectationRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.ScenarioRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.engine.api.ListConfiguration;
import io.openaev.engine.api.StructuralHistogramWidget;
import io.openaev.engine.api.WidgetConfiguration;
import io.openaev.engine.api.WidgetConfigurationWithSeries;
import io.openaev.engine.api.WidgetType;
import io.openaev.engine.model.EsBase;
import io.openaev.rest.dashboard.DashboardSearchTestHelper.Coverage;
import io.openaev.rest.dashboard.DashboardSearchTestHelper.Seed;
import io.openaev.utils.CustomDashboardTimeRange;
import io.openaev.utils.fixtures.CustomDashboardFixture;
import io.openaev.utils.fixtures.WidgetFixture;
import io.openaev.utils.fixtures.composers.CustomDashboardComposer;
import io.openaev.utils.fixtures.composers.WidgetComposer;
import io.openaev.utils.mockUser.TestUserHolder;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/**
 * Rule: a dashboard widget reads the scenarios and simulations the dashboard search returns to the
 * same caller, and the documents tied to them. A caller without the assessment access right in a
 * tenant reads there only the scenarios and simulations it holds a grant on, on the ad-hoc and the
 * stored widget routes, with and without the tenant prefix, and on the coverage matrix. {@link
 * DashboardSearchGrantScopeApiTest} covers the rule on the search, {@code
 * EngineWidgetGrantScopeTest} on each search engine.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@WithMockUser(isAdmin = false)
@DisplayName("dashboard widgets leave out what the caller holds no grant on")
class DashboardWidgetGrantScopeApiTest extends IntegrationTest {

  private static final Set<Capability> DASHBOARDS_ONLY = Set.of(Capability.ACCESS_DASHBOARDS);
  private static final Set<Capability> DASHBOARDS_AND_HOME =
      Set.of(Capability.ACCESS_DASHBOARDS, Capability.ACCESS_TENANT_SETTINGS);
  private static final String IDS = "$.es_datas[*].base_id";

  @Autowired private MockMvc mvc;
  @Autowired private ObjectMapper mapper;
  @Autowired private DashboardSearchTestHelper helper;
  @Autowired private CustomDashboardComposer customDashboardComposer;
  @Autowired private WidgetComposer widgetComposer;
  @Autowired private ScenarioRepository scenarioRepository;
  @Autowired private ExerciseRepository exerciseRepository;
  @Autowired private InjectRepository injectRepository;
  @Autowired private InjectExpectationRepository injectExpectationRepository;
  @Autowired private UserRepository userRepository;
  @Autowired private TestUserHolder testUserHolder;
  @Autowired private TenantScopedTransaction tenantTx;

  /** The list routes a widget reads entities on, with and without the tenant prefix. */
  enum ListRoute {
    AD_HOC_PREFIXED,
    AD_HOC_UNPREFIXED,
    STORED_PREFIXED,
    STORED_UNPREFIXED
  }

  /** The dashboards a widget is read on. */
  enum Dashboard {
    HOME,
    SCENARIO,
    SIMULATION,
    STORED,
    AD_HOC
  }

  /** The widget routes of a dashboard, by their path. */
  enum WidgetRoute {
    COUNT(COUNT_URI),
    AVERAGE(AVERAGE_URI),
    SERIES(SERIES_URI),
    ENTITIES(ENTITIES_URI),
    ENTITIES_RUNTIME(ENTITIES_RUNTIME_URI),
    ATTACK_PATHS(ATTACK_PATHS_URI);

    private final String path;

    WidgetRoute(String path) {
      this.path = path;
    }
  }

  /** The widget ids of a dashboard, one for each widget kind. */
  private record Widgets(
      String count, String average, String series, String list, String attackPath) {
    String of(WidgetRoute route) {
      return switch (route) {
        case COUNT -> count;
        case AVERAGE -> average;
        case SERIES, ENTITIES_RUNTIME -> series;
        case ENTITIES -> list;
        case ATTACK_PATHS -> attackPath;
      };
    }
  }

  @BeforeEach
  void reset() throws Exception {
    helper.reset();
    customDashboardComposer.reset();
    widgetComposer.reset();
  }

  @Nested
  @DisplayName("for a caller without the assessment access right")
  class WithoutAccessRight {

    @ParameterizedTest(name = "{0}")
    @EnumSource(ListRoute.class)
    @DisplayName("given no grant on a scenario, should not list it")
    void given_noGrantOnAScenario_should_notListIt(ListRoute route) throws Exception {
      // Arrange
      String tenant = helper.tenantWith(DASHBOARDS_ONLY);
      ListConfiguration config = listOf(EsBase.SCENARIO_ENTITY);
      String widgetId = storedWidget(tenant, config);
      Seed seed = helper.seedAndIndex(tenant);

      // Act
      String body = list(route, tenant, widgetId, config);

      // Assert
      helper.assertRowExists(tenant, scenarioRepository, seed.ungrantedScenario());
      assertThatJson(body)
          .inPath(IDS)
          .isArray()
          .contains(seed.grantedScenario())
          .doesNotContain(seed.ungrantedScenario());
    }

    @Test
    @DisplayName("given no grant on a simulation, should not list its inject")
    void given_noGrantOnASimulation_should_notListItsInject() throws Exception {
      // Arrange
      String tenant = helper.tenantWith(DASHBOARDS_ONLY);
      ListConfiguration config = listOf(EsBase.INJECT_ENTITY);
      Seed seed = helper.seedAndIndex(tenant);

      // Act
      String body = list(ListRoute.AD_HOC_PREFIXED, tenant, null, config);

      // Assert
      helper.assertRowExists(tenant, exerciseRepository, seed.ungrantedSimulation());
      helper.assertRowExists(tenant, injectRepository, seed.injectOfUngrantedSimulation());
      assertThatJson(body)
          .inPath(IDS)
          .isArray()
          .contains(seed.injectOfGrantedSimulation())
          .doesNotContain(seed.injectOfUngrantedSimulation());
    }

    @Test
    @DisplayName("given no grant on a scenario, should not count it")
    void given_noGrantOnAScenario_should_notCountIt() throws Exception {
      // Arrange
      String tenant = helper.tenantWith(DASHBOARDS_ONLY);
      WidgetConfiguration config =
          WidgetFixture.createNumberWidgetWithEntity(EsBase.SCENARIO_ENTITY)
              .getWidgetConfiguration();
      Seed seed = helper.seedAndIndex(tenant);

      // Act
      String body =
          bodyOf(post(TENANT_DASHBOARD_URI + AD_HOC_URI + COUNT_URI, tenant), adHoc(config));

      // Assert
      helper.assertRowExists(tenant, scenarioRepository, seed.grantedScenario());
      helper.assertRowExists(tenant, scenarioRepository, seed.ungrantedScenario());
      assertThatJson(body).node("interval_count").isEqualTo(1);
    }

    @Test
    @DisplayName("given no grant on a scenario, should not name it in a histogram bucket")
    void given_noGrantOnAScenario_should_notNameItInAHistogramBucket() throws Exception {
      // Arrange
      String tenant = helper.tenantWith(DASHBOARDS_ONLY);
      Seed seed = helper.seedAndIndex(tenant);
      StructuralHistogramWidget config = simulationsByScenario();

      // Act
      String body =
          bodyOf(post(TENANT_DASHBOARD_URI + AD_HOC_URI + SERIES_URI, tenant), adHoc(config));

      // Assert
      helper.assertRowExists(tenant, scenarioRepository, seed.ungrantedScenario());
      assertThatJson(body)
          .inPath("$[0].data[?(@.key == '" + seed.ungrantedScenario() + "')].label")
          .isArray()
          .hasSize(1)
          .doesNotContain(DashboardSearchTestHelper.TERM + " ungranted scenario");
    }

    @Test
    @DisplayName("given a grant on the scenario, should list it")
    void given_grantOnTheScenario_should_listIt() throws Exception {
      // Arrange
      String tenant = helper.tenantWith(DASHBOARDS_ONLY);
      Seed seed = helper.seedAndIndex(tenant);
      ListConfiguration config = listOf(EsBase.SCENARIO_ENTITY, seed.grantedScenario());

      // Act
      String body = list(ListRoute.AD_HOC_PREFIXED, tenant, null, config);

      // Assert
      assertThatJson(body).inPath(IDS).isArray().containsExactly(seed.grantedScenario());
    }
  }

  @Nested
  @DisplayName("for a caller with the assessment access right")
  class WithAccessRight {

    @Test
    @DisplayName("given no grant on a scenario, should list it")
    void given_noGrantOnAScenario_should_listIt() throws Exception {
      // Arrange
      String tenant =
          helper.tenantWith(Set.of(Capability.ACCESS_DASHBOARDS, Capability.ACCESS_ASSESSMENT));
      Seed seed = helper.seedAndIndex(tenant);

      // Act
      String body = list(ListRoute.AD_HOC_PREFIXED, tenant, null, listOf(EsBase.SCENARIO_ENTITY));

      // Assert
      assertThatJson(body)
          .inPath(IDS)
          .isArray()
          .contains(seed.grantedScenario(), seed.ungrantedScenario());
    }
  }

  @Nested
  @DisplayName("on the home, scenario and simulation dashboards")
  class OnEachDashboard {

    @ParameterizedTest(name = "{0}")
    @EnumSource(
        value = Dashboard.class,
        names = {"HOME", "SCENARIO", "SIMULATION"})
    @DisplayName("given no grant on a scenario, should not count it")
    void given_noGrantOnAScenario_should_notCountItOnTheDashboard(Dashboard dashboard)
        throws Exception {
      // Arrange
      String tenant = helper.tenantWith(DASHBOARDS_AND_HOME);
      Seed seed = helper.seedAndIndex(tenant);
      Widgets widgets = widgetsOf(dashboard, tenant, seed);

      // Act
      String body = read(dashboard, WidgetRoute.COUNT, tenant, seed, widgets);

      // Assert
      helper.assertRowExists(tenant, scenarioRepository, seed.ungrantedScenario());
      assertThatJson(body).node("interval_count").isEqualTo(1);
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("io.openaev.rest.dashboard.DashboardWidgetGrantScopeApiTest#readableWidgets")
    @DisplayName("given a widget of a dashboard the caller reads, should answer it")
    void given_aWidgetOfADashboardTheCallerReads_should_answerIt(
        Dashboard dashboard, WidgetRoute route) throws Exception {
      // Arrange
      String tenant = helper.tenantWith(DASHBOARDS_AND_HOME);
      Seed seed = helper.seedAndIndex(tenant);
      Widgets widgets = widgetsOf(dashboard, tenant, seed);

      // Act
      String body = read(dashboard, route, tenant, seed, widgets);

      // Assert
      assertHoldsWhatTheCallerReads(route, body, seed);
    }
  }

  @Nested
  @DisplayName("for a caller of several tenants")
  class InSeveralTenants {

    @Test
    @DisplayName(
        "given the access right in A and a grant only in B, should not list what B holds no grant"
            + " on")
    void given_accessRightInAAndGrantOnlyInB_should_notListTheUngrantedScenarioOfB()
        throws Exception {
      // Arrange
      String tenantA =
          helper.tenantWith(Set.of(Capability.ACCESS_DASHBOARDS, Capability.ACCESS_ASSESSMENT));
      String tenantB = helper.tenantWith(DASHBOARDS_ONLY);
      Seed seedA = helper.seedIn(tenantA, false);
      Seed seedB = helper.seedIn(tenantB, true);
      helper.index(seedA, seedB);

      // Act
      String body =
          helper.adHocList(mvc, tenantA + "," + tenantB, false, listOf(EsBase.SCENARIO_ENTITY));

      // Assert
      helper.assertRowExists(tenantB, scenarioRepository, seedB.ungrantedScenario());
      assertThatJson(body)
          .inPath(IDS)
          .isArray()
          .contains(seedA.grantedScenario(), seedA.ungrantedScenario(), seedB.grantedScenario())
          .doesNotContain(seedB.ungrantedScenario());
    }
  }

  @Nested
  @DisplayName("on the coverage matrix")
  class OnTheCoverageMatrix {

    @ParameterizedTest(name = "tenant prefix: {0}")
    @ValueSource(booleans = {true, false})
    @DisplayName("given no grant on a simulation, should not count its expectation")
    void given_noGrantOnASimulation_should_notCountItsExpectation(boolean prefixed)
        throws Exception {
      // Arrange
      String tenant = helper.tenantWith(DASHBOARDS_ONLY);
      Seed seed = helper.seedIn(tenant, true);
      Coverage coverage = helper.seedCoverageAndIndex(tenant, seed);

      // Act
      String body = helper.coverage(mvc, tenant, prefixed);

      // Assert
      helper.assertRowExists(tenant, injectExpectationRepository, coverage.expectationOfOther());
      assertThatJson(body)
          .inPath(
              "$[?(@.attack_pattern_id == '" + coverage.attackPattern() + "')].prevention_total")
          .isArray()
          .containsExactly(1);
    }
  }

  /** Asserts that the answer of {@code route} holds what the caller reads; no row reads COUNT. */
  private static void assertHoldsWhatTheCallerReads(WidgetRoute route, String body, Seed seed) {
    switch (route) {
      case AVERAGE -> assertThatJson(body).node("security_domain_average").isArray();
      // The granted simulation is made from the ungranted scenario.
      case SERIES ->
          assertThatJson(body)
              .inPath("$[0].data[*].key")
              .isArray()
              .contains(seed.ungrantedScenario());
      case ENTITIES -> assertThatJson(body).inPath(IDS).isArray().contains(seed.grantedScenario());
      case ENTITIES_RUNTIME ->
          assertThatJson(body)
              .inPath("$.es_entities.es_datas[*].base_id")
              .isArray()
              .contains(seed.grantedSimulation());
      case ATTACK_PATHS -> assertThatJson(body).isArray();
    }
  }

  /** A list of the documents of {@code entity}, restricted to {@code ids} when some are given. */
  private static ListConfiguration listOf(String entity, String... ids) {
    ListConfiguration config =
        (ListConfiguration)
            WidgetFixture.createListWidgetWithEntity(entity).getWidgetConfiguration();
    if (ids.length > 0) {
      List<Filters.Filter> filters =
          new ArrayList<>(config.getPerspective().getFilter().getFilters());
      filters.add(Filters.Filter.getNewDefaultEqualFilter("base_id", List.of(ids)));
      config.getPerspective().getFilter().setFilters(filters);
    }
    return config;
  }

  /** A list widget of a dashboard of the tenant, holding {@code config}. */
  private String storedWidget(String tenantId, ListConfiguration config) {
    CustomDashboard dashboard = CustomDashboardFixture.createCustomDashboardWithDefaultParams();
    dashboard.setTenant(new Tenant(tenantId));
    Widget widget = WidgetFixture.createListWidgetWithEntity(EsBase.SCENARIO_ENTITY);
    widget.setWidgetConfiguration(config);
    widget.setTenant(new Tenant(tenantId));
    return customDashboardComposer
        .forCustomDashboard(dashboard)
        .withWidget(widgetComposer.forWidget(widget))
        .persist()
        .get()
        .getWidgets()
        .getFirst()
        .getId();
  }

  private String list(ListRoute route, String tenant, String widgetId, ListConfiguration config)
      throws Exception {
    return switch (route) {
      case AD_HOC_PREFIXED -> helper.adHocList(mvc, tenant, true, config);
      case AD_HOC_UNPREFIXED -> helper.adHocList(mvc, tenant, false, config);
      case STORED_PREFIXED ->
          bodyOf(post(TENANT_DASHBOARD_URI + ENTITIES_URI + "/{widgetId}", tenant, widgetId), "{}");
      case STORED_UNPREFIXED ->
          bodyOf(
              post(DASHBOARD_URI + ENTITIES_URI + "/{widgetId}", widgetId)
                  .header(TENANT_HEADER, tenant),
              "{}");
    };
  }

  private String adHoc(WidgetConfiguration config) throws Exception {
    return mapper.writeValueAsString(Map.of("widget_config", config));
  }

  private String bodyOf(MockHttpServletRequestBuilder request, String content) throws Exception {
    return mvc.perform(
            request.contentType(MediaType.APPLICATION_JSON).content(content).with(csrf()))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  /**
   * The widget routes of each dashboard that no rule row reads, with the controls of the caller.
   */
  static Stream<Arguments> readableWidgets() {
    Stream<Arguments> resourceRoutes =
        Stream.of(Dashboard.HOME, Dashboard.SCENARIO, Dashboard.SIMULATION)
            .flatMap(
                dashboard ->
                    Stream.of(
                            WidgetRoute.AVERAGE,
                            WidgetRoute.SERIES,
                            WidgetRoute.ENTITIES,
                            WidgetRoute.ENTITIES_RUNTIME,
                            WidgetRoute.ATTACK_PATHS)
                        .map(route -> Arguments.of(dashboard, route)));
    return Stream.concat(
        resourceRoutes,
        Stream.of(
            Arguments.of(Dashboard.STORED, WidgetRoute.AVERAGE),
            Arguments.of(Dashboard.AD_HOC, WidgetRoute.AVERAGE),
            Arguments.of(Dashboard.AD_HOC, WidgetRoute.ENTITIES_RUNTIME)));
  }

  /** The widgets of a dashboard of the tenant, shown as {@code dashboard}. */
  private Widgets widgetsOf(Dashboard dashboard, String tenantId, Seed seed) throws Exception {
    Widget count = WidgetFixture.createNumberWidgetWithEntity(EsBase.SCENARIO_ENTITY);
    Widget average =
        WidgetFixture.createSecurityDomainWidget(
            CustomDashboardTimeRange.ALL_TIME, "base_created_at");
    Widget series = WidgetFixture.createListWidgetWithEntity(EsBase.SIMULATION_ENTITY);
    series.setType(WidgetType.VERTICAL_BAR_CHART);
    series.setWidgetConfiguration(simulationsByScenario());
    Widget list = WidgetFixture.createListWidgetWithEntity(EsBase.SCENARIO_ENTITY);
    Widget attackPath =
        WidgetFixture.createAttackPathWidget(
            seed.grantedSimulation(), BaseInjectExpectation.EXPECTATION_TYPE.PREVENTION);
    CustomDashboard customDashboard =
        CustomDashboardFixture.createCustomDashboardWithDefaultParams();
    customDashboard.setTenant(new Tenant(tenantId));
    CustomDashboardComposer.Composer composer =
        customDashboardComposer.forCustomDashboard(customDashboard);
    for (Widget widget : List.of(count, average, series, list, attackPath)) {
      widget.setTenant(new Tenant(tenantId));
      composer.withWidget(widgetComposer.forWidget(widget));
    }
    CustomDashboard saved = composer.persist().get();
    switch (dashboard) {
      case HOME -> {
        User caller = userRepository.findById(testUserHolder.get().getId()).orElseThrow();
        caller.setHomeDashboard(saved.getId());
        userRepository.save(caller);
      }
      case SCENARIO ->
          tenantTx.executeOnCurrentTransaction(
              TxCtx.forTenant(tenantId),
              () -> {
                Scenario scenario =
                    scenarioRepository.findById(seed.grantedScenario()).orElseThrow();
                scenario.setCustomDashboard(saved);
                return scenarioRepository.save(scenario);
              });
      case SIMULATION ->
          tenantTx.executeOnCurrentTransaction(
              TxCtx.forTenant(tenantId),
              () -> {
                Exercise simulation =
                    exerciseRepository.findById(seed.grantedSimulation()).orElseThrow();
                simulation.setCustomDashboard(saved);
                return exerciseRepository.save(simulation);
              });
      default -> {}
    }
    entityManager.flush();
    return new Widgets(
        count.getId(), average.getId(), series.getId(), list.getId(), attackPath.getId());
  }

  /** A histogram of the simulations by the scenario they are made from. */
  private static StructuralHistogramWidget simulationsByScenario() {
    WidgetConfigurationWithSeries.Series series = new WidgetConfigurationWithSeries.Series();
    series.setName("simulations");
    series.setFilter(listOf(EsBase.SIMULATION_ENTITY).getPerspective().getFilter());
    StructuralHistogramWidget config = new StructuralHistogramWidget();
    config.setField("base_scenario_side");
    config.setTimeRange(CustomDashboardTimeRange.ALL_TIME);
    config.setSeries(List.of(series));
    return config;
  }

  private String read(
      Dashboard dashboard, WidgetRoute route, String tenant, Seed seed, Widgets widgets)
      throws Exception {
    Map<String, Object> drillDown = new HashMap<>();
    drillDown.put("series_index", 0);
    drillDown.put(
        "filter_values_map", Map.of("base_scenario_side", List.of(seed.ungrantedScenario())));
    if (dashboard == Dashboard.AD_HOC) {
      WidgetConfiguration config =
          route == WidgetRoute.AVERAGE
              ? WidgetFixture.createSecurityDomainWidget(
                      CustomDashboardTimeRange.ALL_TIME, "base_created_at")
                  .getWidgetConfiguration()
              : simulationsByScenario();
      drillDown.put("widget_config", config);
      drillDown.put("widget_type", WidgetType.VERTICAL_BAR_CHART);
      return bodyOf(
          post(TENANT_DASHBOARD_URI + AD_HOC_URI + route.path, tenant),
          mapper.writeValueAsString(drillDown));
    }
    String widgetId = widgets.of(route);
    String widget = route.path + "/{widgetId}";
    MockHttpServletRequestBuilder request =
        switch (dashboard) {
          case HOME -> post(TENANT_SETTINGS_URI + HOME_DASHBOARD_URI + widget, tenant, widgetId);
          case SCENARIO ->
              post(
                  TENANT_SCENARIO_URI + SCENARIO_DASHBOARD_URI + widget,
                  tenant,
                  seed.grantedScenario(),
                  widgetId);
          case SIMULATION ->
              post(
                  TENANT_EXERCISE_URI + SIMULATION_DASHBOARD_URI + widget,
                  tenant,
                  seed.grantedSimulation(),
                  widgetId);
          default -> post(TENANT_DASHBOARD_URI + widget, tenant, widgetId);
        };
    return bodyOf(
        request,
        route == WidgetRoute.ENTITIES_RUNTIME ? mapper.writeValueAsString(drillDown) : "{}");
  }
}
