package io.openaev.scheduler.jobs;

import io.openaev.database.model.Tenant;
import io.openaev.database.repository.TenantRepository;
import io.openaev.scheduler.TenantScopedJobRunner;
import io.openaev.service.stix.StixBundleQueueService;
import java.time.Duration;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.quartz.DisallowConcurrentExecution;
import org.quartz.Job;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.springframework.stereotype.Component;

@Component
@DisallowConcurrentExecution
@RequiredArgsConstructor
public class StixBundleQueueItemCleanupJob implements Job {
  public static final String STIX_BUNDLE_QUEUE_ITEM_CLEANUP_JOB = "stixBundleQueueItemCleanupJob";
  public static final String STIX_BUNDLE_QUEUE_ITEM_CLEANUP_TRIGGER =
      "stixBundleQueueItemCleanupTrigger";
  static final Duration RETENTION = Duration.ofHours(24);

  private final StixBundleQueueService stixBundleQueueService;
  private final TenantScopedJobRunner tenantScopedJobRunner;
  private final TenantRepository tenantRepository;

  @Override
  public void execute(JobExecutionContext context) throws JobExecutionException {
    Instant processedBefore = Instant.now().minus(RETENTION);
    for (Tenant tenant : tenantRepository.findAllByDeletedAtIsNull()) {
      tenantScopedJobRunner.runInTenant(
          tenant.getId(),
          () -> stixBundleQueueService.deleteItemsProcessedBefore(tenant.getId(), processedBefore));
    }
  }
}
