package io.openaev.datapack.packs;

import static io.openaev.service.ImportArchiveReader.MAX_ENTRY_SIZE_KEY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.ScenarioRepository;
import io.openaev.processor.datapack.V20260101_Starter_pack;
import io.openaev.service.DataPackService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** The starter pack provisions a tenant when the archive entry size refuses some of its files. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@TestPropertySource(properties = MAX_ENTRY_SIZE_KEY + "=256KB")
@DisplayName("the starter pack provisioning with a lower archive entry size")
class StarterPackImportLimitsTest extends IntegrationTest {

  // Of the three scenario files of the test pack, one is past 256 KB.
  private static final int SCENARIOS_WITHIN_THE_ENTRY_SIZE = 2;

  @Autowired private V20260101_Starter_pack starterPack;
  @Autowired private DataPackService dataPackService;
  @Autowired private ScenarioRepository scenarioRepository;
  @Autowired private PlatformTransactionManager transactionManager;

  @Nested
  @DisplayName("scenario files past the entry size")
  class RefusedScenarios {

    @Test
    @DisplayName("the provisioning transaction can commit and the other files are imported")
    void given_scenarioFilesPastTheEntrySize_should_leaveTheProvisioningTransactionCommittable() {
      // Arrange
      ReflectionTestUtils.setField(starterPack, "isStarterPackEnabled", true);
      Tenant tenant = new Tenant(Tenant.DEFAULT_TENANT_UUID);

      // Act
      boolean rollbackOnly =
          new TransactionTemplate(transactionManager)
              .execute(
                  status -> {
                    starterPack.process(tenant);
                    return status.isRollbackOnly();
                  });

      // Assert
      assertFalse(rollbackOnly);
      assertEquals(SCENARIOS_WITHIN_THE_ENTRY_SIZE, scenarioRepository.count());
      assertTrue(dataPackService.findByIdAndTenant(starterPack.getPackId(), tenant).isPresent());
    }
  }
}
