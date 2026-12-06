package io.openaev.scheduler.jobs;

import static io.openaev.database.model.lab.LabRunMode.DISPOSABLE_VMS;
import static io.openaev.database.model.lab.LabRunMode.LAB_VMS;
import static io.openaev.database.model.lab.LabRunStatus.CREATING;
import static io.openaev.database.model.lab.LabRunStatus.DESTROYING;
import static io.openaev.database.model.lab.LabRunStatus.DONE;
import static io.openaev.database.model.lab.LabRunStatus.FAILED;
import static io.openaev.database.model.lab.LabRunStatus.RUNNING;
import static io.openaev.database.model.lab.LabRunStatus.WAITING_AGENTS;
import static io.openaev.utils.fixtures.LabRunFixture.createDefaultLabRun;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.openaev.IntegrationTest;
import io.openaev.config.OpenAEVConfig;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Agent;
import io.openaev.database.model.AgentStatus;
import io.openaev.database.model.Asset;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.ExecutionStatus;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectStatus;
import io.openaev.database.model.Tag;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.lab.LabRun;
import io.openaev.database.model.lab.LabRunMode;
import io.openaev.database.model.lab.LabRunStatus;
import io.openaev.database.repository.AgentRepository;
import io.openaev.database.repository.EndpointRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.InjectStatusRepository;
import io.openaev.database.repository.InjectorContractRepository;
import io.openaev.database.repository.LabRunRepository;
import io.openaev.lab.provider.LabProvider;
import io.openaev.lab.provider.LabProviderException;
import io.openaev.service.account.AgentServiceAccountPrivilegeService;
import io.openaev.utils.fixtures.AgentFixture;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.InjectorFixture;
import io.openaev.utils.fixtures.composers.AgentComposer;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.InjectorContractComposer;
import io.openaev.utils.fixtures.composers.LabRunComposer;
import io.openaev.utilstest.RowTenantScope;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * The steps of a lab run, driven by the job against a fake host: {@code create} adds VM names that
 * {@code list} returns and {@code delete} removes.
 *
 * <p>Deliberately NOT {@code @Transactional}: the job opens its own transactions through {@code
 * TenantScopedTransaction}, whose {@code execute} refuses to run inside an active one. Everything
 * is committed, so each test sweeps its own rows in {@link #cleanup()}.
 */
@SpringBootTest
@TestInstance(PER_CLASS)
@TestPropertySource(
    properties = {
      "openaev.enabled-dev-features=MARKING,LAB",
      "openaev.agent-url=" + LabRunJobTest.AGENT_URL
    })
@DisplayName("Lab run job")
class LabRunJobTest extends IntegrationTest {

  static final String AGENT_URL = "http://host.lima.internal:8080";
  private static final String TENANT_ID = Tenant.DEFAULT_TENANT_UUID;

  @MockitoBean private LabProvider labProvider;
  @Autowired private LabRunJob job;
  @Autowired private OpenAEVConfig openAEVConfig;
  @Autowired private LabRunComposer labRunComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private AgentComposer agentComposer;
  @Autowired private InjectorFixture injectorFixture;
  @Autowired private LabRunRepository labRunRepository;
  @Autowired private InjectRepository injectRepository;
  @Autowired private InjectStatusRepository injectStatusRepository;
  @Autowired private InjectorContractRepository injectorContractRepository;
  @Autowired private EndpointRepository endpointRepository;
  @Autowired private AgentRepository agentRepository;
  @Autowired private AgentServiceAccountPrivilegeService agentServiceAccountPrivilegeService;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private RowTenantScope rowTenantScope;
  @Autowired private JdbcTemplate jdbcTemplate;

  private Set<String> vmsOnHost;

  @BeforeEach
  void setUp() {
    vmsOnHost = new HashSet<>();
    when(labProvider.platforms()).thenReturn(Set.of(Endpoint.PLATFORM_TYPE.Linux));
    doAnswer(call -> vmsOnHost.addAll(call.getArgument(0))).when(labProvider).create(anyList());
    doAnswer(call -> vmsOnHost.remove(call.<String>getArgument(0)))
        .when(labProvider)
        .delete(anyString());
    when(labProvider.list(anyString()))
        .thenAnswer(
            call -> vmsOnHost.stream().filter(vm -> vm.startsWith(call.getArgument(0))).toList());
    rowTenantScope.write(
        TENANT_ID,
        () ->
            agentServiceAccountPrivilegeService.ensurePrivilegedUserExists(
                TxCtx.forTenant(TENANT_ID), TENANT_ID));
  }

  @AfterEach
  void cleanup() {
    // One committed transaction per step: deleting a contract cascades to its injects in the
    // database, which a delete of those injects in the same flush would then miss.
    try {
      rowTenantScope.write(
          TENANT_ID,
          () ->
              labRunComposer.generatedItems.forEach(
                  run ->
                      labRunRepository
                          .findByTenantIdAndId(TENANT_ID, run.getId())
                          .ifPresent(labRunRepository::delete)));
      rowTenantScope.write(
          TENANT_ID,
          () ->
              injectRepository.deleteAll(
                  injectRepository.findAllById(
                      injectComposer.generatedItems.stream().map(Inject::getId).toList())));
      rowTenantScope.write(
          TENANT_ID,
          () -> injectorContractRepository.deleteAll(injectorContractComposer.generatedItems));
      rowTenantScope.write(
          TENANT_ID,
          () -> {
            agentRepository.deleteAll(
                agentRepository.findAllById(
                    agentComposer.generatedItems.stream().map(Agent::getId).toList()));
            endpointRepository.deleteAll(
                endpointRepository.findAllById(
                    endpointComposer.generatedItems.stream().map(Asset::getId).toList()));
          });
    } finally {
      labRunComposer.reset();
      injectComposer.reset();
      injectorContractComposer.reset();
      agentComposer.reset();
      endpointComposer.reset();
    }
  }

  @Test
  @DisplayName("A dry run creates its VM, waits for its agent, runs the copy on it, deletes it")
  void given_aDisposableRun_should_goThroughEveryStepToDone() {
    // Arrange
    LabRun run = persistRun(DISPOSABLE_VMS, CREATING);
    String vm = "vm-echo-hostname-1";

    // Act: the VM is created and its agent installed
    job.execute(null);

    // Assert
    assertThat(readRun(run).getStatus()).isEqualTo(WAITING_AGENTS);
    assertThat(readRun(run).getVms()).containsExactly(vm);
    verify(labProvider).create(List.of(vm));
    verify(labProvider).installAgent(eq(vm), anyString());

    // Act: the agent registers, the copy is queued on its endpoint only
    Endpoint endpoint = persistRegisteredEndpoint(vm);
    job.execute(null);

    // Assert
    assertThat(readRun(run).getStatus()).isEqualTo(RUNNING);
    assertThat(copyTargets(run)).containsExactly(endpoint.getId());
    assertThat(copyStatus(run)).isEqualTo(ExecutionStatus.QUEUING);
    assertThat(tagNames(endpoint)).contains("lab");

    // Act: the copy ends, then the VM is deleted
    endCopy(run);
    job.execute(null);
    assertThat(readRun(run).getStatus()).isEqualTo(DESTROYING);
    job.execute(null);

    // Assert
    LabRun done = readRun(run);
    assertThat(done.getStatus()).isEqualTo(DONE);
    assertThat(done.getError()).isNull();
    assertThat(done.getEndedAt()).isNotNull();
    verify(labProvider).delete(vm);
    assertThat(vmsOnHost).isEmpty();
    assertThat(tagNames(endpoint)).contains("lab", "lab-destroyed");
    assertThat(agentStatuses(endpoint)).containsOnly(AgentStatus.INACTIVE);
  }

  @Test
  @DisplayName("A VM that cannot be created fails the run, which ends FAILED with the reason")
  void given_aProviderFailure_should_recordItAndEndFailed() {
    // Arrange
    LabRun run = persistRun(DISPOSABLE_VMS, CREATING);
    doThrow(new LabProviderException("disk full")).when(labProvider).create(anyList());

    // Act
    job.execute(null);
    job.execute(null);

    // Assert
    LabRun failed = readRun(run);
    assertThat(failed.getStatus()).isEqualTo(FAILED);
    assertThat(failed.getError()).contains("disk full");
    verify(labProvider, never()).delete(anyString());
  }

  @Test
  @DisplayName("A machine without Lima fails the run with the reason, before any VM is created")
  void given_aMachineWithoutLima_should_failWithTheReason() {
    // Arrange
    LabRun run = persistRun(DISPOSABLE_VMS, CREATING);
    when(labProvider.unavailableReason()).thenReturn(Optional.of("Lima is not installed"));

    // Act
    job.execute(null);

    // Assert
    LabRun failed = readRun(run);
    assertThat(failed.getStatus()).isEqualTo(FAILED);
    assertThat(failed.getError()).isEqualTo("Lima is not installed");
    verify(labProvider, never()).create(anyList());
  }

  @Test
  @DisplayName("A platform URL the VMs cannot reach fails the run before any VM is created")
  void given_aLocalAgentUrl_should_failWithoutCreatingAnyVm() {
    // Arrange
    Object agentUrl = ReflectionTestUtils.getField(openAEVConfig, "agentUrl");
    ReflectionTestUtils.setField(openAEVConfig, "agentUrl", "http://localhost:8080");
    try {
      LabRun run = persistRun(DISPOSABLE_VMS, CREATING);

      // Act
      job.execute(null);

      // Assert
      LabRun failed = readRun(run);
      assertThat(failed.getStatus()).isEqualTo(FAILED);
      assertThat(failed.getError()).contains("openaev.agent-url");
      verify(labProvider, never()).create(anyList());
    } finally {
      ReflectionTestUtils.setField(openAEVConfig, "agentUrl", agentUrl);
    }
  }

  @Test
  @DisplayName("Agents that never register fail the run after the timeout, and its VM is deleted")
  void given_noAgentPastTheTimeout_should_failAndDeleteTheVm() {
    // Arrange
    LabRun run = persistRun(DISPOSABLE_VMS, WAITING_AGENTS, "vm-echo-hostname-1");
    vmsOnHost.add("vm-echo-hostname-1");
    rowTenantScope.write(
        TENANT_ID,
        () ->
            jdbcTemplate.update(
                "UPDATE lab_runs SET lab_run_updated_at = now() - interval '11 minutes'"
                    + " WHERE lab_run_id = ?",
                run.getId()));

    // Act
    job.execute(null);
    job.execute(null);

    // Assert
    LabRun failed = readRun(run);
    assertThat(failed.getStatus()).isEqualTo(FAILED);
    assertThat(failed.getError()).contains("did not register within 10 minutes");
    verify(labProvider).delete("vm-echo-hostname-1");
  }

  @Test
  @DisplayName("A VM an ended lab run left behind is deleted, a VM made by hand is kept")
  void given_leftoverVms_should_deleteOnlyThoseOfLabRuns() {
    // Arrange
    persistRun(LAB_VMS, RUNNING);
    persistRun(DISPOSABLE_VMS, DONE, "vm-old-run-1");
    vmsOnHost.addAll(List.of("vm-old-run-1", "vm-by-hand-1"));

    // Act
    job.execute(null);

    // Assert
    verify(labProvider).delete("vm-old-run-1");
    verify(labProvider, never()).delete("vm-by-hand-1");
    assertThat(vmsOnHost).containsExactly("vm-by-hand-1");
  }

  @Test
  @DisplayName("A VM name an open run already uses takes the next number")
  void given_theNameTakenByAnOpenRun_should_numberTheNextVm() {
    // Arrange
    persistRun(DISPOSABLE_VMS, RUNNING, "vm-echo-hostname-1");
    LabRun run = persistRun(DISPOSABLE_VMS, CREATING);

    // Act
    job.execute(null);

    // Assert
    assertThat(readRun(run).getVms()).containsExactly("vm-echo-hostname-2");
  }

  private LabRun persistRun(LabRunMode mode, LabRunStatus status, String... vms) {
    LabRun labRun = createDefaultLabRun(mode, status);
    labRun.setVms(vms);
    Inject copy = InjectFixture.getDefaultInject();
    copy.setTitle("[dry-run] Echo Hostname");
    LabRunComposer.Composer composer = labRunComposer.forLabRun(labRun);
    rowTenantScope.write(
        TENANT_ID,
        () ->
            composer
                .withInject(
                    injectComposer
                        .forInject(copy)
                        .withInjectorContract(
                            injectorContractComposer
                                .forInjectorContract(
                                    InjectorContractFixture.createInjectorContractWithPlatforms(
                                        new Endpoint.PLATFORM_TYPE[] {
                                          Endpoint.PLATFORM_TYPE.Linux
                                        }))
                                .withInjector(injectorFixture.getWellKnownEmailInjector(false))))
                .persist());
    return composer.get();
  }

  private Endpoint persistRegisteredEndpoint(String vm) {
    EndpointComposer.Composer composer =
        endpointComposer
            .forEndpoint(
                EndpointFixture.createEndpoint(
                    vm,
                    Endpoint.PLATFORM_TYPE.Linux,
                    Endpoint.PLATFORM_ARCH.arm64,
                    vm,
                    new String[] {"192.168.5.15"}))
            .withAgent(agentComposer.forAgent(AgentFixture.createDefaultAgentService()));
    rowTenantScope.write(TENANT_ID, composer::persist);
    return composer.get();
  }

  private void endCopy(LabRun run) {
    rowTenantScope.write(
        TENANT_ID,
        () -> {
          InjectStatus status =
              injectRepository.findById(run.getInject().getId()).orElseThrow().getStatus().get();
          status.setName(ExecutionStatus.EXECUTED);
          injectStatusRepository.save(status);
        });
  }

  private <T> T inDefaultScope(Supplier<T> work) {
    return tenantTx.execute(TxCtx.forTenant(TENANT_ID), work);
  }

  private LabRun readRun(LabRun run) {
    return inDefaultScope(
        () -> labRunRepository.findByTenantIdAndId(TENANT_ID, run.getId()).orElseThrow());
  }

  private List<String> copyTargets(LabRun run) {
    return inDefaultScope(
        () ->
            injectRepository.findById(run.getInject().getId()).orElseThrow().getAssets().stream()
                .map(Asset::getId)
                .toList());
  }

  private ExecutionStatus copyStatus(LabRun run) {
    return inDefaultScope(
        () ->
            injectRepository
                .findById(run.getInject().getId())
                .orElseThrow()
                .getStatus()
                .map(InjectStatus::getName)
                .orElse(null));
  }

  private List<String> tagNames(Endpoint endpoint) {
    return inDefaultScope(
        () ->
            endpointRepository.findById(endpoint.getId()).orElseThrow().getTags().stream()
                .map(Tag::getName)
                .toList());
  }

  private List<AgentStatus> agentStatuses(Endpoint endpoint) {
    return inDefaultScope(
        () -> {
          Endpoint read = endpointRepository.findById(endpoint.getId()).orElseThrow();
          Hibernate.initialize(read.getAgents());
          return read.getAgents().stream().map(Agent::getStatus).toList();
        });
  }
}
