package io.openaev.service.account;

import io.openaev.config.TenantWriteScopeResolver;
import io.openaev.config.cache.MarkingClearanceCacheManager;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Group;
import io.openaev.database.model.User;
import io.openaev.opencti.connectors.ConnectorBase;
import io.openaev.opencti.connectors.service.LegacyOpenCTIConnectorMigration;
import io.openaev.service.*;
import io.openaev.service.tenants.TenantUserService;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(rollbackFor = Exception.class)
@Slf4j
public class OpenCTIConnectorPrivilegeService extends ServiceAccountPrivilegeService {

  private static final String CONNECTOR_FIRSTNAME = "Security Coverage";
  private static final String CONNECTOR_LASTNAME = "OpenCTI Connector";

  LegacyOpenCTIConnectorMigration legacyOpenCTIConnectorMigration;
  private final TenantScopedTransaction tenantTx;

  @Autowired
  public OpenCTIConnectorPrivilegeService(
      TenantRoleService tenantRoleService,
      TenantGroupService tenantGroupService,
      UserService userService,
      TenantUserService tenantUserService,
      MarkingClearanceCacheManager markingClearanceCacheManager,
      TenantWriteScopeResolver writeScopeResolver,
      UserGroupMembershipService userGroupMembershipService,
      LegacyOpenCTIConnectorMigration legacyOpenCTIConnectorMigration,
      TenantScopedTransaction tenantTx) {
    super(
        tenantRoleService,
        tenantGroupService,
        userService,
        tenantUserService,
        markingClearanceCacheManager,
        writeScopeResolver,
        userGroupMembershipService);
    this.legacyOpenCTIConnectorMigration = legacyOpenCTIConnectorMigration;
    this.tenantTx = tenantTx;
  }

  @Override
  protected WellKnownAccess wellKnownAccess() {
    return ReservedServiceAccount.OPENCTI_CONNECTOR.access();
  }

  @Override
  protected boolean receivesEveryMarking() {
    return true;
  }

  /**
   * Ensures a privileged technical user exists for the given OpenCTI connector. Creates or updates
   * the user, its group, role, and tenant attachment as needed.
   */
  public void ensurePrivilegedUserExistsForConnector(ConnectorBase connector) {
    // The whole chain below runs from a Quartz job (OpenCTIConnectorRegisterPingJob), so nothing
    // upstream carries a tenant scope. The well-known group's `markings` is an eager association
    // over the v2-active `marking_definitions` table: with no scope the inspector fail-closes and
    // the group is ensured granting no marking. The connector names its own tenant, which is the
    // only correct scope here - `marking_definitions.tenant_id` is NOT NULL, so a group may only
    // grant markings of its own tenant and a wider scope could only bring another tenant's in.
    // setScopeOnCurrentTransaction rather than execute(): this method is @Transactional, the
    // transaction is already open and is the unit of work the register/ping flow commits, while
    // the OpenCTI HTTP calls deliberately happen after it, outside any transaction.
    TxCtx ctx = TxCtx.forTenant(connector.getTenantId());
    tenantTx.setScopeOnCurrentTransaction(ctx);

    String email = ReservedServiceAccount.OPENCTI_CONNECTOR.emailFor(connector.getId());

    // TODO: remove once all deployments have been migrated to multi-tenant
    legacyOpenCTIConnectorMigration.deleteLegacyConnectorIfExists(email);

    Group group =
        ensureWellKnownGroupWithRole(
            ensureWellKnownRole(ctx, connector.getTenantId()), connector.getTenantId());
    Optional<User> connectorUser =
        userService.findByTokenAndTenantId(connector.getToken(), connector.getTenantId());
    Optional<User> existingEmailUser = userService.findByEmailIgnoreCase(email);

    // A token-matched user keeps its token; an email-matched one has none and gets the connector's.
    if (connectorUser.isEmpty() && existingEmailUser.isPresent()) {
      log.warn(
          "User with email {} already exists, but no token found. Reusing existing user.",
          existingEmailUser.get().getEmail());
    }
    provisionAccount(
        connector.getTenantId(),
        group,
        new AccountIdentity(email, CONNECTOR_FIRSTNAME, CONNECTOR_LASTNAME),
        connectorUser.or(() -> existingEmailUser),
        connector.getToken(),
        connectorUser.isPresent() ? TokenPolicy.KEEP : TokenPolicy.ADD);
  }
}
