package io.openaev.rest.group;

import static io.openaev.api.groups.TenantGroupApi.GROUP_URI;
import static io.openaev.rest.role.TenantRoleApi.ROLE_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Group;
import io.openaev.database.model.Role;
import io.openaev.database.model.Tenant;
import io.openaev.rest.group.form.GroupUpdateRolesInput;
import io.openaev.rest.role.form.RoleInput;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.TenantRoleFixture;
import io.openaev.utils.fixtures.composers.TenantGroupComposer;
import io.openaev.utils.fixtures.composers.TenantRoleComposer;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.transaction.annotation.Transactional;

/**
 * Rule: a caller writes the roles of a tenant group, or updates or deletes a tenant group or role,
 * only when it holds in the tenant every capability the write adds or removes.
 *
 * <p>Transactional on purpose: the refusal is raised before any write, and each case reads the rows
 * back through {@link JdbcTemplate} after a flush, so a write that lands is seen in the same
 * transaction.
 */
@TestInstance(PER_CLASS)
@Transactional
@DisplayName("Tenant group and role writes: capabilities added or removed")
class TenantGroupRoleCapabilityApiTest extends IntegrationTest {

  private static final Capability HELD = Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES;
  private static final Capability UNHELD = Capability.BYPASS;
  private static final Set<Capability> REPLACEMENT =
      Set.of(Capability.ACCESS_TENANT_USERS_GROUPS_AND_ROLES);

  enum Site {
    GROUP_ROLES,
    GROUP_DELETE,
    ROLE_UPDATE,
    ROLE_DELETE
  }

  /** What the target holds, what the write sets, and which refusal the rule expects. */
  enum Refusal {
    UNHELD_ONLY(Set.of(UNHELD), REPLACEMENT, false, 400),
    HELD_AND_UNHELD(Set.of(HELD, UNHELD), REPLACEMENT, false, 400),
    UNHELD_ADDED(Set.of(HELD), Set.of(UNHELD), false, 400),
    ROLE_OF_ANOTHER_TENANT(Set.of(UNHELD), REPLACEMENT, true, 404);

    final Set<Capability> stored;
    final Set<Capability> replacement;
    final boolean inAnotherTenant;
    final int status;

    Refusal(Set<Capability> stored, Set<Capability> replacement, boolean other, int status) {
      this.stored = stored;
      this.replacement = replacement;
      this.inAnotherTenant = other;
      this.status = status;
    }

    boolean appliesTo(Site site) {
      return switch (this) {
        case UNHELD_ADDED -> site == Site.GROUP_ROLES;
        case ROLE_OF_ANOTHER_TENANT -> site == Site.ROLE_UPDATE || site == Site.ROLE_DELETE;
        default -> true;
      };
    }
  }

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private EntityManager entityManager;
  @Autowired private TenantIsolationTestHelper tenantIsolationHelper;
  @Autowired private TenantGroupComposer tenantGroupComposer;
  @Autowired private TenantRoleComposer tenantRoleComposer;

  /** Every site, through the tenant route (true) and the non-prefixed route (false). */
  static Stream<Arguments> sites() {
    return Stream.of(Site.values())
        .flatMap(site -> Stream.of(Arguments.of(site, true), Arguments.of(site, false)));
  }

  /** Refusal cases of every site, through both URL forms. */
  static Stream<Arguments> refusals() {
    return Stream.of(Refusal.values())
        .flatMap(
            refusal ->
                sites()
                    .filter(args -> refusal.appliesTo((Site) args.get()[0]))
                    .map(args -> Arguments.of(refusal, args.get()[0], args.get()[1])));
  }

  private record Target(String groupId, String roleId, String replacementRoleId) {}

  private Target persistTarget(Capability held) {
    return persistTarget(Set.of(held), REPLACEMENT, false);
  }

  private Target persistTarget(
      Set<Capability> stored, Set<Capability> replacementCapabilities, boolean inAnotherTenant) {
    Role replacement =
        tenantRoleComposer
            .forRole(TenantRoleFixture.getRole("ReplacementRole", replacementCapabilities))
            .persist()
            .get();
    if (inAnotherTenant) {
      String otherTenantId = otherTenantId();
      Role role =
          tenantRoleComposer
              .forRole(TenantRoleFixture.getRole("TargetRole", stored))
              .withTenant(new Tenant(otherTenantId))
              .persist()
              .get();
      entityManager.flush();
      entityManager.clear();
      return new Target(null, role.getId(), replacement.getId());
    }
    Group group =
        tenantGroupComposer
            .forGroup(TenantGroupFixture.getGroup("TargetGroup"))
            .withRole(tenantRoleComposer.forRole(TenantRoleFixture.getRole("TargetRole", stored)))
            .persist()
            .get();
    entityManager.flush();
    String roleId = group.getRoles().getFirst().getId();
    entityManager.clear();
    return new Target(group.getId(), roleId, replacement.getId());
  }

  /** A tenant the caller is not a member of. */
  private String otherTenantId() {
    try {
      String id = tenantIsolationHelper.createTenant("capability-write-other").getId();
      tenantIsolationHelper.detachCurrentUserFromTenant(id);
      return id;
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  /** Rows that exist while the write has not landed, read without any tenant scope. */
  private int rowsOf(Site site, Target target, Capability held) {
    Integer count =
        switch (site) {
          case GROUP_ROLES ->
              jdbcTemplate.queryForObject(
                  "SELECT count(*) FROM groups_roles WHERE group_id = ? AND role_id = ?",
                  Integer.class,
                  target.groupId(),
                  target.roleId());
          case GROUP_DELETE ->
              jdbcTemplate.queryForObject(
                  "SELECT count(*) FROM groups WHERE group_id = ?",
                  Integer.class,
                  target.groupId());
          case ROLE_UPDATE ->
              jdbcTemplate.queryForObject(
                  "SELECT count(*) FROM roles_capabilities WHERE role_id = ? AND capability = ?",
                  Integer.class,
                  target.roleId(),
                  held.name());
          case ROLE_DELETE ->
              jdbcTemplate.queryForObject(
                  "SELECT count(*) FROM roles WHERE role_id = ?", Integer.class, target.roleId());
        };
    return count == null ? 0 : count;
  }

  /** The stored capability whose row shows whether the write landed. */
  private static Capability checked(Refusal refusal) {
    return refusal.stored.contains(UNHELD) ? UNHELD : HELD;
  }

  private ResultActions perform(
      Site site, boolean tenantRoute, Target target, Set<Capability> replacement) throws Exception {
    String tenantId = tenantUri("{tenantId}");
    String groupBase = tenantRoute ? "/api/tenants/" + tenantId + "/groups" : GROUP_URI;
    String roleBase = tenantRoute ? "/api/tenants/" + tenantId + "/roles" : ROLE_URI;
    MockHttpServletRequestBuilder request =
        switch (site) {
          case GROUP_ROLES ->
              MockMvcRequestBuilders.put(groupBase + "/" + target.groupId() + "/roles")
                  .content(
                      asJsonString(
                          GroupUpdateRolesInput.builder()
                              .roleIds(List.of(target.replacementRoleId()))
                              .build()));
          case GROUP_DELETE -> MockMvcRequestBuilders.delete(groupBase + "/" + target.groupId());
          case ROLE_UPDATE ->
              MockMvcRequestBuilders.put(roleBase + "/" + target.roleId())
                  .content(asJsonString(new RoleInput("TargetRole", null, replacement)));
          case ROLE_DELETE -> MockMvcRequestBuilders.delete(roleBase + "/" + target.roleId());
        };
    if (!tenantRoute) {
      request.header("X-Tenant-Ids", tenantId);
    }
    return mvc.perform(
        request
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.APPLICATION_JSON)
            .with(csrf()));
  }

  /** The write is accepted and lands: the capability row or the group or role row is gone. */
  private void assertWriteLands(Site site, boolean tenantRoute, Capability held) throws Exception {
    // -------- Arrange --------
    Target target = persistTarget(held);
    assertEquals(1, rowsOf(site, target, held));

    // -------- Act & Assert --------
    perform(site, tenantRoute, target, REPLACEMENT).andExpect(status().is2xxSuccessful());

    entityManager.flush();
    assertEquals(0, rowsOf(site, target, held), "the write should have landed");
  }

  @ParameterizedTest(name = "{0}, {1}, tenant route {2}")
  @MethodSource("refusals")
  @WithMockUser(
      withCapabilities = {
        Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES,
        Capability.DELETE_TENANT_USERS_GROUPS_AND_ROLES
      })
  @DisplayName("Given a capability the caller does not hold, should refuse the write")
  void given_unheldCapability_should_refuseWriteAndLeaveRowsUnchanged(
      Refusal refusal, Site site, boolean tenantRoute) throws Exception {
    // -------- Arrange --------
    Target target = persistTarget(refusal.stored, refusal.replacement, refusal.inAnotherTenant);
    assertEquals(1, rowsOf(site, target, checked(refusal)));

    // -------- Act & Assert --------
    perform(site, tenantRoute, target, refusal.replacement).andExpect(status().is(refusal.status));
    entityManager.flush();
    assertEquals(1, rowsOf(site, target, checked(refusal)), "the rows should be unchanged");
  }

  @ParameterizedTest(name = "{0}, tenant route {1}")
  @MethodSource("sites")
  @WithMockUser(
      withCapabilities = {
        Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES,
        Capability.DELETE_TENANT_USERS_GROUPS_AND_ROLES
      })
  @DisplayName("Given only capabilities the caller holds, should accept the write")
  void given_heldCapability_should_acceptWrite(Site site, boolean tenantRoute) throws Exception {
    assertWriteLands(site, tenantRoute, HELD);
  }

  @ParameterizedTest(name = "{0}, tenant route {1}")
  @MethodSource("sites")
  @WithMockUser(isAdmin = true)
  @DisplayName("Given an administrator, should accept the write on any capability")
  void given_administrator_should_acceptWrite(Site site, boolean tenantRoute) throws Exception {
    assertWriteLands(site, tenantRoute, UNHELD);
  }

  @ParameterizedTest(name = "{0}, tenant route {1}")
  @MethodSource("sites")
  @WithMockUser(withCapabilities = {Capability.BYPASS})
  @DisplayName("Given the tenant bypass, should accept the write on any capability")
  void given_tenantBypass_should_acceptWrite(Site site, boolean tenantRoute) throws Exception {
    assertWriteLands(site, tenantRoute, UNHELD);
  }
}
