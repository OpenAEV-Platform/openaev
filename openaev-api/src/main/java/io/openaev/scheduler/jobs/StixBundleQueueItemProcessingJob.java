package io.openaev.scheduler.jobs;

import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.TenantRepository;
import io.openaev.opencti.connectors.service.OpenCTIConnectorService;
import io.openaev.scheduler.TenantScopedJobRunner;
import io.openaev.service.stix.StixBundleQueueService;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.quartz.DisallowConcurrentExecution;
import org.quartz.Job;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.springframework.stereotype.Component;

@Component
@DisallowConcurrentExecution
@RequiredArgsConstructor
public class StixBundleQueueItemProcessingJob implements Job {
  private final StixBundleQueueService stixBundleQueueService;
  private final OpenCTIConnectorService openCTIConnectorService;
  private final TenantScopedJobRunner tenantScopedJobRunner;
  private final TenantRepository tenantRepository;

  @Override
  public void execute(JobExecutionContext context) throws JobExecutionException {
    List<Tenant> activeTenants = tenantRepository.findAllByDeletedAtIsNull();
    // every tenant gets to dequeue a single queued bundle per tick
    for (Tenant tenant : activeTenants) {
      tenantScopedJobRunner.runInTenant(
          tenant.getId(),
          () -> {
            Optional<User> caller =
                openCTIConnectorService.getConnectorAssociatedUser(tenant.getId());
            caller.ifPresent(
                user -> stixBundleQueueService.popAndProcessQueuedBundleAs(tenant.getId(), user));
          });
    }
  }
}
