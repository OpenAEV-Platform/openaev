package io.openaev.database.repository;

import static io.openaev.database.model.lab.LabRunMode.DISPOSABLE_VMS;
import static io.openaev.database.model.lab.LabRunMode.LAB_VMS;
import static io.openaev.utils.fixtures.LabRunFixture.createDefaultLabRun;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.lab.LabRun;
import io.openaev.database.model.lab.LabRunStatus;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.LabRunComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("LabRunRepository integration tests")
class LabRunRepositoryTest extends IntegrationTest {

  private static final String TENANT_ID = Tenant.DEFAULT_TENANT_UUID;

  @Autowired private LabRunRepository labRunRepository;
  @Autowired private LabRunComposer labRunComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private EndpointComposer endpointComposer;

  @BeforeEach
  void setUp() {
    labRunComposer.reset();
    injectComposer.reset();
    endpointComposer.reset();
  }

  private LabRun persistRun(LabRunStatus status, EndpointComposer.Composer... endpoints) {
    LabRunComposer.Composer run =
        labRunComposer.forLabRun(createDefaultLabRun(DISPOSABLE_VMS, status));
    for (EndpointComposer.Composer endpoint : endpoints) {
      run.withAsset(endpoint);
    }
    return run.persist().get();
  }

  private void flushAndClear() {
    entityManager.flush();
    entityManager.clear();
  }

  @Nested
  @DisplayName("Runs at a set of steps")
  class RunsAtSteps {

    @Test
    @DisplayName("The open steps return the runs holding VMs, not the ended ones")
    void given_runsAtEveryStep_should_returnOnlyTheOpenOnesForTheOpenSteps() {
      // Arrange
      List<LabRun> open =
          LabRunStatus.OPEN.stream().map(LabRunRepositoryTest.this::persistRun).toList();
      LabRun done = persistRun(LabRunStatus.DONE);
      LabRun failed = persistRun(LabRunStatus.FAILED);
      flushAndClear();

      // Act
      List<LabRun> found = labRunRepository.findByTenantIdAndStatusIn(TENANT_ID, LabRunStatus.OPEN);

      // Assert
      assertThat(found)
          .extracting(LabRun::getId)
          .containsAll(open.stream().map(LabRun::getId).toList())
          .doesNotContain(done.getId(), failed.getId());
    }
  }

  @Nested
  @DisplayName("Runs holding lab endpoints")
  class RunsHoldingEndpoints {

    @Test
    @DisplayName("An open run on the endpoint holds it, an ended one does not")
    void given_openAndEndedRunsOnAnEndpoint_should_returnTheOpenRunOnly() {
      // Arrange
      EndpointComposer.Composer endpoint =
          endpointComposer.forEndpoint(EndpointFixture.createEndpoint());
      LabRun running = persistRun(LabRunStatus.RUNNING, endpoint);
      LabRun done = persistRun(LabRunStatus.DONE, endpoint);
      String endpointId = endpoint.get().getId();
      flushAndClear();

      // Act
      List<LabRun> found =
          labRunRepository.findByTenantIdAndStatusInAndAssetIdIn(
              TENANT_ID, LabRunStatus.OPEN, List.of(endpointId));

      // Assert
      assertThat(found).extracting(LabRun::getId).containsExactly(running.getId());
      assertThat(found).extracting(LabRun::getId).doesNotContain(done.getId());
    }

    @Test
    @DisplayName("A run on two endpoints is returned once")
    void given_aRunOnTwoEndpoints_should_returnItOnce() {
      // Arrange
      EndpointComposer.Composer first =
          endpointComposer.forEndpoint(EndpointFixture.createEndpoint());
      EndpointComposer.Composer second =
          endpointComposer.forEndpoint(EndpointFixture.createEndpoint());
      LabRun running = persistRun(LabRunStatus.RUNNING, first, second);
      List<String> endpointIds = List.of(first.get().getId(), second.get().getId());
      flushAndClear();

      // Act
      List<LabRun> found =
          labRunRepository.findByTenantIdAndStatusInAndAssetIdIn(
              TENANT_ID, LabRunStatus.OPEN, endpointIds);

      // Assert
      assertThat(found).extracting(LabRun::getId).containsExactly(running.getId());
    }

    @Test
    @DisplayName("An endpoint no open run targets is free")
    void given_anEndpointOfNoRun_should_returnNothing() {
      // Arrange
      EndpointComposer.Composer held =
          endpointComposer.forEndpoint(EndpointFixture.createEndpoint());
      Endpoint free =
          endpointComposer.forEndpoint(EndpointFixture.createEndpoint()).persist().get();
      persistRun(LabRunStatus.RUNNING, held);
      flushAndClear();

      // Act
      List<LabRun> found =
          labRunRepository.findByTenantIdAndStatusInAndAssetIdIn(
              TENANT_ID, LabRunStatus.OPEN, List.of(free.getId()));

      // Assert
      assertThat(found).isEmpty();
    }
  }

  @Nested
  @DisplayName("Run of an atomic testing")
  class RunOfAnAtomicTesting {

    @Test
    @DisplayName("The copy that runs on lab VMs has its run, with the endpoints it targets")
    void given_aLabRunOnTheCopy_should_findItWithItsEndpoints() {
      // Arrange
      InjectComposer.Composer copy = injectComposer.forInject(InjectFixture.getDefaultInject());
      EndpointComposer.Composer endpoint =
          endpointComposer.forEndpoint(EndpointFixture.createEndpoint());
      LabRun run =
          labRunComposer
              .forLabRun(createDefaultLabRun(LAB_VMS, LabRunStatus.RUNNING))
              .withInject(copy)
              .withAsset(endpoint)
              .persist()
              .get();
      String copyId = copy.get().getId();
      String endpointId = endpoint.get().getId();
      flushAndClear();

      // Act
      Optional<LabRun> found = labRunRepository.findByTenantIdAndInjectId(TENANT_ID, copyId);

      // Assert
      assertThat(found).isPresent();
      assertThat(found.get().getId()).isEqualTo(run.getId());
      assertThat(found.get().getMode()).isEqualTo(LAB_VMS);
      assertThat(found.get().getAssets()).extracting(a -> a.getId()).containsExactly(endpointId);
      assertThat(found.get().getCreatedAt()).isNotNull();
    }

    @Test
    @DisplayName("An atomic testing on real assets has no run")
    void given_anAtomicTestingWithoutLabRun_should_findNone() {
      // Arrange
      Inject atomicTesting =
          injectComposer.forInject(InjectFixture.getDefaultInject()).persist().get();
      flushAndClear();

      // Act
      Optional<LabRun> found =
          labRunRepository.findByTenantIdAndInjectId(TENANT_ID, atomicTesting.getId());

      // Assert
      assertThat(found).isEmpty();
    }
  }
}
