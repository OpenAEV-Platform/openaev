package io.openaev.api.threat_arsenal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantContext;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.InjectorContract;
import io.openaev.rest.injector_contract.input.InjectorContractSearchPaginationInput;
import io.openaev.service.threat_arsenal.ThreatArsenalService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.composers.InjectorContractComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The bulk delete decides the delete right of a caller who is not an administrator in the tenant it
 * writes to, whatever tenant the thread carries: the rights of the caller are read in the write
 * tenant. The service is called directly so that the right of the endpoint's own access check, read
 * in the tenant of the route, does not stand in for the decision under test.
 *
 * <p>The rows are committed, as a real request sees them, and removed after each test.
 */
@TestInstance(PER_CLASS)
@WithMockUser(isAdmin = false)
@DisplayName("Threat arsenal bulk delete reads the rights of the caller in the write tenant")
class ThreatArsenalBulkDeleteCapabilityTenantTest extends IntegrationTest {

  @Autowired private ThreatArsenalService threatArsenalService;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private DataSource dataSource;

  private final List<String> tenantIds = new ArrayList<>();
  private final List<String> contractIds = new ArrayList<>();

  @AfterEach
  void removeCommittedRows() {
    contractIds.forEach(
        id -> jdbc().update("DELETE FROM injectors_contracts WHERE injector_contract_id = ?", id));
    tenantHelper.deleteCommittedTenants(tenantIds.toArray(new String[0]));
    contractIds.clear();
    tenantIds.clear();
    TenantContext.clearCurrentTenant();
  }

  private String tenantHolding(String name, Set<Capability> capabilities) throws Exception {
    String tenantId = tenantHelper.createTenantWithCapabilities(name, capabilities).getId();
    tenantIds.add(tenantId);
    return tenantId;
  }

  private String commitUnlinkedItem(String tenantId) {
    TenantContext.setCurrentTenant(tenantId);
    try {
      String id =
          new TransactionTemplate(transactionManager)
              .execute(
                  status -> {
                    InjectorContract contract =
                        InjectorContractFixture.createDefaultInjectorContract();
                    contract.setCustom(true);
                    contract.setExternalId("bulk-delete-capability-" + UUID.randomUUID());
                    contract.setLabels(new HashMap<>(Map.of("en", "bulk-delete-capability")));
                    contract.clearInjectors();
                    return injectorContractComposer
                        .forInjectorContract(contract)
                        .persist()
                        .get()
                        .getId();
                  });
      contractIds.add(id);
      return id;
    } finally {
      TenantContext.clearCurrentTenant();
    }
  }

  private static InjectorContractSearchPaginationInput selectionOf(String contractId) {
    InjectorContractSearchPaginationInput input = new InjectorContractSearchPaginationInput();
    input.setInjectorContractIdsToProcess(List.of(contractId));
    return input;
  }

  private JdbcTemplate jdbc() {
    return new JdbcTemplate(dataSource);
  }

  private int stored(String contractId) {
    return jdbc()
        .queryForObject(
            "SELECT count(*) FROM injectors_contracts WHERE injector_contract_id = ?",
            Integer.class,
            contractId);
  }

  @Test
  @DisplayName("given_rightHeldOnlyInTheWriteTenant_should_deleteTheItemWithNoAmbientTenant")
  void given_rightHeldOnlyInTheWriteTenant_should_deleteTheItemWithNoAmbientTenant()
      throws Exception {
    // Arrange
    String writeTenant = tenantHolding("bulk-cap-write", Set.of(Capability.DELETE_THREAT_ARSENALS));
    String item = commitUnlinkedItem(writeTenant);
    TenantContext.clearCurrentTenant();

    // Act
    List<String> deleted =
        threatArsenalService.bulkDelete(TxCtx.forTenant(writeTenant), selectionOf(item));

    // Assert
    assertThat(deleted).containsExactly(item);
    assertThat(stored(item)).isZero();
  }

  @Test
  @DisplayName("given_rightHeldOnlyInTheAmbientTenant_should_deleteNothingInTheWriteTenant")
  void given_rightHeldOnlyInTheAmbientTenant_should_deleteNothingInTheWriteTenant()
      throws Exception {
    // Arrange
    String ambientTenant =
        tenantHolding("bulk-cap-ambient", Set.of(Capability.DELETE_THREAT_ARSENALS));
    String writeTenant = tenantHolding("bulk-cap-read", Set.of(Capability.ACCESS_THREAT_ARSENALS));
    String item = commitUnlinkedItem(writeTenant);
    TenantContext.setCurrentTenant(ambientTenant);

    // Act
    List<String> deleted =
        threatArsenalService.bulkDelete(TxCtx.forTenant(writeTenant), selectionOf(item));

    // Assert
    assertThat(deleted).isEmpty();
    assertThat(stored(item)).isEqualTo(1);
  }
}
