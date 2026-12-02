package io.openaev.scheduler.jobs;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.openaev.context.TenantScopedTransaction;
import io.openaev.lab.LabAgentService;
import io.openaev.lab.LabRunService;
import io.openaev.lab.provider.LabProvider;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.PreviewFeatureService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("Lab run job, LAB preview feature off")
class LabRunJobUnitTest {

  @Mock private PreviewFeatureService previewFeatureService;
  @Mock private TenantScopedTransaction tenantTx;
  @Mock private LabRunService labRunService;
  @Mock private LabAgentService labAgentService;
  @Mock private LabProvider labProvider;
  @InjectMocks private LabRunJob job;

  @Test
  @DisplayName("Reads no run and calls no provider")
  void given_labOff_should_doNothing() {
    // Arrange
    when(previewFeatureService.isFeatureEnabled(PreviewFeature.LAB)).thenReturn(false);

    // Act
    job.execute(null);

    // Assert
    verifyNoInteractions(tenantTx, labRunService, labAgentService, labProvider);
  }
}
