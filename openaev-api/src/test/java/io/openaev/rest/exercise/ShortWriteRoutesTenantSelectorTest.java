package io.openaev.rest.exercise;

import static io.openaev.rest.exercise.ExerciseApi.EXERCISE_URI;
import static io.openaev.rest.expectation.ExpectationApi.INJECTS_EXPECTATIONS_URI;
import static io.openaev.rest.scenario.ScenarioApi.SCENARIO_URI;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import io.openaev.database.audit.BaseEvent;
import io.openaev.database.model.BaseInjectExpectation;
import io.openaev.database.model.LessonsCategory;
import io.openaev.database.model.Log;
import io.openaev.database.model.Objective;
import io.openaev.database.model.Variable;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.PayloadApplicationEvent;
import org.springframework.context.event.ApplicationEventMulticaster;
import org.springframework.context.support.AbstractApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * The short write routes of rows with no tenant column (objectives, lessons, logs, variables) carry
 * {@code @RequireTenantSelector}. A caller of several tenants that sends no {@code X-Tenant-Ids} is
 * scoped to the default tenant, so the write names one tenant and the live update of the row
 * carries it. A caller of one tenant is scoped to that tenant, and a header naming a tenant of the
 * caller is accepted.
 *
 * <p>The tenant of an event is read from the listener of the application context, the way the
 * stream reads it, and the row's tenant is its parent's, read with raw JDBC.
 */
@WithMockUser(isAdmin = true)
@DisplayName("Short write routes of rows with no tenant column resolve one tenant")
class ShortWriteRoutesTenantSelectorTest extends ByIdRequestScopeTestBase {

  @Autowired private JdbcTemplate jdbc;
  @Autowired private ConfigurableApplicationContext applicationContext;

  private final List<BaseEvent> publishedEvents = new CopyOnWriteArrayList<>();
  private final ApplicationListener<PayloadApplicationEvent<?>> eventRecorder =
      event -> {
        if (event.getPayload() instanceof BaseEvent baseEvent) {
          publishedEvents.add(baseEvent);
        }
      };

  @BeforeEach
  void recordEvents() {
    publishedEvents.clear();
    applicationContext.addApplicationListener(eventRecorder);
  }

  @AfterEach
  void stopRecordingEvents() {
    applicationContext
        .getBean(
            AbstractApplicationContext.APPLICATION_EVENT_MULTICASTER_BEAN_NAME,
            ApplicationEventMulticaster.class)
        .removeApplicationListener(eventRecorder);
    publishedEvents.clear();
  }

  /** A write of a row with no tenant column: the request, the type of the row and its table. */
  record ShortWrite(
      String name,
      Parent parent,
      String path,
      String body,
      Class<?> rowType,
      String table,
      String parentColumn) {

    @Override
    public String toString() {
      return name;
    }
  }

  enum Parent {
    SIMULATION,
    SCENARIO
  }

  static Stream<ShortWrite> shortWrites() {
    return Stream.of(
        new ShortWrite(
            "objective of a simulation",
            Parent.SIMULATION,
            EXERCISE_URI + "/{id}/objectives",
            "{\"objective_title\":\"objective\",\"objective_priority\":1}",
            Objective.class,
            "objectives",
            "objective_exercise"),
        new ShortWrite(
            "log of a simulation",
            Parent.SIMULATION,
            EXERCISE_URI + "/{id}/logs",
            "{\"log_title\":\"log\",\"log_content\":\"content\",\"log_tags\":[]}",
            Log.class,
            "logs",
            "log_exercise"),
        new ShortWrite(
            "variable of a simulation",
            Parent.SIMULATION,
            EXERCISE_URI + "/{id}/variables",
            "{\"variable_key\":\"variable_key\",\"variable_value\":\"value\"}",
            Variable.class,
            "variables",
            "variable_exercise"),
        new ShortWrite(
            "lessons category of a scenario",
            Parent.SCENARIO,
            SCENARIO_URI + "/{id}/lessons_categories",
            "{\"lessons_category_name\":\"category\",\"lessons_category_order\":1}",
            LessonsCategory.class,
            "lessons_categories",
            "lessons_category_scenario"));
  }

  @Nested
  @DisplayName("Caller of several tenants")
  class CallerOfSeveralTenants {

    @ParameterizedTest(name = "{0}")
    @MethodSource("io.openaev.rest.exercise.ShortWriteRoutesTenantSelectorTest#shortWrites")
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName(
        "given a parent of a member tenant and no header, should not find the parent and write"
            + " nothing")
    void given_parentOfMemberTenantAndNoHeader_should_notFindParent(ShortWrite write)
        throws Exception {
      // Arrange
      String parentId = seedParent(write, memberTenant);

      // Act
      int status = send(write, parentId, null);

      // Assert
      assertThat(status).isEqualTo(404);
      assertThat(rowCount(write, parentId)).isZero();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("io.openaev.rest.exercise.ShortWriteRoutesTenantSelectorTest#shortWrites")
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName(
        "given a parent of the default tenant and no header, should write it and attribute the"
            + " live update to the default tenant")
    void given_parentOfDefaultTenantAndNoHeader_should_attributeToDefaultTenant(ShortWrite write)
        throws Exception {
      // Arrange
      String parentId = seedParent(write, DEFAULT_TENANT);

      // Act
      int status = send(write, parentId, null);

      // Assert
      assertThat(status).isEqualTo(200);
      assertThat(rowCount(write, parentId)).isEqualTo(1);
      assertAttributedTo(write, DEFAULT_TENANT);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("io.openaev.rest.exercise.ShortWriteRoutesTenantSelectorTest#shortWrites")
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName(
        "given a parent of a member tenant and a header naming it, should attribute the live"
            + " update to that tenant")
    void given_parentOfMemberTenantAndHeader_should_attributeToThatTenant(ShortWrite write)
        throws Exception {
      // Arrange
      String parentId = seedParent(write, memberTenant);

      // Act
      int status = send(write, parentId, memberTenant);

      // Assert
      assertThat(status).isEqualTo(200);
      assertThat(rowCount(write, parentId)).isEqualTo(1);
      assertAttributedTo(write, memberTenant);
    }
  }

  @Nested
  @DisplayName("Caller of one tenant")
  class CallerOfOneTenant {

    @ParameterizedTest(name = "{0}")
    @MethodSource("io.openaev.rest.exercise.ShortWriteRoutesTenantSelectorTest#shortWrites")
    @DisplayName(
        "given a parent of its tenant and no header, should write it and attribute the live update"
            + " to that tenant")
    void given_parentOfItsTenantAndNoHeader_should_attributeToItsTenant(ShortWrite write)
        throws Exception {
      // Arrange
      String parentId = seedParent(write, memberTenant);

      // Act
      int status = send(write, parentId, null);

      // Assert
      assertThat(status).isEqualTo(200);
      assertThat(rowCount(write, parentId)).isEqualTo(1);
      assertAttributedTo(write, memberTenant);
    }
  }

  @Nested
  @DisplayName("Collector answering an expectation")
  class CollectorAnswer {

    @Test
    @DisplayName(
        "given a collector of one tenant and no header, should answer in its tenant and attribute"
            + " the live update to it")
    void given_collectorOfOneTenantAndNoHeader_should_attributeToItsTenant() throws Exception {
      // Arrange
      SeededExpectation seeded = seedExpectation(memberTenant);

      // Act
      int status = answer(seeded, null);

      // Assert
      assertThat(status).isEqualTo(200);
      assertExpectationEventsAttributedTo(memberTenant);
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName(
        "given a collector of several tenants and a header naming the tenant, should attribute the"
            + " live update to that tenant")
    void given_collectorOfSeveralTenantsAndHeader_should_attributeToThatTenant() throws Exception {
      // Arrange
      SeededExpectation seeded = seedExpectation(memberTenant);

      // Act
      int status = answer(seeded, memberTenant);

      // Assert
      assertThat(status).isEqualTo(200);
      assertExpectationEventsAttributedTo(memberTenant);
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName(
        "given a collector of several tenants and no header, should not find the expectation of a"
            + " member tenant")
    void given_collectorOfSeveralTenantsAndNoHeader_should_notFindExpectationOfMemberTenant()
        throws Exception {
      // Arrange
      SeededExpectation seeded = seedExpectation(memberTenant);

      // Act
      int status = answer(seeded, null);

      // Assert
      assertThat(status).isEqualTo(404);
      assertThat(publishedEvents)
          .noneMatch(event -> event.getInstance() instanceof BaseInjectExpectation);
    }
  }

  private record SeededExpectation(String expectationId, String collectorId) {}

  private SeededExpectation seedExpectation(String tenantId) {
    String injectId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO injects (inject_id, tenant_id, inject_title, inject_all_teams,"
            + " inject_enabled, inject_depends_duration) VALUES (?, ?, ?, false, true, 0)",
        injectId,
        tenantId,
        "short-write-inject-" + injectId);
    String assetId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO assets (asset_id, asset_name, asset_type, asset_created_at, asset_updated_at,"
            + " tenant_id, asset_hostname, endpoint_platform, endpoint_arch)"
            + " VALUES (?, ?, 'Endpoint', now(), now(), ?, ?, 'Linux', 'x86_64')",
        assetId,
        "short-write-endpoint-" + assetId,
        tenantId,
        "short-write-endpoint-" + assetId);
    String collectorId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO collectors (collector_id, collector_name, collector_type, collector_period,"
            + " tenant_id, collector_supported_expectation_types)"
            + " VALUES (?, ?, 'short-write', 60, ?, ARRAY['DETECTION'])",
        collectorId,
        "short-write-collector-" + collectorId,
        tenantId);
    String expectationId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO injects_expectations (inject_expectation_id, inject_id,"
            + " inject_expectation_type, inject_expiration_time, asset_id,"
            + " inject_expectation_created_at, inject_expectation_updated_at)"
            + " VALUES (?, ?, 'DETECTION', 3600, ?, now(), now())",
        expectationId,
        injectId,
        assetId);
    return new SeededExpectation(expectationId, collectorId);
  }

  private int answer(SeededExpectation seeded, String headerTenant) throws Exception {
    MockHttpServletRequestBuilder request =
        put(INJECTS_EXPECTATIONS_URI + "/" + seeded.expectationId())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"collector_id\":\"" + seeded.collectorId() + "\",\"is_success\":true}")
            .with(csrf());
    if (headerTenant != null) {
      request.header("X-Tenant-Ids", headerTenant);
    }
    return mvc.perform(request).andReturn().getResponse().getStatus();
  }

  private void assertExpectationEventsAttributedTo(String tenantId) {
    List<BaseEvent> ofExpectation =
        publishedEvents.stream()
            .filter(event -> event.getInstance() instanceof BaseInjectExpectation)
            .toList();
    assertThat(ofExpectation).as("the live updates of the expectation").isNotEmpty();
    assertThat(ofExpectation)
        .allSatisfy(
            event -> {
              assertThat(event.getTenantId()).isEqualTo(tenantId);
              assertThat(event.isTenantAttributed()).isTrue();
            });
  }

  // -- SEEDING AND REQUESTS --

  private String seedParent(ShortWrite write, String tenantId) {
    return write.parent() == Parent.SIMULATION ? seedSimulation(tenantId) : seedScenario(tenantId);
  }

  private int send(ShortWrite write, String parentId, String headerTenant) throws Exception {
    MockHttpServletRequestBuilder request =
        post(write.path().replace("{id}", parentId))
            .contentType(MediaType.APPLICATION_JSON)
            .content(write.body())
            .with(csrf());
    if (headerTenant != null) {
      request.header("X-Tenant-Ids", headerTenant);
    }
    ResultActions result = mvc.perform(request);
    return result.andReturn().getResponse().getStatus();
  }

  private int rowCount(ShortWrite write, String parentId) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM " + write.table() + " WHERE " + write.parentColumn() + " = ?",
        Integer.class,
        parentId);
  }

  private void assertAttributedTo(ShortWrite write, String tenantId) {
    List<BaseEvent> ofRow =
        publishedEvents.stream()
            .filter(event -> write.rowType().isInstance(event.getInstance()))
            .toList();
    assertThat(ofRow).as("the live updates of the written row").isNotEmpty();
    assertThat(ofRow)
        .allSatisfy(
            event -> {
              assertThat(event.getTenantId()).isEqualTo(tenantId);
              assertThat(event.isTenantAttributed()).isTrue();
            });
  }
}
