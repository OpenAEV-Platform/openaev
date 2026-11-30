package io.openaev.rest.reporting.service;

import static io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantContext;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.audit.BaseEvent;
import io.openaev.database.model.Document;
import io.openaev.database.model.ReportingFormat;
import io.openaev.database.model.ReportingGeneration;
import io.openaev.database.model.User;
import io.openaev.database.repository.ReportingGenerationRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.injectors.email.service.EmailService;
import io.openaev.rest.reporting.service.PlaywrightReportingRenderer.RenderJob;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.TestUserHolder;
import io.openaev.utils.mockUser.WithMockUser;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.PayloadApplicationEvent;
import org.springframework.context.event.ApplicationEventMulticaster;
import org.springframework.context.support.AbstractApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * The report renderer and the reporting schedule engine read and write each generation in its own
 * tenant with no thread-local tenant. The schedule engine runs on a bare thread, as a Quartz worker
 * does, and the renderer on its own render threads; neither carries a thread-local tenant, so
 * {@link TenantContext} answers the default tenant to anyone who reads it. The generations live in
 * two tenants other than the default one, so a row or an event that falls back to the default
 * tenant shows as a wrong tenant.
 *
 * <p>The headless browser is replaced by a stub returning a fixed PDF: what it loads is a page and
 * API calls on the generation's tenant route, answered by request threads of their own.
 *
 * <p>Not {@code @Transactional}: the code under test opens its own transactions, and the rows it
 * reads are committed first.
 */
@WithMockUser(isAdmin = true)
@DisplayName("Report rendering and scheduling work in the generation's own tenant")
class ReportingTenantAttributionTest extends IntegrationTest {

  private static final String WORKER_THREAD = "reporting-worker-under-test";
  private static final String RENDER_THREAD_PREFIX = "reporting-render-";
  private static final byte[] RENDERED_PDF = "%PDF-1.4 stub".getBytes(StandardCharsets.UTF_8);

  @Autowired private PlaywrightReportingRenderer renderer;
  @Autowired private ReportingScheduleService reportingScheduleService;
  @Autowired private ReportingGenerationRepository reportingGenerationRepository;
  @Autowired private UserRepository userRepository;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private TestUserHolder testUserHolder;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private ConfigurableApplicationContext applicationContext;

  @MockitoBean private BrowserPoolService browserPoolService;
  @MockitoBean private EmailService emailService;

  private String tenantA;
  private String tenantB;
  private String ownerId;
  private String tokenId;
  private final List<BaseEvent> publishedEvents = new CopyOnWriteArrayList<>();
  private final List<Boolean> threadTenantSeenByTheBrowser = new CopyOnWriteArrayList<>();
  private final List<Boolean> threadTenantSeenByTheMailer = new CopyOnWriteArrayList<>();
  private final ApplicationListener<PayloadApplicationEvent<?>> eventRecorder =
      event -> {
        String thread = Thread.currentThread().getName();
        if (event.getPayload() instanceof BaseEvent baseEvent
            && (WORKER_THREAD.equals(thread) || thread.startsWith(RENDER_THREAD_PREFIX))) {
          publishedEvents.add(baseEvent);
        }
      };

  @BeforeEach
  void seedTwoTenantsAndATokenForTheOwner() throws Exception {
    tenantA = tenantHelper.createTenantWithCurrentUser("reporting-attribution-a").getId();
    tenantB = tenantHelper.createTenantWithCurrentUser("reporting-attribution-b").getId();
    ownerId = testUserHolder.get().getId();
    tokenId = UUID.randomUUID().toString();
    jdbcTemplate.update(
        "INSERT INTO tokens (token_id, token_user, token_value, token_created_at)"
            + " VALUES (?, ?, ?, now() - interval '100 years')",
        tokenId,
        ownerId,
        UUID.randomUUID().toString());
    applicationContext.addApplicationListener(eventRecorder);
    when(browserPoolService.withContext(any(), any(), any()))
        .thenAnswer(
            invocation -> {
              threadTenantSeenByTheBrowser.add(TenantContext.hasCurrentTenant());
              return new PlaywrightReportingRenderer.CapturedOutput(
                  RENDERED_PDF, "pdf", "application/pdf");
            });
    doAnswer(
            invocation -> {
              threadTenantSeenByTheMailer.add(TenantContext.hasCurrentTenant());
              return null;
            })
        .when(emailService)
        .sendEmail(any(), any(), any(), any(), any(), any(), any(), any(), any());
  }

  @AfterEach
  void cleanUp() {
    applicationContext
        .getBean(
            AbstractApplicationContext.APPLICATION_EVENT_MULTICASTER_BEAN_NAME,
            ApplicationEventMulticaster.class)
        .removeApplicationListener(eventRecorder);
    publishedEvents.clear();
    threadTenantSeenByTheBrowser.clear();
    threadTenantSeenByTheMailer.clear();
    for (String tenantId : List.of(tenantA, tenantB)) {
      jdbcTemplate.update(
          "DELETE FROM reporting_schedules_users WHERE reporting_schedule_id IN"
              + " (SELECT reporting_schedule_id FROM reporting_schedules WHERE tenant_id = ?)",
          tenantId);
      jdbcTemplate.update("DELETE FROM reporting_schedules WHERE tenant_id = ?", tenantId);
      jdbcTemplate.update("DELETE FROM reporting_generations WHERE tenant_id = ?", tenantId);
      jdbcTemplate.update("DELETE FROM reportings WHERE tenant_id = ?", tenantId);
      jdbcTemplate.update("DELETE FROM documents WHERE tenant_id = ?", tenantId);
    }
    jdbcTemplate.update("DELETE FROM tokens WHERE token_id = ?", tokenId);
    tenantHelper.deleteCommittedTenants(tenantA, tenantB);
  }

  @Nested
  @DisplayName("PlaywrightReportingRenderer")
  class Render {

    @Test
    @DisplayName(
        "given generations of two tenants, should render each and store its document in the"
            + " generation's tenant")
    void given_generationsOfTwoTenants_should_storeEachDocumentInItsTenant() throws Exception {
      // Arrange
      String generationOfA = insertPendingGeneration(insertReporting(tenantA));
      String generationOfB = insertPendingGeneration(insertReporting(tenantB));
      User owner = userRepository.findById(ownerId).orElseThrow();

      // Act: as ReportingService does, in the transaction that created the generation; the render
      // starts on a render thread once that transaction commits
      onBareThread(
          () -> {
            renderInItsTenant(tenantA, generationOfA, owner);
            renderInItsTenant(tenantB, generationOfB, owner);
          });

      // Assert
      assertRenderedInItsTenant(generationOfA, tenantA);
      assertRenderedInItsTenant(generationOfB, tenantB);
      assertThat(threadTenantSeenByTheBrowser).hasSize(2).containsOnly(false);
      assertEventsCarryTheirRowTenant();
    }

    @Test
    @DisplayName(
        "given jobs of two tenants, should build each render URL under the job's own tenant")
    void given_jobsOfTwoTenants_should_buildEachRenderUrlUnderItsTenant() {
      // Arrange
      RenderJob jobOfA =
          new RenderJob("generation-a", "reporting-a", "name", ReportingFormat.PDF, tenantA, "t");
      RenderJob jobOfB =
          new RenderJob("generation-b", "reporting-b", "name", ReportingFormat.HTML, tenantB, "t");

      // Act
      String urlOfA = renderer.buildRenderUrl(jobOfA);
      String urlOfB = renderer.buildRenderUrl(jobOfB);

      // Assert
      assertThat(urlOfA).endsWith("/" + tenantA + "/reporting/reporting-a/render?format=pdf");
      assertThat(urlOfB).endsWith("/" + tenantB + "/reporting/reporting-b/render?format=html");
      assertThat(urlOfA).doesNotContain(DEFAULT_TENANT_UUID);
      assertThat(urlOfB).doesNotContain(DEFAULT_TENANT_UUID);
    }

    private void renderInItsTenant(String tenantId, String generationId, User owner) {
      tenantTx.execute(
          TxCtx.forTenant(tenantId),
          () -> {
            renderer.render(
                reportingGenerationRepository
                    .findByIdAndTenantId(generationId, tenantId)
                    .orElseThrow(),
                owner);
            return null;
          });
    }
  }

  @Nested
  @DisplayName("ReportingScheduleService")
  class Schedule {

    @Test
    @DisplayName(
        "given due schedules of two tenants, should generate and deliver each report in the"
            + " schedule's tenant")
    void given_dueSchedulesOfTwoTenants_should_generateAndDeliverEachInItsTenant()
        throws Exception {
      // Arrange
      Instant now = Instant.now();
      String scheduleOfA = insertDailySchedule(insertReporting(tenantA), tenantA, now);
      String scheduleOfB = insertDailySchedule(insertReporting(tenantB), tenantB, now);

      // Act
      onBareThread(() -> reportingScheduleService.runDueSchedules(now));

      // Assert
      assertScheduledGenerationInItsTenant(scheduleOfA, tenantA);
      assertScheduledGenerationInItsTenant(scheduleOfB, tenantB);
      assertThat(threadTenantSeenByTheBrowser).hasSize(2).containsOnly(false);
      assertThat(threadTenantSeenByTheMailer).hasSize(2).containsOnly(false);
      assertEventsCarryTheirRowTenant();
    }

    private String insertDailySchedule(String reportingId, String tenantId, Instant now) {
      String scheduleId = UUID.randomUUID().toString();
      String dueTime =
          DateTimeFormatter.ofPattern("HH:mm")
              .withZone(ZoneOffset.UTC)
              .format(now.truncatedTo(ChronoUnit.MINUTES));
      jdbcTemplate.update(
          "INSERT INTO reporting_schedules (reporting_schedule_id, reporting_id,"
              + " reporting_schedule_name, reporting_schedule_period, reporting_schedule_time,"
              + " reporting_schedule_format, reporting_schedule_enabled, user_id,"
              + " reporting_schedule_recipient_emails, tenant_id)"
              + " VALUES (?, ?, 'reporting-attribution', 'DAY', ?, 'PDF', true, ?,"
              + " '[\"recipient@reporting-attribution.test\"]'::jsonb, ?)",
          scheduleId,
          reportingId,
          dueTime,
          ownerId,
          tenantId);
      return scheduleId;
    }

    private void assertScheduledGenerationInItsTenant(String scheduleId, String tenantId) {
      List<Map<String, Object>> generations =
          jdbcTemplate.queryForList(
              "SELECT g.reporting_generation_id, g.reporting_generation_trigger"
                  + " FROM reporting_generations g JOIN reporting_schedules s"
                  + " ON s.reporting_id = g.reporting_id WHERE s.reporting_schedule_id = ?",
              scheduleId);
      assertThat(generations).hasSize(1);
      assertThat(generations.getFirst()).containsEntry("reporting_generation_trigger", "SCHEDULED");
      assertRenderedInItsTenant(
          (String) generations.getFirst().get("reporting_generation_id"), tenantId);
      assertThat(
              jdbcTemplate.queryForObject(
                  "SELECT reporting_schedule_last_run_at IS NOT NULL FROM reporting_schedules"
                      + " WHERE reporting_schedule_id = ?",
                  Boolean.class,
                  scheduleId))
          .isTrue();
    }
  }

  private String insertReporting(String tenantId) {
    String reportingId = UUID.randomUUID().toString();
    jdbcTemplate.update(
        "INSERT INTO reportings (reporting_id, reporting_name, reporting_context_type, tenant_id)"
            + " VALUES (?, 'reporting-attribution', 'PLATFORM', ?)",
        reportingId,
        tenantId);
    return reportingId;
  }

  private String insertPendingGeneration(String reportingId) {
    String generationId = UUID.randomUUID().toString();
    jdbcTemplate.update(
        "INSERT INTO reporting_generations (reporting_generation_id, reporting_id,"
            + " reporting_generation_status, reporting_generation_format,"
            + " reporting_generation_trigger, tenant_id)"
            + " SELECT ?, reporting_id, 'PENDING', 'PDF', 'MANUAL', tenant_id FROM reportings"
            + " WHERE reporting_id = ?",
        generationId,
        reportingId);
    return generationId;
  }

  /** Waits for the render thread to finish, then checks the generation and its document. */
  private void assertRenderedInItsTenant(String generationId, String tenantId) {
    Map<String, Object> generation = awaitTerminal(generationId);
    assertThat(generation)
        .containsEntry("reporting_generation_status", "SUCCESS")
        .containsEntry("tenant_id", tenantId);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT tenant_id FROM documents WHERE document_id = ?",
                String.class,
                generation.get("document_id")))
        .isEqualTo(tenantId);
  }

  private Map<String, Object> awaitTerminal(String generationId) {
    long deadline = System.currentTimeMillis() + 30_000;
    while (true) {
      Map<String, Object> generation =
          jdbcTemplate.queryForMap(
              "SELECT reporting_generation_status, tenant_id, document_id"
                  + " FROM reporting_generations WHERE reporting_generation_id = ?",
              generationId);
      Object status = generation.get("reporting_generation_status");
      if ("SUCCESS".equals(status)
          || "ERROR".equals(status)
          || System.currentTimeMillis() > deadline) {
        return generation;
      }
      try {
        Thread.sleep(200);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return generation;
      }
    }
  }

  private void assertEventsCarryTheirRowTenant() {
    assertThat(publishedEvents)
        .filteredOn(
            event ->
                event.getInstance() instanceof ReportingGeneration
                    || event.getInstance() instanceof Document)
        .isNotEmpty()
        .allSatisfy(
            event ->
                assertThat(event.getTenantId())
                    .isIn(tenantA, tenantB)
                    .isEqualTo(rowTenantOf(event)));
  }

  private static String rowTenantOf(BaseEvent event) {
    return event.getInstance() instanceof ReportingGeneration generation
        ? generation.getTenant().getId()
        : ((Document) event.getInstance()).getTenant().getId();
  }

  @FunctionalInterface
  private interface Work {
    void run() throws Exception;
  }

  /** Runs the work on a new thread with no thread-local tenant, transaction or request. */
  private static void onBareThread(Work work) throws InterruptedException {
    AtomicReference<Throwable> failure = new AtomicReference<>();
    Thread thread =
        new Thread(
            () -> {
              try {
                TenantContext.clearCurrentTenant();
                assertThat(TenantContext.hasCurrentTenant()).isFalse();
                assertThat(TenantContext.getCurrentTenant()).isEqualTo(DEFAULT_TENANT_UUID);
                work.run();
              } catch (Throwable t) {
                failure.set(t);
              }
            },
            WORKER_THREAD);
    thread.start();
    thread.join();
    if (failure.get() != null) {
      throw new AssertionError("the work failed", failure.get());
    }
  }
}
