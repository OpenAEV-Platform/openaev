package io.openaev.rest.inject_test_status;

import static io.openaev.rest.exercise.ExerciseApi.EXERCISE_URI;
import static io.openaev.rest.exercise.ExerciseApi.TENANT_EXERCISE_URI;
import static io.openaev.rest.scenario.ScenarioApi.SCENARIO_URI;
import static io.openaev.rest.scenario.ScenarioApi.TENANT_SCENARIO_URI;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Grant;
import io.openaev.database.model.InjectTestStatus;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.InjectTestStatusRepository;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.InjectTestStatusFixture;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.PlatformRoleFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.TenantRoleFixture;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.InjectTestStatusComposer;
import io.openaev.utils.fixtures.composers.PlatformRoleComposer;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.fixtures.composers.TenantGroupComposer;
import io.openaev.utils.fixtures.composers.TenantRoleComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupFixture;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.RowTenantScope;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * A test status read by its id takes the read right on the simulation or scenario of its inject,
 * and each route answers only the test statuses of its own kind of parent. The caller is a member
 * of the default tenant; every right it holds comes from the arrangement of the test.
 */
@TestInstance(PER_CLASS)
@Transactional
@DisplayName("Reading a test status by id takes the read right on its parent")
class InjectTestStatusReadRightTest extends IntegrationTest {

  static final String TEST_STATUS_PATH = "/injects/test/{testId}";

  /** The field of the test status id in a response; an error body echoes the requested id. */
  static final String STATUS_ID_FIELD = "status_id";

  @Autowired private MockMvc mvc;
  @Autowired private RowTenantScope rowTenantScope;
  @Autowired private TenantScopedTransaction tenantScopedTransaction;
  @Autowired private InjectorContractFixture injectorContractFixture;
  @Autowired private ExerciseComposer simulationComposer;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private InjectTestStatusComposer injectTestStatusComposer;
  @Autowired private TenantGroupComposer tenantGroupComposer;
  @Autowired private TenantRoleComposer tenantRoleComposer;
  @Autowired private PlatformGroupComposer platformGroupComposer;
  @Autowired private PlatformRoleComposer platformRoleComposer;
  @Autowired private InjectTestStatusRepository injectTestStatusRepository;

  /** The kind of parent of an inject, with the routes that read its test statuses. */
  enum Parent {
    SIMULATION(EXERCISE_URI, TENANT_EXERCISE_URI, Grant.GRANT_RESOURCE_TYPE.SIMULATION),
    SCENARIO(SCENARIO_URI, TENANT_SCENARIO_URI, Grant.GRANT_RESOURCE_TYPE.SCENARIO);

    final String uri;
    final String tenantUri;
    final Grant.GRANT_RESOURCE_TYPE grantType;

    Parent(String uri, String tenantUri, Grant.GRANT_RESOURCE_TYPE grantType) {
      this.uri = uri;
      this.tenantUri = tenantUri;
      this.grantType = grantType;
    }

    Parent other() {
      return this == SIMULATION ? SCENARIO : SIMULATION;
    }
  }

  /** The two URL forms of each route. */
  enum UrlForm {
    PLAIN,
    TENANT_PREFIXED
  }

  /** A non-administrator caller, by the right it holds in the default tenant. */
  enum Caller {
    OBSERVER_OF_PARENT,
    ASSESSMENT_READER,
    TENANT_SUPERUSER,
    OBSERVER_OF_OTHER_PARENT,
    WITHOUT_RIGHT,
    PLATFORM_SUPERUSER
  }

  /** A parent with one inject and its test status, and a second parent of the same kind. */
  private record Seeded(String parentId, String otherParentId, String testId) {}

  private Seeded simulation;
  private Seeded scenario;

  @BeforeEach
  void seed() {
    simulationComposer.reset();
    scenarioComposer.reset();
    injectComposer.reset();
    injectTestStatusComposer.reset();
    tenantGroupComposer.reset();
    tenantRoleComposer.reset();
    platformGroupComposer.reset();
    platformRoleComposer.reset();
    rowTenantScope.write(
        Tenant.DEFAULT_TENANT_UUID,
        () -> {
          simulation = seedTestStatus(Parent.SIMULATION);
          scenario = seedTestStatus(Parent.SCENARIO);
        });
    RowTenantScope.flushPendingWrites(entityManager);
  }

  static Stream<Arguments> callersWithTheRight() {
    return rows(Caller.OBSERVER_OF_PARENT, Caller.ASSESSMENT_READER, Caller.TENANT_SUPERUSER);
  }

  static Stream<Arguments> callersWithoutTheRight() {
    return rows(Caller.OBSERVER_OF_OTHER_PARENT, Caller.WITHOUT_RIGHT, Caller.PLATFORM_SUPERUSER);
  }

  static Stream<Arguments> routes() {
    return Stream.of(Parent.values())
        .flatMap(parent -> Stream.of(UrlForm.values()).map(form -> Arguments.of(parent, form)));
  }

  /** Each of {@code holders} (a caller or a right) on each route. */
  static Stream<Arguments> rows(Object... holders) {
    return Stream.of(holders)
        .flatMap(
            holder -> routes().map(route -> Arguments.of(holder, route.get()[0], route.get()[1])));
  }

  @Nested
  @DisplayName("As a member of the tenant")
  class AsMember {

    @ParameterizedTest(name = "{0} on the {1} route, {2}")
    @MethodSource(
        "io.openaev.rest.inject_test_status.InjectTestStatusReadRightTest#callersWithoutTheRight")
    @WithMockUser(autoJoinDefaultTenant = true)
    @DisplayName("given no read right on the parent, should refuse the test status")
    void given_noReadRightOnParent_should_refuseTestStatus(
        Caller caller, Parent parent, UrlForm form) throws Exception {
      // Arrange
      Seeded seeded = seededOf(parent);
      holdRight(caller, parent, seeded);
      assertThat(testStatusExists(seeded.testId())).as("witness: the test status exists").isTrue();

      // Act
      MockHttpServletResponse response = read(parent, form, seeded.testId());

      // Assert
      assertThat(response.getStatus()).as("status of the read").isEqualTo(403);
      assertThat(response.getContentAsString()).doesNotContain(STATUS_ID_FIELD);
    }

    @ParameterizedTest(name = "{0} on the {1} route, {2}")
    @MethodSource(
        "io.openaev.rest.inject_test_status.InjectTestStatusReadRightTest#callersWithTheRight")
    @WithMockUser(autoJoinDefaultTenant = true)
    @DisplayName("given the read right on the parent, should return the test status")
    void given_readRightOnParent_should_returnTestStatus(Caller caller, Parent parent, UrlForm form)
        throws Exception {
      // Arrange
      Seeded seeded = seededOf(parent);
      holdRight(caller, parent, seeded);

      // Act
      MockHttpServletResponse response = read(parent, form, seeded.testId());

      // Assert
      assertThat(response.getStatus()).as("status of the read").isEqualTo(200);
      assertThatJson(response.getContentAsString())
          .node(STATUS_ID_FIELD)
          .isEqualTo(seeded.testId());
    }
  }

  @Nested
  @DisplayName("As an administrator")
  class AsAdministrator {

    @ParameterizedTest(name = "{0} route, {1}")
    @MethodSource("io.openaev.rest.inject_test_status.InjectTestStatusReadRightTest#routes")
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("given a test status of the other kind of parent, should answer not found")
    void given_testStatusOfOtherKindOfParent_should_answerNotFound(Parent parent, UrlForm form)
        throws Exception {
      // Arrange
      String testId = seededOf(parent.other()).testId();
      assertThat(testStatusExists(testId)).as("witness: the test status exists").isTrue();

      // Act
      MockHttpServletResponse response = read(parent, form, testId);

      // Assert
      assertThat(response.getStatus()).as("status of the read").isEqualTo(404);
      assertThat(response.getContentAsString()).doesNotContain(STATUS_ID_FIELD);
    }

    @ParameterizedTest(name = "{0} route, {1}")
    @MethodSource("io.openaev.rest.inject_test_status.InjectTestStatusReadRightTest#routes")
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("given a test status of the kind of parent of the route, should return it")
    void given_testStatusOfKindOfRoute_should_returnIt(Parent parent, UrlForm form)
        throws Exception {
      // Arrange
      String testId = seededOf(parent).testId();

      // Act
      MockHttpServletResponse response = read(parent, form, testId);

      // Assert
      assertThat(response.getStatus()).as("status of the read").isEqualTo(200);
      assertThatJson(response.getContentAsString()).node(STATUS_ID_FIELD).isEqualTo(testId);
    }
  }

  // -- HELPERS --

  private Seeded seedTestStatus(Parent parent) {
    InjectTestStatusComposer.Composer testStatus =
        injectTestStatusComposer.forInjectTestStatus(
            InjectTestStatusFixture.createSuccessInjectStatus());
    InjectComposer.Composer inject =
        injectComposer
            .forInject(
                InjectFixture.getInjectForEmailContract(
                    injectorContractFixture.getWellKnownSingleEmailContract()))
            .withInjectTestStatus(testStatus);
    inject.persist();
    testStatus.persist();
    String parentId = newParent(parent, inject);
    String otherParentId = newParent(parent, null);
    return new Seeded(parentId, otherParentId, testStatus.get().getId());
  }

  private String newParent(Parent parent, InjectComposer.Composer inject) {
    if (parent == Parent.SIMULATION) {
      var composer = simulationComposer.forExercise(ExerciseFixture.createDefaultExercise());
      return (inject == null ? composer : composer.withInject(inject)).persist().get().getId();
    }
    var composer = scenarioComposer.forScenario(ScenarioFixture.getScenario());
    return (inject == null ? composer : composer.withInject(inject)).persist().get().getId();
  }

  private Seeded seededOf(Parent parent) {
    return parent == Parent.SIMULATION ? simulation : scenario;
  }

  private void holdRight(Caller caller, Parent parent, Seeded seeded) {
    switch (caller) {
      case OBSERVER_OF_PARENT ->
          addGrantToCurrentUser(parent.grantType, Grant.GRANT_TYPE.OBSERVER, seeded.parentId());
      case OBSERVER_OF_OTHER_PARENT ->
          addGrantToCurrentUser(
              parent.grantType, Grant.GRANT_TYPE.OBSERVER, seeded.otherParentId());
      case ASSESSMENT_READER -> joinTenantGroup(Capability.ACCESS_ASSESSMENT);
      case TENANT_SUPERUSER -> joinTenantGroup(Capability.BYPASS);
      case PLATFORM_SUPERUSER -> joinPlatformSuperuserGroup();
      case WITHOUT_RIGHT -> {}
    }
  }

  private void joinTenantGroup(Capability capability) {
    var group = TenantGroupFixture.getGroup("read-right-" + UUID.randomUUID());
    group.setUsers(List.of(currentUser()));
    tenantGroupComposer
        .forGroup(group)
        .withRole(tenantRoleComposer.forRole(TenantRoleFixture.getRole(Set.of(capability))))
        .persist();
    refreshCaller();
  }

  private void joinPlatformSuperuserGroup() {
    var group = PlatformGroupFixture.getPlatformGroup("read-right-" + UUID.randomUUID());
    group.setUsers(List.of(currentUser()));
    platformGroupComposer
        .forPlatformGroup(group)
        .withRole(
            platformRoleComposer.forPlatformRole(
                PlatformRoleFixture.getPlatformRole(
                    "read-right-" + UUID.randomUUID(), Set.of(Capability.BYPASS))))
        .persist();
    refreshCaller();
  }

  private User currentUser() {
    return entityManager.find(User.class, testUserHolder.get().getId());
  }

  private void refreshCaller() {
    entityManager.flush();
    entityManager.clear();
    testUserHolder.refreshSecurityContext();
  }

  /** Reads the row in the tenant that owns it, after the pending writes reach the database. */
  private boolean testStatusExists(String testId) {
    entityManager.flush();
    entityManager.clear();
    return tenantScopedTransaction.executeOnCurrentTransaction(
        TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
        () ->
            injectTestStatusRepository
                .findById(testId)
                .map(InjectTestStatus::getInject)
                .isPresent());
  }

  private MockHttpServletResponse read(Parent parent, UrlForm form, String testId)
      throws Exception {
    var request =
        form == UrlForm.PLAIN
            ? get(parent.uri + TEST_STATUS_PATH, testId)
            : get(parent.tenantUri + TEST_STATUS_PATH, Tenant.DEFAULT_TENANT_UUID, testId);
    return mvc.perform(request).andReturn().getResponse();
  }
}
