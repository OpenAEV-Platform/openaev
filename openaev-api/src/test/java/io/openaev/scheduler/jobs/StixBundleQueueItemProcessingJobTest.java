package io.openaev.scheduler.jobs;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.openaev.database.model.Tenant;
import io.openaev.database.repository.TenantRepository;
import io.openaev.scheduler.TenantScopedJobRunner;
import io.openaev.service.stix.StixBundleQueueService;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("StixBundleQueueItemProcessingJob")
class StixBundleQueueItemProcessingJobTest {

  private static final String TENANT_A = "tenant-a";
  private static final String TENANT_B = "tenant-b";

  @Mock private StixBundleQueueService stixBundleQueueService;
  @Mock private TenantScopedJobRunner tenantScopedJobRunner;
  @Mock private TenantRepository tenantRepository;

  @InjectMocks private StixBundleQueueItemProcessingJob job;

  @Test
  @DisplayName("Should process the queue of each active tenant in its own scope")
  void given_activeTenants_should_processQueueOfEachTenantInItsScope() throws Exception {
    // Arrange
    when(tenantRepository.findAllByDeletedAtIsNull())
        .thenReturn(List.of(new Tenant(TENANT_A), new Tenant(TENANT_B)));
    doAnswer(
            invocation -> {
              invocation.<Runnable>getArgument(1).run();
              return null;
            })
        .when(tenantScopedJobRunner)
        .runInTenant(any(), any());

    // Act
    job.execute(null);

    // Assert
    verify(tenantScopedJobRunner).runInTenant(eq(TENANT_A), any());
    verify(tenantScopedJobRunner).runInTenant(eq(TENANT_B), any());
    verify(stixBundleQueueService).popAndProcessQueuedBundleInTenant(TENANT_A);
    verify(stixBundleQueueService).popAndProcessQueuedBundleInTenant(TENANT_B);
  }
}
