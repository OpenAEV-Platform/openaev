package io.openaev.api.lab;

import static io.openaev.api.lab.LabRunApi.LAB_RUNS_URI;
import static io.openaev.api.lab.LabRunApi.LAB_RUN_URI;
import static io.openaev.api.lab.LabRunApi.LAB_VMS_URI;
import static io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID;
import static io.openaev.database.model.lab.LabRunMode.DISPOSABLE_VMS;
import static io.openaev.database.model.lab.LabRunMode.LAB_VMS;
import static io.openaev.utils.fixtures.LabRunFixture.createDefaultLabRun;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.IntegrationTest;
import io.openaev.api.lab.dto.LabRunCreateInput;
import io.openaev.database.model.Asset;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.ExecutionStatus;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectStatus;
import io.openaev.database.model.lab.LabRun;
import io.openaev.database.model.lab.LabRunMode;
import io.openaev.database.model.lab.LabRunStatus;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.LabRunRepository;
import io.openaev.lab.LabAgentService;
import io.openaev.lab.provider.LabProvider;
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
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@Transactional
@WithMockUser(isAdmin = true)
@TestPropertySource(properties = "openaev.enabled-dev-features=MARKING,LAB")
@DisplayName("Lab runs of an atomic testing")
class LabRunApiTest extends IntegrationTest {

  @MockitoBean private LabProvider labProvider;
  @Autowired private MockMvc mvc;
  @Autowired private ObjectMapper mapper;
  @Autowired private InjectComposer injectComposer;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private AgentComposer agentComposer;
  @Autowired private LabRunComposer labRunComposer;
  @Autowired private InjectorFixture injectorFixture;
  @Autowired private InjectRepository injectRepository;
  @Autowired private LabAgentService labAgentService;
  @Autowired private LabRunRepository labRunRepository;

  @BeforeEach
  void setUp() {
    injectComposer.reset();
    injectorContractComposer.reset();
    endpointComposer.reset();
    agentComposer.reset();
    labRunComposer.reset();
    when(labProvider.platforms()).thenReturn(Set.of(Endpoint.PLATFORM_TYPE.Linux));
  }

  private Inject linuxAtomicTesting() {
    return injectComposer
        .forInject(InjectFixture.getDefaultInject())
        .withInjectorContract(
            injectorContractComposer
                .forInjectorContract(
                    InjectorContractFixture.createInjectorContractWithPlatforms(
                        new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Linux}))
                .withInjector(injectorFixture.getWellKnownEmailInjector(false)))
        .persist()
        .get();
  }

  private Endpoint endpoint(String name, Endpoint.PLATFORM_TYPE platform) {
    return endpointComposer
        .forEndpoint(
            EndpointFixture.createEndpoint(
                name, platform, Endpoint.PLATFORM_ARCH.arm64, name, new String[] {"192.168.5.15"}))
        .withAgent(agentComposer.forAgent(AgentFixture.createDefaultAgentService()))
        .persist()
        .get();
  }

  private Endpoint labVm(String name, Endpoint.PLATFORM_TYPE platform) {
    Endpoint vm = endpoint(name, platform);
    labAgentService.tagLab(DEFAULT_TENANT_UUID, List.of(vm.getId()));
    return vm;
  }

  /** An open run holding these lab VMs, or these created VMs. */
  private void openRun(LabRunMode mode, List<Endpoint> assets, String... vms) {
    LabRunComposer.Composer run =
        labRunComposer
            .forLabRun(createDefaultLabRun(mode, LabRunStatus.RUNNING))
            .withInject(injectComposer.forInject(InjectFixture.getDefaultInject()));
    run.get().setVms(vms);
    assets.forEach(asset -> run.get().getAssets().add(asset));
    run.persist();
  }

  // The test transaction never commits: flush what a request changed, as its commit would.
  private ResultActions committed(ResultActions result) {
    entityManager.flush();
    entityManager.clear();
    return result;
  }

  private ResultActions createRun(Inject atomicTesting, LabRunCreateInput input) throws Exception {
    // The fixtures are written in the test's scope, not under the request's.
    entityManager.flush();
    entityManager.clear();
    return committed(
        mvc.perform(
            post(LAB_RUNS_URI, DEFAULT_TENANT_UUID, atomicTesting.getId())
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(input))
                .with(csrf())));
  }

  private JsonNode created(ResultActions result) throws Exception {
    return mapper.readTree(
        result.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
  }

  private Inject copy(JsonNode run) {
    return injectRepository.findById(run.path("lab_run_inject").asText()).orElseThrow();
  }

  @Nested
  @DisplayName("Lab VMs")
  class LabVms {

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("Lists the active lab VMs of the payload's platforms, busy or not, and a dry run")
    void given_endpointsOfEveryKind_should_listTheLabVmsOfThePayloadPlatforms() throws Exception {
      // Arrange
      Inject atomicTesting = linuxAtomicTesting();
      Endpoint free = labVm("lab-free-1", Endpoint.PLATFORM_TYPE.Linux);
      Endpoint busy = labVm("lab-busy-1", Endpoint.PLATFORM_TYPE.Linux);
      labVm("lab-windows-1", Endpoint.PLATFORM_TYPE.Windows);
      Endpoint destroyed = labVm("lab-destroyed-1", Endpoint.PLATFORM_TYPE.Linux);
      labAgentService.tagLabDestroyed(DEFAULT_TENANT_UUID, List.of(destroyed.getId()));
      endpoint("real-linux-1", Endpoint.PLATFORM_TYPE.Linux);
      openRun(LAB_VMS, List.of(busy));
      openRun(DISPOSABLE_VMS, List.of(), "lab-0a1b2c3d-1");
      entityManager.flush();
      entityManager.clear();

      // Act
      String response =
          mvc.perform(get(LAB_VMS_URI, DEFAULT_TENANT_UUID, atomicTesting.getId()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      assertThatJson(response)
          .inPath("lab_vms[*].lab_vm_asset_id")
          .isArray()
          .containsExactlyInAnyOrder(free.getId(), busy.getId());
      assertThatJson(response)
          .inPath("lab_vms[?(@.lab_vm_asset_id == '" + busy.getId() + "')].lab_vm_busy")
          .isArray()
          .containsExactly(true);
      assertThatJson(response)
          .node("lab_disposable")
          .isEqualTo(
              "{\"lab_disposable_platforms\":[\"Linux\"],\"lab_disposable_running_vms\":1,"
                  + "\"lab_disposable_max_vms\":3,\"lab_disposable_unavailable_reason\":null}");
    }
  }

  @Nested
  @DisplayName("Create")
  class Create {

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("A dry run starts CREATING on a copy marked dry run, with no target yet")
    void given_aDisposableRun_should_createItOnAMarkedCopy() throws Exception {
      // Arrange
      Inject atomicTesting = linuxAtomicTesting();

      // Act
      JsonNode run =
          created(createRun(atomicTesting, new LabRunCreateInput(DISPOSABLE_VMS, null, false)));

      // Assert
      assertThat(run.path("lab_run_mode").asText()).isEqualTo("DISPOSABLE_VMS");
      assertThat(run.path("lab_run_status").asText()).isEqualTo("CREATING");
      Inject copy = copy(run);
      assertThat(copy.getTitle()).startsWith("[dry-run] ");
      assertThat(copy.getAssets()).isEmpty();
      assertThat(copy.getLaunchedBy()).isNotNull();
      assertThat(injectRepository.findById(atomicTesting.getId())).isPresent();
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("A relaunch on lab VMs replaces the atomic testing with its copy")
    void given_aRelaunch_should_deleteTheOriginal() throws Exception {
      // Arrange
      Inject atomicTesting = linuxAtomicTesting();

      // Act
      created(createRun(atomicTesting, new LabRunCreateInput(DISPOSABLE_VMS, null, true)));

      // Assert
      assertThat(injectRepository.findById(atomicTesting.getId())).isEmpty();
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("A run on a lab VM queues a copy targeting that VM only")
    void given_aFreeLabVm_should_queueTheCopyOnIt() throws Exception {
      // Arrange
      Inject atomicTesting = linuxAtomicTesting();
      Endpoint vm = labVm("lab-free-1", Endpoint.PLATFORM_TYPE.Linux);

      // Act
      JsonNode run =
          created(
              createRun(atomicTesting, new LabRunCreateInput(LAB_VMS, List.of(vm.getId()), false)));

      // Assert
      assertThat(run.path("lab_run_status").asText()).isEqualTo("RUNNING");
      Inject copy = copy(run);
      assertThat(copy.getTitle()).startsWith("[lab] ");
      assertThat(copy.getAssets()).extracting(Asset::getId).containsExactly(vm.getId());
      assertThat(copy.getStatus().map(InjectStatus::getName)).contains(ExecutionStatus.QUEUING);
    }
  }

  @Nested
  @DisplayName("Run of a copy")
  class RunOfACopy {

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("The copy's page reads its run, and the streamed run names the copy")
    void given_theCopyOfADryRun_should_returnItsRun() throws Exception {
      // Arrange
      JsonNode created =
          created(
              createRun(linuxAtomicTesting(), new LabRunCreateInput(DISPOSABLE_VMS, null, false)));
      String copyId = created.path("lab_run_inject").asText();

      // Act
      String response =
          mvc.perform(get(LAB_RUN_URI, DEFAULT_TENANT_UUID, copyId))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      assertThatJson(response).node("lab_run_status").isEqualTo("CREATING");
      assertThatJson(response).node("lab_run_inject").isEqualTo(copyId);
      LabRun run =
          labRunRepository
              .findByTenantIdAndId(DEFAULT_TENANT_UUID, created.path("lab_run_id").asText())
              .orElseThrow();
      assertThat(mapper.valueToTree(run).path("lab_run_inject").asText()).isEqualTo(copyId);
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("An atomic testing on real assets has no run")
    void given_anAtomicTestingWithoutRun_should_answerNotFound() throws Exception {
      // Arrange
      Inject atomicTesting = linuxAtomicTesting();
      entityManager.flush();
      entityManager.clear();

      // Act & Assert
      mvc.perform(get(LAB_RUN_URI, DEFAULT_TENANT_UUID, atomicTesting.getId()))
          .andExpect(status().isNotFound());
    }
  }

  @Nested
  @DisplayName("Refusals")
  class Refusals {

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("A machine that cannot create VMs says why, and refuses a dry run")
    void given_aMachineWithoutLima_should_explainItAndRefuseADryRun() throws Exception {
      // Arrange
      Inject atomicTesting = linuxAtomicTesting();
      when(labProvider.unavailableReason()).thenReturn(Optional.of("Lima is not installed"));
      entityManager.flush();
      entityManager.clear();

      // Act & Assert
      String response =
          mvc.perform(get(LAB_VMS_URI, DEFAULT_TENANT_UUID, atomicTesting.getId()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();
      assertThatJson(response)
          .node("lab_disposable.lab_disposable_unavailable_reason")
          .isEqualTo("Lima is not installed");
      createRun(atomicTesting, new LabRunCreateInput(DISPOSABLE_VMS, null, false))
          .andExpect(status().isBadRequest());
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("An endpoint that is not a lab VM is refused")
    void given_aRealEndpoint_should_answerBadRequest() throws Exception {
      // Arrange
      Inject atomicTesting = linuxAtomicTesting();
      Endpoint real = endpoint("real-linux-1", Endpoint.PLATFORM_TYPE.Linux);

      // Act & Assert
      createRun(atomicTesting, new LabRunCreateInput(LAB_VMS, List.of(real.getId()), false))
          .andExpect(status().isBadRequest());
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("A lab VM another run holds is refused: one run at a time")
    void given_aBusyLabVm_should_answerConflict() throws Exception {
      // Arrange
      Inject atomicTesting = linuxAtomicTesting();
      Endpoint busy = labVm("lab-busy-1", Endpoint.PLATFORM_TYPE.Linux);
      openRun(LAB_VMS, List.of(busy));

      // Act & Assert
      createRun(atomicTesting, new LabRunCreateInput(LAB_VMS, List.of(busy.getId()), false))
          .andExpect(status().isConflict());
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("A dry run past the quota of running VMs is refused")
    void given_theQuotaReached_should_answerConflict() throws Exception {
      // Arrange
      Inject atomicTesting = linuxAtomicTesting();
      openRun(DISPOSABLE_VMS, List.of(), "lab-0a1b2c3d-1", "lab-0a1b2c3d-2", "lab-0a1b2c3d-3");

      // Act & Assert
      createRun(atomicTesting, new LabRunCreateInput(DISPOSABLE_VMS, null, false))
          .andExpect(status().isConflict());
    }
  }
}
