package io.openaev.processor.datapack;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import io.openaev.database.model.Tenant;
import io.openaev.service.DataPackService;
import io.openaev.service.TenantGroupService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** Unit test of the failure path of the datapack protecting the "Admin" group. */
@ExtendWith(MockitoExtension.class)
@DisplayName("DataPack V20261214 protected admin group, failure")
class V20261214_Protected_admin_groupFailureTest {

  private static final String TENANT_ID = "tenant-a";

  @Mock private DataPackService dataPackService;
  @Mock private TenantGroupService tenantGroupService;

  @Test
  @DisplayName("Given the lookup fails, should report the datapack as not processed")
  void given_lookupFails_should_reportNotProcessed() {
    // Arrange
    when(tenantGroupService.findByNameAndTenantId(PresetTenantData.ADMIN, TENANT_ID))
        .thenThrow(new IllegalStateException("database down"));
    V20261214_Protected_admin_group dataPack =
        new V20261214_Protected_admin_group(dataPackService, tenantGroupService);

    // Act
    boolean processed = dataPack.doProcess(new Tenant(TENANT_ID));

    // Assert
    assertThat(processed).isFalse();
  }
}
