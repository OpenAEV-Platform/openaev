package io.openaev.database.repository;

import static io.openaev.database.model.lab.LabRunMode.DISPOSABLE_VMS;
import static io.openaev.utils.fixtures.LabRunFixture.createDefaultLabRun;
import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.architecture.CoversTenantIsolation;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.lab.LabRun;
import io.openaev.database.model.lab.LabRunStatus;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

@CoversTenantIsolation("lab_runs")
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("lab_runs read isolation under a tenant scope")
class LabRunIsolationTest extends IntegrationTest {

  @Autowired private LabRunRepository labRunRepository;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private TenantIsolationTestHelper tenantHelper;

  private String tenantA;
  private String tenantB;
  private String runIdA;

  @BeforeEach
  void seedTwoTenantsWithOneRunEach() throws Exception {
    tenantA = tenantHelper.createTenantWithCurrentUser("lab-run-a").getId();
    tenantB = tenantHelper.createTenantWithCurrentUser("lab-run-b").getId();
    runIdA = labRunRepository.save(run(tenantA)).getId();
    labRunRepository.save(run(tenantB));
    // Out of the persistence context, so the reads issue the SELECT the scope rewrites.
    entityManager.flush();
    entityManager.clear();
  }

  @Test
  @DisplayName("under tenant A's scope, B's run is not read even when the query names tenant B")
  void given_tenantAScope_should_notReadTenantBRun() {
    // Arrange
    tenantTx.setScopeOnCurrentTransaction(TxCtx.forTenant(tenantA));

    // Act & Assert
    assertThat(labRunRepository.findByTenantIdAndStatusIn(tenantB, LabRunStatus.OPEN)).isEmpty();
    assertThat(labRunRepository.findByTenantIdAndStatusIn(tenantA, LabRunStatus.OPEN))
        .extracting(LabRun::getId)
        .containsExactly(runIdA);
  }

  private static LabRun run(String tenantId) {
    LabRun run = createDefaultLabRun(DISPOSABLE_VMS, LabRunStatus.RUNNING);
    run.setTenant(new Tenant(tenantId));
    return run;
  }
}
