package io.openaev.config;

import io.openaev.annotation.AllowRawJdbc;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Reads an inject's own {@code tenant_id} by primary key, scope-free, so {@link InjectTenantScope}
 * can pick, among the caller's own tenants, the one the inject lives in.
 *
 * <p>Raw JDBC on purpose: this lookup is what CHOOSES the transaction's tenant scope, so it cannot
 * itself run under that scope - a scoped read of {@code injects} (a tenant-active table) would be
 * filtered against a scope that has not been decided yet. It therefore bypasses the Hibernate
 * statement inspector, like {@link AutonomousRunTenantLocator}.
 *
 * <p>No tenant guarantee is lost: the value it returns is never a scope by itself. {@link
 * TxCtxArgumentResolver} keeps it only when the caller is already a member of that tenant (the
 * membership set every caller-authorized scope is drawn from, soft-deleted tenants excluded), and
 * otherwise falls back to the standard resolution, so an unknown inject and an inject of a tenant
 * the caller cannot reach resolve the same scope and answer the same way. The read projects only
 * the inject's immutable {@code tenant_id}, addressed by primary key; it never reads or writes
 * anything else.
 *
 * <p>Runs before the request's {@code @Transactional} boundary opens, so it acquires its own
 * connection; when a transaction is already bound to the thread (integration tests) it joins it.
 * {@code InjectTenantLocatorTest} pins the exact statement and the single call site.
 */
@Component
@RequiredArgsConstructor
@AllowRawJdbc(
    reason =
        "Resolves an inject's own tenant_id by primary key so the request scope of an inject"
            + " route can be narrowed to that tenant, BEFORE the transaction (and thus the scope) is"
            + " opened. This read is what CHOOSES the scope, so it cannot be tenant-scoped itself; it"
            + " must bypass the inspector. The value is kept only when the caller is a member of that"
            + " tenant (TxCtxArgumentResolver), so it never widens a caller's reach. It reads only the"
            + " inject's immutable tenant_id by primary key and touches nothing else; the exemption"
            + " is pinned read-only by InjectTenantLocatorTest.")
public class InjectTenantLocator {

  /**
   * The one statement this class may ever emit: a single-row read of the inject's own tenant
   * attribution, addressed by primary key, projecting nothing else. Pinned verbatim by {@code
   * InjectTenantLocatorTest} so any widening fails the build.
   */
  static final String SELECT_INJECT_TENANT =
      "SELECT i.tenant_id FROM injects i WHERE i.inject_id = ?";

  private final JdbcTemplate jdbcTemplate;

  /**
   * The tenant that owns the inject, or empty when no such inject exists. A present-but-blank
   * tenant is also returned as empty so the caller falls back to the standard resolution.
   */
  public Optional<String> findInjectTenant(String injectId) {
    if (injectId == null || injectId.isBlank()) {
      return Optional.empty();
    }
    return jdbcTemplate
        .query(SELECT_INJECT_TENANT, (rs, rowNum) -> rs.getString(1), injectId)
        .stream()
        .findFirst()
        .filter(tenant -> tenant != null && !tenant.isBlank());
  }
}
