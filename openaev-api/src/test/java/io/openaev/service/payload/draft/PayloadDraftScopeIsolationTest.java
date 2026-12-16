package io.openaev.service.payload.draft;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.openaev.IntegrationTest;
import io.openaev.architecture.CoversTenantIsolation;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.repository.PayloadDraftRepository;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Isolation of {@code payload_drafts} on its own rows, at the repository: no endpoint reads a draft
 * yet. One draft per tenant, read by id under one tenant's scope.
 *
 * <p>Not {@code @Transactional}: the scoped primitive refuses to open inside an active transaction.
 * The seed is committed and swept after each test.
 */
@CoversTenantIsolation("payload_drafts")
@WithMockUser(isAdmin = true)
@DisplayName("payload_drafts refuses another tenant's draft under one tenant's scope")
class PayloadDraftScopeIsolationTest extends IntegrationTest {

  @Autowired private PayloadDraftRepository repository;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private DataSource dataSource;

  private final List<String> seededTenants = new ArrayList<>();
  private JdbcTemplate jdbc;
  private String tenantA;
  private String ownDraft;
  private String foreignDraft;

  @BeforeEach
  void seedOneDraftPerTenant() {
    jdbc = new JdbcTemplate(dataSource);
    tenantA = seedTenant();
    String tenantB = seedTenant();
    ownDraft = seedDraft(tenantA);
    foreignDraft = seedDraft(tenantB);
  }

  @AfterEach
  void sweep() {
    // Deleting a tenant deletes its drafts (ON DELETE CASCADE).
    seededTenants.forEach(
        tenantId -> jdbc.update("DELETE FROM tenants WHERE tenant_id = ?", tenantId));
    seededTenants.clear();
  }

  @Test
  @DisplayName("given a draft id, should read its own draft and not the other tenant's")
  void given_draftId_should_readOwnAndNotOtherTenants() {
    // Act
    boolean[] found =
        tenantTx.execute(
            TxCtx.forTenant(tenantA),
            () ->
                new boolean[] {
                  repository.findById(ownDraft).isPresent(),
                  repository.findById(foreignDraft).isPresent()
                });

    // Assert
    assertTrue(found[0], "A's draft must be read under A's scope");
    assertFalse(found[1], "B's draft must not be read under A's scope");
  }

  // -- FIXTURES --

  private String seedTenant() {
    String id = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO tenants (tenant_id, tenant_name, tenant_created_at, tenant_updated_at)"
            + " VALUES (?, ?, now(), now())",
        id,
        "payload-draft-iso-" + id);
    seededTenants.add(id);
    return id;
  }

  private String seedDraft(String tenantId) {
    String id = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO payload_drafts (payload_draft_id, tenant_id, payload_type, payload_name,"
            + " command_executor, command_content, draft_origin, draft_name, draft_status)"
            + " VALUES (?, ?, 'Command', 'payload-draft-iso', 'sh', 'echo', 'NEW', 'Draft',"
            + " 'DRAFT')",
        id,
        tenantId);
    return id;
  }
}
