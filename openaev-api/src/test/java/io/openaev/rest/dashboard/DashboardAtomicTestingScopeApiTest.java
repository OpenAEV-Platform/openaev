package io.openaev.rest.dashboard;

import static io.openaev.rest.dashboard.DashboardSearchTestHelper.IDS;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;

import io.openaev.IntegrationTest;
import io.openaev.annotation.Indexable;
import io.openaev.database.model.Capability;
import io.openaev.database.repository.InjectExpectationRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.engine.api.ListConfiguration;
import io.openaev.engine.model.EsBase;
import io.openaev.engine.model.injectexpectation.EsInjectExpectation;
import io.openaev.rest.dashboard.DashboardSearchTestHelper.AtomicTestings;
import io.openaev.utils.fixtures.WidgetFixture;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * Rule: dashboard widgets, the coverage matrix and the dashboard search read an atomic testing (an
 * inject of no scenario and no simulation) and the expectations tied to it as the atomic testing
 * listing does. In each tenant of the request scope, a caller holding the assessment access right,
 * and an administrator, read every atomic testing; any other caller reads the ones it holds a grant
 * on through a group of that tenant.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@WithMockUser(isAdmin = false)
@DisplayName("dashboards read the atomic testings the caller may read")
class DashboardAtomicTestingScopeApiTest extends IntegrationTest {

  private static final Set<Capability> DASHBOARDS_ONLY = Set.of(Capability.ACCESS_DASHBOARDS);
  private static final Set<Capability> DASHBOARDS_AND_ASSESSMENT =
      Set.of(Capability.ACCESS_DASHBOARDS, Capability.ACCESS_ASSESSMENT);
  private static final String EXPECTATION_ENTITY =
      EsInjectExpectation.class.getAnnotation(Indexable.class).index();
  private static final String WIDGET_IDS = "$.es_datas[*].base_id";

  @Autowired private MockMvc mvc;
  @Autowired private DashboardSearchTestHelper helper;
  @Autowired private InjectRepository injectRepository;
  @Autowired private InjectExpectationRepository injectExpectationRepository;

  /** What the caller reads the atomic testings through. */
  enum Read {
    INJECT_WIDGET,
    EXPECTATION_WIDGET,
    COVERAGE_MATRIX,
    SEARCH
  }

  @BeforeEach
  void reset() throws Exception {
    helper.reset();
  }

  @Nested
  @DisplayName("for a caller without the assessment access right")
  class WithoutAccessRight {

    @ParameterizedTest(name = "{0}, tenant prefix: {1}")
    @MethodSource("io.openaev.rest.dashboard.DashboardAtomicTestingScopeApiTest#everyRoute")
    @DisplayName("given no grant on an atomic testing, should not read it")
    void given_noGrantOnAnAtomicTesting_should_notReadIt(Read read, boolean prefixed)
        throws Exception {
      // Arrange
      String tenant = helper.tenantWith(DASHBOARDS_ONLY);
      AtomicTestings seeded = helper.seedAtomicTestingsAndIndex(tenant);

      // Act
      String body = read(read, tenant, prefixed);

      // Assert
      helper.assertRowExists(tenant, injectRepository, seeded.otherInject());
      helper.assertRowExists(tenant, injectExpectationRepository, seeded.expectationOfOther());
      assertLeavesOutTheOther(read, body, seeded);
    }

    @ParameterizedTest(name = "{0}, tenant prefix: {1}")
    @MethodSource("io.openaev.rest.dashboard.DashboardAtomicTestingScopeApiTest#everyRoute")
    @DisplayName("given a grant on an atomic testing, should read it")
    void given_aGrantOnAnAtomicTesting_should_readIt(Read read, boolean prefixed) throws Exception {
      // Arrange
      String tenant = helper.tenantWith(DASHBOARDS_ONLY);
      AtomicTestings seeded = helper.seedAtomicTestingsAndIndex(tenant);

      // Act
      String body = read(read, tenant, prefixed);

      // Assert
      assertReadsTheGranted(read, body, seeded);
    }
  }

  @Nested
  @DisplayName("for a caller who reads every atomic testing")
  class ReadingEverything {

    @ParameterizedTest(name = "{0}")
    @EnumSource(Read.class)
    @DisplayName("given the assessment access right, should read every atomic testing")
    void given_assessmentAccessRight_should_readEveryAtomicTesting(Read read) throws Exception {
      // Arrange
      String tenant = helper.tenantWith(DASHBOARDS_AND_ASSESSMENT);
      AtomicTestings seeded = helper.seedAtomicTestingsAndIndex(tenant);

      // Act
      String body = read(read, tenant, true);

      // Assert
      assertReadsBoth(read, body, seeded);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Read.class)
    @WithMockUser(isAdmin = true)
    @DisplayName("given an administrator, should read every atomic testing")
    void given_administrator_should_readEveryAtomicTesting(Read read) throws Exception {
      // Arrange
      String tenant = helper.tenantWithCaller();
      AtomicTestings seeded = helper.seedAtomicTestingsAndIndex(tenant);

      // Act
      String body = read(read, tenant, true);

      // Assert
      assertReadsBoth(read, body, seeded);
    }
  }

  @Nested
  @DisplayName("for a caller of several tenants")
  class InSeveralTenants {

    @ParameterizedTest(name = "{0}")
    @EnumSource(Read.class)
    @DisplayName("given the access right in A and a grant only in B, should decide in each tenant")
    void given_accessRightInAAndGrantOnlyInB_should_decideInEachTenant(Read read) throws Exception {
      // Arrange
      String tenantA = helper.tenantWith(DASHBOARDS_AND_ASSESSMENT);
      String tenantB = helper.tenantWith(DASHBOARDS_ONLY);
      AtomicTestings seededA = helper.seedAtomicTestingsAndIndex(tenantA);
      AtomicTestings seededB = helper.seedAtomicTestingsAndIndex(tenantB);

      // Act
      String body = read(read, tenantA + "," + tenantB, false);

      // Assert
      helper.assertRowExists(tenantB, injectRepository, seededB.otherInject());
      assertReadsBoth(read, body, seededA);
      assertLeavesOutTheOther(read, body, seededB);
    }
  }

  static Stream<Arguments> everyRoute() {
    return Stream.of(Read.values())
        .flatMap(read -> Stream.of(Arguments.of(read, true), Arguments.of(read, false)));
  }

  private String read(Read read, String tenants, boolean prefixed) throws Exception {
    return switch (read) {
      case INJECT_WIDGET -> helper.adHocList(mvc, tenants, prefixed, listOf(EsBase.INJECT_ENTITY));
      case EXPECTATION_WIDGET ->
          helper.adHocList(mvc, tenants, prefixed, listOf(EXPECTATION_ENTITY));
      case COVERAGE_MATRIX -> helper.coverage(mvc, tenants, prefixed);
      case SEARCH -> prefixed ? helper.search(mvc, tenants) : helper.searchUnprefixed(mvc, tenants);
    };
  }

  private static ListConfiguration listOf(String entity) {
    return (ListConfiguration)
        WidgetFixture.createListWidgetWithEntity(entity).getWidgetConfiguration();
  }

  /** The effect assertion: the answer holds the granted atomic testing, not the other one. */
  private static void assertLeavesOutTheOther(Read read, String body, AtomicTestings seeded) {
    switch (read) {
      case INJECT_WIDGET ->
          assertThatJson(body)
              .inPath(WIDGET_IDS)
              .isArray()
              .contains(seeded.grantedInject())
              .doesNotContain(seeded.otherInject());
      case EXPECTATION_WIDGET ->
          assertThatJson(body)
              .inPath(WIDGET_IDS)
              .isArray()
              .contains(seeded.expectationOfGranted())
              .doesNotContain(seeded.expectationOfOther());
      case COVERAGE_MATRIX -> assertPreventionTotal(body, seeded, 1);
      case SEARCH ->
          assertThatJson(body)
              .inPath(IDS)
              .isArray()
              .contains(seeded.grantedInject())
              .doesNotContain(seeded.otherInject());
    }
  }

  private static void assertReadsTheGranted(Read read, String body, AtomicTestings seeded) {
    switch (read) {
      case INJECT_WIDGET ->
          assertThatJson(body).inPath(WIDGET_IDS).isArray().contains(seeded.grantedInject());
      case EXPECTATION_WIDGET ->
          assertThatJson(body).inPath(WIDGET_IDS).isArray().contains(seeded.expectationOfGranted());
      case COVERAGE_MATRIX ->
          assertThatJson(body)
              .inPath("$[*].attack_pattern_id")
              .isArray()
              .contains(seeded.attackPattern());
      case SEARCH -> assertThatJson(body).inPath(IDS).isArray().contains(seeded.grantedInject());
    }
  }

  private static void assertReadsBoth(Read read, String body, AtomicTestings seeded) {
    switch (read) {
      case INJECT_WIDGET ->
          assertThatJson(body)
              .inPath(WIDGET_IDS)
              .isArray()
              .contains(seeded.grantedInject(), seeded.otherInject());
      case EXPECTATION_WIDGET ->
          assertThatJson(body)
              .inPath(WIDGET_IDS)
              .isArray()
              .contains(seeded.expectationOfGranted(), seeded.expectationOfOther());
      case COVERAGE_MATRIX -> assertPreventionTotal(body, seeded, 2);
      case SEARCH ->
          assertThatJson(body)
              .inPath(IDS)
              .isArray()
              .contains(seeded.grantedInject(), seeded.otherInject());
    }
  }

  private static void assertPreventionTotal(String body, AtomicTestings seeded, int total) {
    assertThatJson(body)
        .inPath("$[?(@.attack_pattern_id == '" + seeded.attackPattern() + "')].prevention_total")
        .isArray()
        .containsExactly(total);
  }
}
