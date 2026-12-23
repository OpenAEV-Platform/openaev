package io.openaev.utils.helpers;

import static io.openaev.utils.fixtures.MarkingDefinitionFixture.DEFAULT_COLOR;
import static io.openaev.utils.fixtures.MarkingDefinitionFixture.DEFAULT_ORDER;
import static io.openaev.utils.fixtures.MarkingDefinitionFixture.createMarkingDefinition;
import static io.openaev.utils.fixtures.MarkingDefinitionFixture.uniqueDefinition;

import io.openaev.config.cache.MarkingClearanceCacheManager;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Group;
import io.openaev.database.model.MarkingDefinition;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.UserRepository;
import io.openaev.multitenancy.DependenciesManagerException;
import io.openaev.service.account.CatalogConnectorPrivilegeService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.TenantRoleFixture;
import io.openaev.utils.fixtures.TokenFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.MarkingDefinitionComposer;
import io.openaev.utils.fixtures.composers.TenantGroupComposer;
import io.openaev.utils.fixtures.composers.TenantRoleComposer;
import io.openaev.utils.fixtures.composers.TokenComposer;
import io.openaev.utils.fixtures.composers.UserComposer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Seeds a committed tenant with a green and a red marking, one endpoint carrying each, members
 * whose group grants some of those markings, and the tenant's catalog connector account, then
 * deletes them. For test classes that are not transactional: every write commits in the tenant
 * through {@link TenantScopedTransaction}, as in production.
 */
@Component
@RequiredArgsConstructor
public class MarkingClearanceTestHelper {

  private static final int GREEN_ORDER = DEFAULT_ORDER;
  private static final int RED_ORDER = DEFAULT_ORDER + 10;
  private static final String NAME_PREFIX = "marked-asset-";

  /** The two markings of the tenant and the endpoint carrying each one from its insert. */
  public record MarkedAssets(
      MarkingDefinition green, MarkingDefinition red, Endpoint greenAsset, Endpoint redAsset) {}

  private final TenantIsolationTestHelper tenantHelper;
  private final TenantScopedTransaction tenantTx;
  private final UserRepository userRepository;
  private final CatalogConnectorPrivilegeService catalogConnectorPrivilegeService;
  private final MarkingClearanceCacheManager markingClearanceCacheManager;
  private final MarkingDefinitionComposer markingDefinitionComposer;
  private final TenantRoleComposer tenantRoleComposer;
  private final TenantGroupComposer tenantGroupComposer;
  private final UserComposer userComposer;
  private final TokenComposer tokenComposer;
  private final EndpointComposer endpointComposer;

  // -- Seeding --

  /**
   * Resets the composers this helper uses and commits a new tenant.
   *
   * @return the id of the new tenant
   */
  public String createTenant(String name) throws DependenciesManagerException {
    markingDefinitionComposer.reset();
    tenantRoleComposer.reset();
    tenantGroupComposer.reset();
    userComposer.reset();
    tokenComposer.reset();
    endpointComposer.reset();
    return tenantHelper.createTenant(name).getId();
  }

  public <T> T inTenant(String tenantId, Supplier<T> work) {
    return tenantTx.execute(TxCtx.forTenant(tenantId), work);
  }

  /** Runs inside {@link #inTenant}. */
  public MarkedAssets markedAssets(String tenantId) {
    MarkingDefinition green = marking(tenantId, GREEN_ORDER);
    MarkingDefinition red = marking(tenantId, RED_ORDER);
    return new MarkedAssets(green, red, endpoint(tenantId, green), endpoint(tenantId, red));
  }

  /** Runs inside {@link #inTenant}. */
  public User member(
      String tenantId, Set<MarkingDefinition> markings, Set<Capability> capabilities) {
    return persistMember(tenantId, newUser(), markings, capabilities);
  }

  /** Runs inside {@link #inTenant}. The user authenticates with the given bearer token. */
  public User memberWithToken(
      String tenantId,
      Set<MarkingDefinition> markings,
      Set<Capability> capabilities,
      String token) {
    return persistMember(
        tenantId,
        newUser().withToken(tokenComposer.forToken(TokenFixture.getTokenWithValue(token))),
        markings,
        capabilities);
  }

  /**
   * Adds the member to a new group of the tenant granting these markings, then drops the member's
   * cached clearance in the tenant, as a change of group does. The key is dropped by name: the
   * members of this helper hold no tenant membership. Runs outside {@link #inTenant}.
   */
  public void grant(String tenantId, User member, Set<MarkingDefinition> markings) {
    inTenant(
        tenantId,
        () -> {
          persistGroup(tenantId, member, markings, Set.of());
          return null;
        });
    markingClearanceCacheManager.evict(member.getId(), tenantId);
  }

  /**
   * The bearer token of the tenant's catalog connector account, whose group receives every marking
   * the tenant holds at that moment.
   */
  public String connectorToken(String tenantId) {
    return inTenant(
        tenantId,
        () ->
            catalogConnectorPrivilegeService.getOrCreateToken(TxCtx.forTenant(tenantId), tenantId));
  }

  // -- Cleanup --

  /**
   * Deletes the members and the connector account, which belong to no tenant, then the tenant and
   * every row it holds.
   */
  public void deleteTenant(String tenantId, Collection<User> members) {
    String connectorEmail = CatalogConnectorPrivilegeService.accountEmail(tenantId);
    inTenant(
        tenantId,
        () -> {
          members.forEach(user -> userRepository.deleteByIdNative(user.getId()));
          userRepository
              .findByEmailIgnoreCase(connectorEmail)
              .ifPresent(account -> userRepository.deleteByIdNative(account.getId()));
          return null;
        });
    tenantHelper.deleteCommittedTenants(tenantId);
  }

  private MarkingDefinition marking(String tenantId, int order) {
    return markingDefinitionComposer
        .forMarkingDefinition(
            createMarkingDefinition(
                MarkingDefinition.TYPE_TLP, uniqueDefinition(), order, DEFAULT_COLOR))
        .withTenantId(tenantId)
        .persist()
        .get();
  }

  /** An endpoint of the tenant with a unique host name, carrying one marking from its insert. */
  private Endpoint endpoint(String tenantId, MarkingDefinition marking) {
    Endpoint endpoint = EndpointFixture.createEndpoint(NAME_PREFIX + uniqueDefinition());
    endpoint.setHostname("host-" + UUID.randomUUID() + ".example.com");
    endpoint.setMarkingIds(new String[] {marking.getId()});
    return endpointComposer.forEndpoint(endpoint).withTenant(new Tenant(tenantId)).persist().get();
  }

  private UserComposer.Composer newUser() {
    return userComposer.forUser(
        UserFixture.getUser("Tenant", "Member", "member-" + UUID.randomUUID() + "@example.com"));
  }

  private User persistMember(
      String tenantId,
      UserComposer.Composer account,
      Set<MarkingDefinition> markings,
      Set<Capability> capabilities) {
    User user = account.persist().get();
    persistGroup(tenantId, user, markings, capabilities);
    return user;
  }

  private void persistGroup(
      String tenantId, User user, Set<MarkingDefinition> markings, Set<Capability> capabilities) {
    Group group = TenantGroupFixture.getGroup(NAME_PREFIX + uniqueDefinition());
    group.setUsers(new ArrayList<>(List.of(user)));
    group.setMarkings(new HashSet<>(markings));
    tenantGroupComposer
        .forGroup(group)
        .withTenant(new Tenant(tenantId))
        .withRole(
            tenantRoleComposer.forRole(
                TenantRoleFixture.getRole(NAME_PREFIX + uniqueDefinition(), capabilities)))
        .persist();
  }
}
