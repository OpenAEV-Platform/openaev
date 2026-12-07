package io.openaev.xtmone;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.AgentStatus;
import io.openaev.database.model.Collector;
import io.openaev.database.model.Executor;
import io.openaev.database.model.Injector;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.AgentRepository;
import io.openaev.database.repository.CollectorRepository;
import io.openaev.database.repository.ExecutorRepository;
import io.openaev.database.repository.InjectorRepository;
import io.openaev.database.repository.TenantRepository;
import io.openaev.injectors.email.service.ImapService;
import io.openaev.injectors.email.service.SmtpService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
@DisplayName("XTM One health snapshot")
class XtmOneHealthSnapshotTest {

  @Mock private TenantScopedTransaction tenantTx;
  @Mock private InjectorRepository injectorRepository;
  @Mock private CollectorRepository collectorRepository;
  @Mock private ExecutorRepository executorRepository;
  @Mock private AgentRepository agentRepository;
  @Mock private TenantRepository tenantRepository;
  @Mock private SmtpService smtpService;
  @Mock private ImapService imapService;

  @InjectMocks private XtmOneHealthSnapshot snapshot;

  @BeforeEach
  void inlineTransaction() {
    lenient()
        .when(tenantTx.execute(any(TxCtx.class), any(Supplier.class)))
        .thenAnswer(invocation -> ((Supplier<?>) invocation.getArgument(1)).get());
    ReflectionTestUtils.setField(snapshot, "smtpEnabled", true);
    ReflectionTestUtils.setField(snapshot, "imapEnabled", true);
  }

  private static final String ACME = "tenant-acme";
  private static final String GLOBEX = "tenant-globex";
  private static final Map<String, String> NAMES = Map.of(ACME, "Acme", GLOBEX, "Globex");

  private static Tenant tenant(String id, String name) {
    Tenant tenant = new Tenant(id);
    tenant.setName(name);
    return tenant;
  }

  private static Injector injector(String id, boolean external, Instant updatedAt) {
    return injector(id, external, updatedAt, ACME);
  }

  private static Injector injector(
      String id, boolean external, Instant updatedAt, String tenantId) {
    Injector injector = new Injector();
    injector.setId(id);
    injector.setTenantId(tenantId);
    injector.setName("Injector " + id);
    injector.setExternal(external);
    injector.setUpdatedAt(updatedAt);
    return injector;
  }

  private static String describe(Map<String, Object> entry) {
    return String.join(
        " ",
        String.valueOf(entry.get("kind")),
        String.valueOf(entry.get("id")),
        String.valueOf(entry.get("name")),
        String.valueOf(entry.get("updated_at")),
        String.valueOf(entry.get("tenant_id")),
        String.valueOf(entry.get("tenant_name")));
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> agentsOf(Map<String, Object> built) {
    return (Map<String, Object>) built.get("agents");
  }

  @SuppressWarnings("unchecked")
  private static List<Map<String, Object>> tenantsOf(Map<String, Object> agents) {
    return (List<Map<String, Object>>) agents.get("tenants");
  }

  @Test
  @DisplayName("Given unavailable mail services should report SMTP as an error and IMAP a warning")
  void given_unavailableMailServices_should_reportThem() {
    // -- ARRANGE --
    when(smtpService.isServiceAvailable()).thenReturn(false);
    when(imapService.isServiceAvailable()).thenReturn(false);

    // -- ACT --
    List<Map<String, Object>> checks = snapshot.healthchecks();

    // -- ASSERT --
    assertThat(checks)
        .containsExactly(
            Map.of("type", "smtp", "status", "ERROR", "count", 1),
            Map.of("type", "imap", "status", "WARNING", "count", 1));
  }

  @Test
  @DisplayName("Given IMAP disabled should not report it, whatever its state")
  void given_imapDisabled_should_notReportIt() {
    // -- ARRANGE --
    ReflectionTestUtils.setField(snapshot, "imapEnabled", false);
    when(smtpService.isServiceAvailable()).thenReturn(true);

    // -- ACT --
    List<Map<String, Object>> checks = snapshot.healthchecks();

    // -- ASSERT --
    assertThat(checks).isEmpty();
  }

  @Test
  @DisplayName("Given built-in and external integrations should send the external ones only")
  void given_integrations_should_sendTheExternalOnes() {
    // -- ARRANGE --
    Instant older = Instant.parse("2026-11-20T04:00:00Z");
    Instant newer = Instant.parse("2026-11-20T05:00:00Z");
    when(injectorRepository.findAll())
        .thenReturn(List.of(injector("builtin", false, newer), injector("nuclei", true, older)));
    Collector collector = new Collector();
    collector.setId("crowdstrike");
    collector.setTenantId(GLOBEX);
    collector.setName("CrowdStrike");
    collector.setExternal(true);
    collector.setUpdatedAt(older);
    when(collectorRepository.findAll()).thenReturn(List.of(collector));
    Executor executor = new Executor();
    executor.setId("openaev_agent");
    executor.setTenantId(ACME);
    executor.setExternal(false);
    when(executorRepository.findAll()).thenReturn(List.of(executor));

    // -- ACT --
    List<Map<String, Object>> integrations = snapshot.integrations(NAMES);

    // -- ASSERT --
    assertThat(integrations)
        .extracting(XtmOneHealthSnapshotTest::describe)
        .containsExactly(
            "injector nuclei Injector nuclei " + older + " tenant-acme Acme",
            "collector crowdstrike CrowdStrike " + older + " tenant-globex Globex");
  }

  @Test
  @DisplayName("Given the same injector in two tenants should send one entry per tenant")
  void given_sameInjectorInTwoTenants_should_sendOneEntryPerTenant() {
    // -- ARRANGE --
    Instant silent = Instant.parse("2026-11-20T04:00:00Z");
    Instant live = Instant.parse("2026-11-20T05:00:00Z");
    when(injectorRepository.findAll())
        .thenReturn(
            List.of(
                injector("stratus", true, silent, ACME), injector("stratus", true, live, GLOBEX)));
    when(collectorRepository.findAll()).thenReturn(List.of());
    when(executorRepository.findAll()).thenReturn(List.of());

    // -- ACT --
    List<Map<String, Object>> integrations = snapshot.integrations(NAMES);

    // -- ASSERT --
    // Never merged across tenants: the silent one in Acme is not hidden by the live one in Globex.
    assertThat(integrations).hasSize(2);
    assertThat(integrations)
        .extracting(entry -> entry.get("tenant_name") + "@" + entry.get("updated_at"))
        .containsExactly("Acme@" + silent, "Globex@" + live);
  }

  @Test
  @DisplayName("Given a tenant with no name known should send its id as the name")
  void given_unknownTenant_should_sendItsIdAsName() {
    // -- ARRANGE --
    when(injectorRepository.findAll())
        .thenReturn(List.of(injector("nuclei", true, null, "tenant-gone")));
    when(collectorRepository.findAll()).thenReturn(List.of());
    when(executorRepository.findAll()).thenReturn(List.of());

    // -- ACT --
    List<Map<String, Object>> integrations = snapshot.integrations(NAMES);

    // -- ASSERT --
    assertThat(integrations.getFirst())
        .containsEntry("tenant_id", "tenant-gone")
        .containsEntry("tenant_name", "tenant-gone");
  }

  @Test
  @DisplayName("Given agents in two tenants should send the platform counts and each tenant's")
  void given_agents_should_sendTheirCountsPerTenant() {
    // -- ARRANGE --
    when(smtpService.isServiceAvailable()).thenReturn(true);
    when(imapService.isServiceAvailable()).thenReturn(true);
    when(tenantRepository.findAllByDeletedAtIsNull())
        .thenReturn(List.of(tenant(ACME, "Acme"), tenant(GLOBEX, "Globex")));
    when(agentRepository.countPerTenantWithStatus(AgentStatus.INACTIVE))
        .thenReturn(
            List.<Object[]>of(new Object[] {ACME, 6L, 4L}, new Object[] {GLOBEX, 4L, null}));

    // -- ACT --
    Map<String, Object> built = snapshot.build();

    // -- ASSERT --
    assertThat(built).containsEntry("schema_version", 1);
    Map<String, Object> agents = agentsOf(built);
    assertThat(agents).containsEntry("total", 10L).containsEntry("offline", 4L);
    assertThat(tenantsOf(agents))
        .extracting(t -> t.get("tenant_id") + " " + t.get("tenant_name") + " " + t.get("total"))
        .containsExactly("tenant-acme Acme 6", "tenant-globex Globex 4");
    assertThat(tenantsOf(agents)).extracting(t -> t.get("offline")).containsExactly(4L, 0L);
    assertThat(built).containsEntry("healthchecks", List.of());
    assertThat(built).containsEntry("integrations", List.of());
  }

  @Test
  @DisplayName("Given a read that fails should send no snapshot rather than block the registration")
  void given_failingRead_should_sendNoSnapshot() {
    // -- ARRANGE --
    when(smtpService.isServiceAvailable()).thenReturn(true);
    when(imapService.isServiceAvailable()).thenReturn(true);
    when(injectorRepository.findAll()).thenThrow(new IllegalStateException("database down"));

    // -- ACT --
    Map<String, Object> built = snapshot.build();

    // -- ASSERT --
    assertThat(built).isNull();
  }
}
