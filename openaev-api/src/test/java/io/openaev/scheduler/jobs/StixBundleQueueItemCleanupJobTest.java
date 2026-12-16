package io.openaev.scheduler.jobs;

import static io.openaev.scheduler.jobs.StixBundleQueueItemCleanupJob.RETENTION;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.openaev.database.model.Tenant;
import io.openaev.database.repository.TenantRepository;
import io.openaev.scheduler.TenantScopedJobRunner;
import io.openaev.service.stix.StixBundleQueueService;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("StixBundleQueueItemCleanupJob")
class StixBundleQueueItemCleanupJobTest {

  private static final String TENANT_A = "tenant-a";
  private static final String TENANT_B = "tenant-b";

  @Mock private StixBundleQueueService stixBundleQueueService;
  @Mock private TenantScopedJobRunner tenantScopedJobRunner;
  @Mock private TenantRepository tenantRepository;

  @InjectMocks private StixBundleQueueItemCleanupJob job;

  @Test
  @DisplayName("Should delete the items of each active tenant processed before the retention")
  void given_activeTenants_should_deleteItemsProcessedBeforeRetentionInEachTenant()
      throws Exception {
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
    Instant earliestThreshold = Instant.now().minus(RETENTION);

    // Act
    job.execute(null);

    // Assert
    Instant latestThreshold = Instant.now().minus(RETENTION);
    verify(tenantScopedJobRunner).runInTenant(eq(TENANT_A), any());
    verify(tenantScopedJobRunner).runInTenant(eq(TENANT_B), any());
    ArgumentCaptor<Instant> thresholdA = ArgumentCaptor.forClass(Instant.class);
    ArgumentCaptor<Instant> thresholdB = ArgumentCaptor.forClass(Instant.class);
    verify(stixBundleQueueService).deleteItemsProcessedBefore(eq(TENANT_A), thresholdA.capture());
    verify(stixBundleQueueService).deleteItemsProcessedBefore(eq(TENANT_B), thresholdB.capture());
    assertThat(thresholdA.getValue()).isBetween(earliestThreshold, latestThreshold);
    assertThat(thresholdB.getValue()).isEqualTo(thresholdA.getValue());
  }
}
