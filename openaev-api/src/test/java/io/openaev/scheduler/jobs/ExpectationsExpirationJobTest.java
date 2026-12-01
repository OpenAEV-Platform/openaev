package io.openaev.scheduler.jobs;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import io.openaev.collectors.expectations_expiration_manager.config.ExpectationsExpirationManagerConfig;
import io.openaev.collectors.expectations_expiration_manager.service.ExpectationsExpirationManagerService;
import io.openaev.collectors.expectations_expiration_manager.service.ExpirationManagerTenants;
import io.openaev.rest.collector.service.CollectorService;
import io.openaev.scheduler.TenantScopedJobRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("ExpectationsExpirationJob")
class ExpectationsExpirationJobTest {

  private static final String TENANT_A = "tenant-a";
  private static final String TENANT_B = "tenant-b";

  @Mock private ExpectationsExpirationManagerService expirationService;
  @Mock private CollectorService collectorService;
  @Mock private TenantScopedJobRunner tenantScopedJobRunner;

  private final ExpirationManagerTenants tenants = new ExpirationManagerTenants();
  private final ExpectationsExpirationManagerConfig config =
      new ExpectationsExpirationManagerConfig();
  private ExpectationsExpirationJob job;

  @BeforeEach
  void setUp() {
    doAnswer(
            invocation -> {
              invocation.<Runnable>getArgument(1).run();
              return null;
            })
        .when(tenantScopedJobRunner)
        .runInTenant(anyString(), any(Runnable.class));
    job =
        new ExpectationsExpirationJob(
            tenants, expirationService, collectorService, config, tenantScopedJobRunner);
  }

  @Nested
  @DisplayName("One round of the job")
  class OneRound {

    @Test
    @DisplayName("Expires every enrolled tenant in its own scope and skips a withdrawn one")
    void given_enrolledAndWithdrawnTenants_should_expireOnlyEnrolledOnes() {
      // Arrange
      tenants.enroll(TENANT_A);
      tenants.enroll(TENANT_B);
      tenants.withdraw(TENANT_B);

      // Act
      job.execute(null);

      // Assert
      verify(tenantScopedJobRunner, times(2)).runInTenant(eq(TENANT_A), any(Runnable.class));
      verify(expirationService).computeExpectations(TENANT_A);
      verify(collectorService).updateLastExecution(config.getId(), TENANT_A);
      verify(expirationService, never()).computeExpectations(TENANT_B);
    }

    @Test
    @DisplayName("A failing tenant does not stop the expiration of the others")
    void given_failingTenant_should_expireTheOthers() {
      // Arrange
      tenants.enroll(TENANT_A);
      tenants.enroll(TENANT_B);
      doThrow(new RuntimeException("query timeout"))
          .when(expirationService)
          .computeExpectations(TENANT_A);

      // Act
      job.execute(null);

      // Assert
      verify(expirationService).computeExpectations(TENANT_B);
      verify(collectorService).updateLastExecution(config.getId(), TENANT_A);
      verify(collectorService).updateLastExecution(config.getId(), TENANT_B);
    }
  }
}
