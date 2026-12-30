package io.openaev.rest.inject_expectation_trace;

import static io.openaev.config.TenantUriUtils.TENANT_ID_PATH_VARIABLE;
import static io.openaev.rest.inject_expectation_trace.InjectExpectationTraceApi.INJECT_EXPECTATION_TRACES_URI;
import static io.openaev.rest.inject_expectation_trace.InjectExpectationTraceApi.TENANT_INJECT_EXPECTATION_TRACES_URI;
import static io.openaev.service.InjectExpectationService.SECURITY_PLATFORM;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.BaseInjectExpectation;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Collector;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectExpectationTrace;
import io.openaev.database.model.SecurityPlatform;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.CollectorRepository;
import io.openaev.database.repository.InjectExpectationRepository;
import io.openaev.database.repository.InjectExpectationTraceRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.SecurityPlatformRepository;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.CollectorFixture;
import io.openaev.utils.fixtures.InjectExpectationFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.SecurityPlatformFixture;
import io.openaev.utils.fixtures.tenants.TenantFixture;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.RowTenantScope;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * A trace is attached to an inject expectation of the request's tenant: the expectation is found
 * through its inject in the tenant of the request, and an id outside that tenant answers not found
 * before any trace is written. The caller writes in the default tenant (tenant B), the other
 * expectation belongs to tenant A. Every seeded expectation carries one trace, so a read of the
 * traces of an expectation always has a row to find.
 *
 * <p>A refused write runs outside the test transaction: the state read after it is the committed
 * one. Rows are read through the repositories, in the scope of the tenant that owns them.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@DisplayName("Inject expectation traces are written on expectations of the request's tenant")
class InjectExpectationTraceTenantScopeApiTest extends IntegrationTest {

  private static final String TENANT_B = Tenant.DEFAULT_TENANT_UUID;
  private static final String TENANT_ROUTE =
      TENANT_INJECT_EXPECTATION_TRACES_URI.replace("{" + TENANT_ID_PATH_VARIABLE + "}", TENANT_B);
  private static final String SEEDED_LINK = "https://alerts.example.com/seeded";
  private static final String WRITTEN_LINK = "https://alerts.example.com/written";
  private static final String WRITES =
      "io.openaev.rest.inject_expectation_trace.InjectExpectationTraceTenantScopeApiTest#writes";
  private static final String WRITES_ON_TENANT_ROUTE = WRITES + "OnTenantRoute";

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private RowTenantScope rowTenantScope;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private InjectRepository injectRepository;
  @Autowired private InjectExpectationRepository injectExpectationRepository;
  @Autowired private InjectExpectationTraceRepository injectExpectationTraceRepository;
  @Autowired private SecurityPlatformRepository securityPlatformRepository;
  @Autowired private CollectorRepository collectorRepository;

  private String tenantA;
  private final List<Seeded> seeded = new ArrayList<>();

  /** A write of one trace, as a single post or inside a bulk, on the tenant or the short route. */
  record TraceWrite(String name, String route, boolean bulk) {

    @Override
    public String toString() {
      return name;
    }

    MockHttpServletRequestBuilder request(Seeded... targets) {
      String traces =
          String.join(",", Stream.of(targets).map(target -> trace(target, targets[0])).toList());
      return post(bulk ? route + "/bulk" : route)
          .content(bulk ? "{\"expectation_traces\":[" + traces + "]}" : traces)
          .contentType(MediaType.APPLICATION_JSON)
          .accept(MediaType.APPLICATION_JSON)
          .with(csrf());
    }

    private static String trace(Seeded target, Seeded source) {
      return "{\"inject_expectation_trace_expectation\":\""
          + target.expectationId()
          + "\",\"inject_expectation_trace_source_id\":\""
          + source.collectorId()
          + "\",\"inject_expectation_trace_alert_name\":\"alert\","
          + "\"inject_expectation_trace_alert_link\":\""
          + WRITTEN_LINK
          + "\",\"inject_expectation_trace_date\":\"2026-01-01T00:00:00Z\"}";
    }
  }

  /** An expectation of an inject of {@code injectTenant}, and a collector of tenant B. */
  record Seeded(
      String injectTenant,
      String injectId,
      String expectationId,
      String collectorId,
      String platformId) {}

  static Stream<TraceWrite> writes() {
    return Stream.of(
        new TraceWrite("single post, tenant route", TENANT_ROUTE, false),
        new TraceWrite("bulk post, tenant route", TENANT_ROUTE, true),
        new TraceWrite("single post, short route", INJECT_EXPECTATION_TRACES_URI, false),
        new TraceWrite("bulk post, short route", INJECT_EXPECTATION_TRACES_URI, true));
  }

  static Stream<TraceWrite> writesOnTenantRoute() {
    return writes().filter(write -> write.route().equals(TENANT_ROUTE));
  }

  @BeforeEach
  void createTenantA() {
    seeded.clear();
    tenantA =
        tenantRepository
            .save(TenantFixture.getTenant("trace-scope-a-" + UUID.randomUUID()))
            .getId();
  }

  @Nested
  @DisplayName("A write naming an expectation of tenant A")
  class RefusedWrites {

    @AfterEach
    void deleteCommittedRows() {
      for (Seeded rows : seeded) {
        tenantTx.execute(
            TxCtx.forTenant(rows.injectTenant()),
            () -> injectRepository.deleteById(rows.injectId()));
        tenantTx.execute(
            TxCtx.forTenant(TENANT_B),
            () -> {
              collectorRepository
                  .findByIdAndTenantId(rows.collectorId(), TENANT_B)
                  .ifPresent(collectorRepository::delete);
              securityPlatformRepository.deleteById(rows.platformId());
            });
      }
      tenantHelper.deleteCommittedTenants(tenantA);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource(WRITES)
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_ASSESSMENT},
        autoJoinDefaultTenant = true)
    @DisplayName(
        "given an expectation of tenant A and a member of tenant B who may write simulations,"
            + " should answer not found and write no trace")
    void given_expectationOfTenantA_should_answerNotFoundAndWriteNoTrace(TraceWrite write)
        throws Exception {
      // Arrange
      Seeded other = seed(tenantA);

      // Act
      MockHttpServletResponse response =
          mvc.perform(write.request(other)).andReturn().getResponse();

      // Assert
      assertRefusedWithoutTrace(response, other);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource(WRITES_ON_TENANT_ROUTE)
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName(
        "given an expectation of tenant A and an administrator writing in tenant B,"
            + " should answer not found and write no trace")
    void given_expectationOfTenantAAndAdmin_should_answerNotFoundAndWriteNoTrace(TraceWrite write)
        throws Exception {
      // Arrange
      Seeded other = seed(tenantA);

      // Act
      MockHttpServletResponse response =
          mvc.perform(write.request(other)).andReturn().getResponse();

      // Assert
      assertRefusedWithoutTrace(response, other);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_ASSESSMENT},
        autoJoinDefaultTenant = true)
    @DisplayName(
        "given a bulk naming an expectation of tenant B and one of tenant A, should write no trace")
    void given_bulkWithOneExpectationOfTenantA_should_writeNoTrace() throws Exception {
      // Arrange
      Seeded own = seed(TENANT_B);
      Seeded other = seed(tenantA);
      TraceWrite bulk = new TraceWrite("bulk post, tenant route", TENANT_ROUTE, true);

      // Act
      MockHttpServletResponse response =
          mvc.perform(bulk.request(own, other)).andReturn().getResponse();

      // Assert
      assertRefusedWithoutTrace(response, own, other);
    }

    private void assertRefusedWithoutTrace(MockHttpServletResponse response, Seeded... targets)
        throws Exception {
      String body = response.getContentAsString();
      assertSoftly(
          softly -> {
            softly.assertThat(response.getStatus()).as(body).isEqualTo(404);
            for (Seeded target : targets) {
              softly
                  .assertThat(alertLinks(target))
                  .as("traces of the expectation of " + target.injectTenant())
                  .containsExactly(SEEDED_LINK);
            }
          });
    }
  }

  @Nested
  @DisplayName("A write naming an expectation of tenant B")
  class AcceptedWrites {

    @ParameterizedTest(name = "{0}")
    @MethodSource(WRITES)
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_ASSESSMENT},
        autoJoinDefaultTenant = true)
    @DisplayName(
        "given an expectation of tenant B and a member of tenant B who may write simulations,"
            + " should insert the trace")
    void given_expectationOfOwnTenant_should_insertTrace(TraceWrite write) throws Exception {
      // Arrange
      Seeded own = seed(TENANT_B);

      // Act
      MockHttpServletResponse response = mvc.perform(write.request(own)).andReturn().getResponse();

      // Assert
      assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
      assertThat(alertLinks(own)).containsExactlyInAnyOrder(SEEDED_LINK, WRITTEN_LINK);
    }
  }

  @Nested
  @DisplayName("The count of the alerts of an expectation")
  class Counts {

    @ParameterizedTest(name = "expectation of tenant A: {0}")
    @CsvSource({"true, 0", "false, 1"})
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_ASSESSMENT},
        autoJoinDefaultTenant = true)
    @DisplayName(
        "given a trace on an expectation, should count it only when the expectation is of tenant B")
    void given_traceOnExpectation_should_countOnlyOfOwnTenant(
        boolean ofTenantA, String expectedCount) throws Exception {
      // Arrange
      Seeded target = seed(ofTenantA ? tenantA : TENANT_B);
      assertThat(alertLinks(target)).as("trace of the expectation").containsExactly(SEEDED_LINK);

      // Act
      MockHttpServletResponse response =
          mvc.perform(
                  get(TENANT_ROUTE + "/count")
                      .param("injectExpectationId", target.expectationId())
                      .param("sourceId", target.platformId())
                      .param("expectationResultSourceType", SECURITY_PLATFORM))
              .andReturn()
              .getResponse();

      // Assert
      String body = response.getContentAsString();
      assertThat(response.getStatus()).as(body).isEqualTo(200);
      assertThatJson(body).node("expectation_trace_count").isEqualTo(expectedCount);
    }
  }

  /**
   * An expectation of an inject of {@code injectTenant} holding one trace, and a collector of
   * tenant B with its security platform: the request answers as the collector's tenant.
   */
  private Seeded seed(String injectTenant) {
    String suffix = UUID.randomUUID().toString();
    SecurityPlatform platform =
        SecurityPlatformFixture.createDefault("trace-scope-platform-" + suffix, "SIEM");
    Collector collector = CollectorFixture.createDefaultCollector("trace-scope-" + suffix);
    collector.setSecurityPlatform(platform);
    rowTenantScope.write(
        TENANT_B,
        () -> {
          securityPlatformRepository.save(platform);
          collectorRepository.save(collector);
        });
    Inject inject = InjectFixture.getDefaultInject();
    inject.setTenant(new Tenant(injectTenant));
    BaseInjectExpectation expectation =
        InjectExpectationFixture.createManualInjectExpectation(null, inject);
    InjectExpectationTrace trace = new InjectExpectationTrace();
    trace.setInjectExpectation(expectation);
    trace.setSecurityPlatform(platform);
    trace.setAlertName("alert");
    trace.setAlertLink(SEEDED_LINK);
    trace.setAlertDate(Instant.parse("2026-01-01T00:00:00Z"));
    rowTenantScope.write(
        injectTenant,
        () -> {
          injectRepository.save(inject);
          injectExpectationRepository.save(expectation);
          injectExpectationTraceRepository.save(trace);
        });
    Seeded rows =
        new Seeded(
            injectTenant, inject.getId(), expectation.getId(), collector.getId(), platform.getId());
    seeded.add(rows);
    return rows;
  }

  /** The alert links of the traces of the expectation, read in the tenant of its inject. */
  private List<String> alertLinks(Seeded target) {
    return read(
        target.injectTenant(),
        () ->
            injectExpectationTraceRepository
                .findByInjectExpectationIdIn(List.of(target.expectationId()))
                .stream()
                .map(InjectExpectationTrace::getAlertLink)
                .toList());
  }

  /** Reads from the database, not from the session, in the scope of {@code tenant}. */
  private <T> T read(String tenant, Supplier<T> work) {
    if (!TransactionSynchronizationManager.isActualTransactionActive()) {
      return tenantTx.executeReadOnly(TxCtx.forTenant(tenant), work);
    }
    entityManager.flush();
    entityManager.clear();
    return tenantTx.executeOnCurrentTransaction(TxCtx.forTenant(tenant), work::get);
  }
}
