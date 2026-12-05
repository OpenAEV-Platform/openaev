package io.openaev.rest.inject_expectation_trace;

import static io.openaev.rest.inject_expectation_trace.InjectExpectationTraceApi.INJECT_EXPECTATION_TRACES_URI;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.TenantRepository;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.tenants.TenantFixture;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * A trace is attached to an inject expectation of the request's tenant: the expectation is found
 * through its inject in the tenant of the request, and an id outside that tenant answers not found
 * before any trace is written. The caller writes in the default tenant (tenant B), the other
 * expectation belongs to tenant A.
 *
 * <p>Rows are committed with raw JDBC and read back the same way, so the state after a refused
 * request is the one other requests see.
 */
@DisplayName("Inject expectation traces are written on expectations of the request's tenant")
class InjectExpectationTraceTenantScopeApiTest extends IntegrationTest {

  private static final String TENANT_B = Tenant.DEFAULT_TENANT_UUID;
  private static final String TENANT_ROUTE =
      "/api/tenants/" + TENANT_B + "/inject-expectations-traces";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private TenantIsolationTestHelper tenantHelper;

  private String tenantA;
  private final List<String> injects = new ArrayList<>();
  private final List<String> collectors = new ArrayList<>();
  private final List<String> platforms = new ArrayList<>();

  @BeforeEach
  void createTenantA() {
    tenantA =
        tenantRepository
            .save(TenantFixture.getTenant("trace-scope-a-" + UUID.randomUUID()))
            .getId();
  }

  @AfterEach
  void cleanup() {
    injects.forEach(
        id -> {
          jdbc.update(
              "DELETE FROM injects_expectations_traces WHERE inject_expectation_trace_expectation"
                  + " IN (SELECT inject_expectation_id FROM injects_expectations WHERE inject_id = ?)",
              id);
          jdbc.update("DELETE FROM injects_expectations WHERE inject_id = ?", id);
          jdbc.update("DELETE FROM injects WHERE inject_id = ?", id);
        });
    collectors.forEach(id -> jdbc.update("DELETE FROM collectors WHERE collector_id = ?", id));
    platforms.forEach(id -> jdbc.update("DELETE FROM assets WHERE asset_id = ?", id));
    injects.clear();
    collectors.clear();
    platforms.clear();
    tenantHelper.deleteCommittedTenants(tenantA);
  }

  /** A write of one trace, as a single post or inside a bulk, on the tenant or the short route. */
  record TraceWrite(String name, String route, boolean bulk) {

    @Override
    public String toString() {
      return name;
    }

    MockHttpServletRequestBuilder request(Seeded seeded) {
      String trace =
          "{\"inject_expectation_trace_expectation\":\""
              + seeded.expectationId()
              + "\",\"inject_expectation_trace_source_id\":\""
              + seeded.collectorId()
              + "\",\"inject_expectation_trace_alert_name\":\"alert\","
              + "\"inject_expectation_trace_alert_link\":\"https://alerts.example.com/1\","
              + "\"inject_expectation_trace_date\":\"2026-01-01T00:00:00Z\"}";
      return post(bulk ? route + "/bulk" : route)
          .content(bulk ? "{\"expectation_traces\":[" + trace + "]}" : trace)
          .contentType(MediaType.APPLICATION_JSON)
          .accept(MediaType.APPLICATION_JSON)
          .with(csrf());
    }
  }

  record Seeded(String expectationId, String collectorId, String platformId) {}

  static Stream<TraceWrite> writes() {
    return Stream.of(
        new TraceWrite("single post, tenant route", TENANT_ROUTE, false),
        new TraceWrite("bulk post, tenant route", TENANT_ROUTE, true),
        new TraceWrite("single post, short route", INJECT_EXPECTATION_TRACES_URI, false),
        new TraceWrite("bulk post, short route", INJECT_EXPECTATION_TRACES_URI, true));
  }

  static Stream<TraceWrite> tenantRouteWrites() {
    return writes().filter(write -> write.route().equals(TENANT_ROUTE));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("writes")
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_ASSESSMENT},
      autoJoinDefaultTenant = true)
  @DisplayName(
      "given an expectation of tenant A and a member of tenant B who may write simulations,"
          + " should answer not found and write no trace")
  void given_expectationOfTenantA_should_answerNotFoundAndWriteNoTrace(TraceWrite write)
      throws Exception {
    // Arrange
    Seeded seeded = seed(tenantA, TENANT_B);

    // Act
    MockHttpServletResponse response = mvc.perform(write.request(seeded)).andReturn().getResponse();
    int status = response.getStatus();
    String body = response.getContentAsString();

    // Assert
    assertSoftly(
        softly -> {
          softly.assertThat(status).as(body).isEqualTo(404);
          softly.assertThat(traceCount(seeded)).as("traces of the expectation").isZero();
        });
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("tenantRouteWrites")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  @DisplayName(
      "given an expectation of tenant A and an administrator writing in tenant B,"
          + " should answer not found and write no trace")
  void given_expectationOfTenantAAndAdmin_should_answerNotFoundAndWriteNoTrace(TraceWrite write)
      throws Exception {
    // Arrange
    Seeded seeded = seed(tenantA, TENANT_B);

    // Act
    MockHttpServletResponse response = mvc.perform(write.request(seeded)).andReturn().getResponse();
    int status = response.getStatus();
    String body = response.getContentAsString();

    // Assert
    assertSoftly(
        softly -> {
          softly.assertThat(status).as(body).isEqualTo(404);
          softly.assertThat(traceCount(seeded)).as("traces of the expectation").isZero();
        });
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("writes")
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_ASSESSMENT},
      autoJoinDefaultTenant = true)
  @DisplayName(
      "given an expectation of tenant B and a member of tenant B who may write simulations,"
          + " should insert the trace")
  void given_expectationOfOwnTenant_should_insertTrace(TraceWrite write) throws Exception {
    // Arrange
    Seeded seeded = seed(TENANT_B, TENANT_B);

    // Act
    MockHttpServletResponse response = mvc.perform(write.request(seeded)).andReturn().getResponse();
    int status = response.getStatus();
    String body = response.getContentAsString();

    // Assert
    assertThat(status).as(body).isEqualTo(200);
    assertThat(traceCount(seeded)).isEqualTo(1);
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_ASSESSMENT},
      autoJoinDefaultTenant = true)
  @DisplayName(
      "given a bulk naming an expectation of tenant B and one of tenant A, should write no trace")
  void given_bulkWithOneExpectationOfTenantA_should_writeNoTrace() throws Exception {
    // Arrange
    Seeded own = seed(TENANT_B, TENANT_B);
    Seeded other = seed(tenantA, TENANT_B);
    String bulk =
        "{\"expectation_traces\":["
            + trace(own.expectationId(), own.collectorId())
            + ","
            + trace(other.expectationId(), own.collectorId())
            + "]}";

    // Act
    MockHttpServletResponse response =
        mvc.perform(
                post(TENANT_ROUTE + "/bulk")
                    .content(bulk)
                    .contentType(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andReturn()
            .getResponse();
    int status = response.getStatus();
    String body = response.getContentAsString();

    // Assert
    assertSoftly(
        softly -> {
          softly.assertThat(status).as(body).isEqualTo(404);
          softly.assertThat(traceCount(own)).as("traces of own expectation").isZero();
          softly.assertThat(traceCount(other)).as("traces of the other expectation").isZero();
        });
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("countCases")
  @WithMockUser(
      withCapabilities = {Capability.MANAGE_ASSESSMENT},
      autoJoinDefaultTenant = true)
  @DisplayName(
      "given a trace on an expectation, should count it only when the expectation is of tenant B")
  void given_traceOnExpectation_should_countOnlyOfOwnTenant(CountCase countCase) throws Exception {
    // Arrange
    Seeded seeded = seed(countCase.injectTenant(this), TENANT_B);
    jdbc.update(
        "INSERT INTO injects_expectations_traces (inject_expectation_trace_id,"
            + " inject_expectation_trace_expectation, inject_expectation_trace_source_id,"
            + " inject_expectation_trace_alert_link, inject_expectation_trace_alert_name,"
            + " inject_expectation_trace_date, inject_expectation_trace_created_at,"
            + " inject_expectation_trace_updated_at) VALUES (?, ?, ?, ?, ?, now(), now(), now())",
        UUID.randomUUID().toString(),
        seeded.expectationId(),
        seeded.platformId(),
        "https://alerts.example.com/3",
        "alert");

    // Act
    MockHttpServletResponse response =
        mvc.perform(
                get(TENANT_ROUTE + "/count")
                    .param("injectExpectationId", seeded.expectationId())
                    .param("sourceId", seeded.platformId())
                    .param("expectationResultSourceType", "security_platform"))
            .andReturn()
            .getResponse();
    int status = response.getStatus();
    String body = response.getContentAsString();

    // Assert
    assertThat(status).as(body).isEqualTo(200);
    assertThat(body).isEqualTo(countCase.expectedCount());
  }

  /** A trace on an expectation of the given tenant, and the count the caller of tenant B reads. */
  record CountCase(String name, boolean ofTenantA, String expectedCount) {

    @Override
    public String toString() {
      return name;
    }

    String injectTenant(InjectExpectationTraceTenantScopeApiTest test) {
      return ofTenantA ? test.tenantA : TENANT_B;
    }
  }

  static Stream<CountCase> countCases() {
    return Stream.of(
        new CountCase("expectation of tenant A", true, "0"),
        new CountCase("expectation of tenant B", false, "1"));
  }

  private static String trace(String expectationId, String collectorId) {
    return "{\"inject_expectation_trace_expectation\":\""
        + expectationId
        + "\",\"inject_expectation_trace_source_id\":\""
        + collectorId
        + "\",\"inject_expectation_trace_alert_name\":\"alert\","
        + "\"inject_expectation_trace_alert_link\":\"https://alerts.example.com/2\","
        + "\"inject_expectation_trace_date\":\"2026-01-01T00:00:00Z\"}";
  }

  /**
   * An expectation of an inject of {@code injectTenant}, and a collector of {@code collectorTenant}
   * with its security platform: the request answers as the collector's tenant.
   */
  private Seeded seed(String injectTenant, String collectorTenant) {
    String injectId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO injects (inject_id, tenant_id, inject_title, inject_all_teams,"
            + " inject_enabled, inject_depends_duration) VALUES (?, ?, ?, false, true, 0)",
        injectId,
        injectTenant,
        "trace-scope-inject-" + injectId);
    injects.add(injectId);
    String expectationId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO injects_expectations (inject_expectation_id, inject_id,"
            + " inject_expectation_type, inject_expiration_time,"
            + " inject_expectation_created_at, inject_expectation_updated_at)"
            + " VALUES (?, ?, 'MANUAL', 3600, now(), now())",
        expectationId,
        injectId);
    String platformId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO assets (asset_id, asset_name, asset_type, asset_created_at, asset_updated_at,"
            + " tenant_id, security_platform_type) VALUES (?, ?, 'SecurityPlatform', now(), now(),"
            + " ?, 'SIEM')",
        platformId,
        "trace-scope-platform-" + platformId,
        collectorTenant);
    platforms.add(platformId);
    String collectorId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO collectors (collector_id, collector_name, collector_type, collector_period,"
            + " tenant_id, collector_security_platform) VALUES (?, ?, 'trace-scope', 60, ?, ?)",
        collectorId,
        "trace-scope-collector-" + collectorId,
        collectorTenant,
        platformId);
    collectors.add(collectorId);
    return new Seeded(expectationId, collectorId, platformId);
  }

  private int traceCount(Seeded seeded) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM injects_expectations_traces"
            + " WHERE inject_expectation_trace_expectation = ?",
        Integer.class,
        seeded.expectationId());
  }
}
