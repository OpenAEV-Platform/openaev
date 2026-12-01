package io.openaev.scheduler.jobs;

import io.openaev.collectors.expectations_expiration_manager.config.ExpectationsExpirationManagerConfig;
import io.openaev.collectors.expectations_expiration_manager.service.ExpectationsExpirationManagerService;
import io.openaev.collectors.expectations_expiration_manager.service.ExpirationManagerTenants;
import io.openaev.rest.collector.service.CollectorService;
import io.openaev.scheduler.TenantScopedJobRunner;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.quartz.DisallowConcurrentExecution;
import org.quartz.Job;
import org.quartz.JobExecutionContext;
import org.springframework.stereotype.Component;

/** Expires the pending expectations of every enrolled tenant, one tenant after the other. */
@Component
@DisallowConcurrentExecution
@RequiredArgsConstructor
@Slf4j
public class ExpectationsExpirationJob implements Job {

  private final ExpirationManagerTenants expirationManagerTenants;
  private final ExpectationsExpirationManagerService expectationsExpirationManagerService;
  private final CollectorService collectorService;
  private final ExpectationsExpirationManagerConfig expectationsExpirationManagerConfig;
  private final TenantScopedJobRunner tenantScopedJobRunner;

  @Override
  public void execute(JobExecutionContext context) {
    for (String tenantId : expirationManagerTenants.enrolled()) {
      runInTenant(
          tenantId, () -> expectationsExpirationManagerService.computeExpectations(tenantId));
      runInTenant(
          tenantId,
          () ->
              collectorService.updateLastExecution(
                  expectationsExpirationManagerConfig.getId(), tenantId));
    }
  }

  private void runInTenant(String tenantId, Runnable work) {
    try {
      tenantScopedJobRunner.runInTenant(tenantId, work);
    } catch (RuntimeException e) {
      // One tenant's failure must not stop the expiration of the others.
      log.error("Expectations expiration failed for tenant {}", tenantId, e);
    }
  }
}
