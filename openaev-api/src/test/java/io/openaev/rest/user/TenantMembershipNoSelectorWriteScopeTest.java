package io.openaev.rest.user;

import static io.openaev.rest.user.PlayerApi.PLAYER_URI;
import static io.openaev.rest.user.TenantUserApi.USER_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.api.users.dto.UserInput;
import io.openaev.database.model.Organization;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.OrganizationRepository;
import io.openaev.rest.user.form.player.PlayerBulkProcessingInput;
import io.openaev.rest.user.form.player.PlayerInput;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.OrganizationFixture;
import io.openaev.utils.fixtures.PlayerFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.composers.UserComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/**
 * The handlers that write a membership row ({@code users_tenants}) on the route with no tenant in
 * the URL: player create, player upsert, user create and user detach. The three creates take their
 * tenant from the request write scope; the detach carries {@code @RequireTenantSelector}. With no
 * {@code X-Tenant-Ids} header, what the membership row then holds depends on who calls. This pins
 * every caller shape, reading the row's {@code tenant_id} from the database, the same way {@code
 * DocumentNoSelectorWriteScopeTest} does for documents:
 *
 * <ul>
 *   <li>a member of one tenant, not the default one, writes in that tenant;
 *   <li>a member of the default tenant and of another: a create is refused with {@code
 *       TENANT_WRITE_SCOPE}, nothing written, and the detach works in the default tenant;
 *   <li>a member of two tenants without the default one: a create is refused with {@code
 *       TENANT_WRITE_SCOPE}, nothing written;
 *   <li>a caller with no membership is refused with {@code TENANT_WRITE_SCOPE}, nothing written.
 * </ul>
 *
 * <p>The player update ({@code PUT /api/players/{id}}) writes no membership row but resolves its
 * write tenant with {@code @RequireTenantSelector}, to assign the organization, and is pinned for
 * all four shapes: the organization link it writes is the one of the caller's own tenant, then of
 * the default tenant, and a refused update leaves the profile of the player unchanged.
 *
 * <p>The player delete ({@code DELETE /api/players/{id}}) and the bulk delete ({@code DELETE
 * /api/players}) resolve their write tenant with the same annotation and are pinned for every shape
 * of this list, plus a header naming two tenants ({@code TENANT_WRITE_SCOPE}); what they remove is
 * read from the memberships left.
 *
 * <p>Each handler is pinned on its own: an annotation added to a create, or dropped from the
 * update, the detach or a delete, changes the outcome of the second shape for that handler alone.
 */
@TestInstance(PER_CLASS)
@Transactional
@DisplayName("Membership writes with no tenant selector")
public class TenantMembershipNoSelectorWriteScopeTest extends IntegrationTest {

  /** Production's active tables: the handlers read and write tables the inspector gates. */
  private static final String DEFAULT_TENANT = Tenant.DEFAULT_TENANT_UUID;

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantIsolationHelper;
  @Autowired private UserComposer userComposer;
  @Autowired private OrganizationRepository organizationRepository;

  /** The three handlers that create a membership, each with its own request body. */
  private enum Creator {
    PLAYER_CREATE(PLAYER_URI),
    PLAYER_UPSERT(PLAYER_URI + "/upsert"),
    USER_CREATE(USER_URI);

    private final String uri;

    Creator(String uri) {
      this.uri = uri;
    }

    MockHttpServletRequestBuilder request(String email) {
      Object body = this == USER_CREATE ? userInput(email) : playerInput(email);
      return post(uri)
          .content(asJsonString(body))
          .contentType(MediaType.APPLICATION_JSON)
          .accept(MediaType.APPLICATION_JSON)
          .with(csrf());
    }
  }

  /** The two handlers that delete players, each with its own request. */
  private enum PlayerDeleter {
    SINGLE,
    BULK;

    MockHttpServletRequestBuilder request(User player) {
      if (this == SINGLE) {
        return delete(PLAYER_URI + "/" + player.getId())
            .accept(MediaType.APPLICATION_JSON)
            .with(csrf());
      }
      PlayerBulkProcessingInput input = new PlayerBulkProcessingInput();
      input.setUserIdsToProcess(List.of(player.getId()));
      return delete(PLAYER_URI)
          .content(asJsonString(input))
          .contentType(MediaType.APPLICATION_JSON)
          .accept(MediaType.APPLICATION_JSON)
          .with(csrf());
    }
  }

  private static UserInput userInput(String email) {
    return UserInput.builder()
        .email(email)
        .firstname("NoSelector")
        .lastname("Guard")
        .plainPassword(UserFixture.RAW_PASSWORD)
        .tagIds(List.of())
        .tenantIds(List.of())
        .build();
  }

  private static PlayerInput playerInput(String email) {
    PlayerInput input = PlayerFixture.createPlayerInput();
    input.setEmail(email);
    return input;
  }

  private static String newEmail() {
    return "noselector-" + UUID.randomUUID() + "@filigran.io";
  }

  /** Writes the seeded rows out and empties the persistence context before the request. */
  private void flushAndClearPersistenceContext() {
    entityManager.flush();
    entityManager.clear();
  }

  private List<String> membershipTenantsOf(String email) {
    entityManager.flush();
    @SuppressWarnings("unchecked")
    List<String> tenants =
        entityManager
            .createNativeQuery(
                "SELECT ut.tenant_id FROM users_tenants ut JOIN users u ON u.user_id = ut.user_id"
                    + " WHERE lower(u.user_email) = lower(:email) ORDER BY ut.tenant_id")
            .setParameter("email", email)
            .getResultList();
    return tenants;
  }

  /** A user the caller may detach, already a member of the given tenants. */
  private User memberOf(String... tenantIds) throws Exception {
    User member = userComposer.forUser(UserFixture.getUserWithDefaultEmail()).persist().get();
    for (String tenantId : tenantIds) {
      tenantIsolationHelper.attachUserToTenant(member.getId(), tenantId);
    }
    return member;
  }

  private static List<String> sorted(String... tenantIds) {
    return List.of(tenantIds).stream().sorted().toList();
  }

  private Organization organizationIn(String tenantId) {
    Organization organization = OrganizationFixture.createDefaultOrganisation();
    organization.setTenant(new Tenant(tenantId));
    return organizationRepository.save(organization);
  }

  /** The ids of the organizations the user is linked to, whatever their tenant. */
  @SuppressWarnings("unchecked")
  private List<String> organizationsOf(User player) {
    entityManager.flush();
    return entityManager
        .createNativeQuery(
            "SELECT organization_id FROM users_organizations WHERE user_id = :id"
                + " ORDER BY organization_id")
        .setParameter("id", player.getId())
        .getResultList();
  }

  /** The player update the caller sends, renaming the player. */
  private MockHttpServletRequestBuilder playerUpdate(User player) {
    return playerUpdate(player, null);
  }

  /** The same update, assigning the organization of the given id. */
  private MockHttpServletRequestBuilder playerUpdate(User player, String organizationId) {
    PlayerInput input = playerInput(player.getEmail());
    input.setFirstname("Changed-" + UUID.randomUUID());
    input.setOrganizationId(organizationId);
    return put(PLAYER_URI + "/" + player.getId())
        .content(asJsonString(input))
        .contentType(MediaType.APPLICATION_JSON)
        .accept(MediaType.APPLICATION_JSON)
        .with(csrf());
  }

  private String firstnameOf(User player) {
    entityManager.flush();
    return (String)
        entityManager
            .createNativeQuery("SELECT user_firstname FROM users WHERE user_id = :id")
            .setParameter("id", player.getId())
            .getSingleResult();
  }

  @Nested
  @DisplayName("Caller member of one tenant, not the default one")
  class SingleNonDefaultTenant {

    @ParameterizedTest(name = "{0}")
    @EnumSource(Creator.class)
    @WithMockUser(isAdmin = true)
    @DisplayName("A created membership lands in the caller's own tenant")
    void given_singleTenantCaller_should_attachToItsOwnTenant(Creator creator) throws Exception {
      // -- PREPARE --
      String tenant = tenantIsolationHelper.createTenantWithCurrentUser("noselector-solo").getId();
      flushAndClearPersistenceContext();
      String email = newEmail();

      // -- EXECUTE --
      mvc.perform(creator.request(email)).andExpect(status().is2xxSuccessful());

      // -- ASSERT --
      assertEquals(List.of(tenant), membershipTenantsOf(email));
    }

    @Test
    @WithMockUser(isAdmin = true)
    @DisplayName("A player update assigns the organization of the caller's own tenant")
    void given_singleTenantCaller_should_updateThePlayerInItsOwnTenant() throws Exception {
      // -- PREPARE --
      String tenant = tenantIsolationHelper.createTenantWithCurrentUser("noselector-solo").getId();
      Organization organizationOfTenant = organizationIn(tenant);
      User player = memberOf(tenant);
      flushAndClearPersistenceContext();

      // -- EXECUTE --
      mvc.perform(playerUpdate(player, organizationOfTenant.getId()))
          // -- ASSERT --
          .andExpect(status().isOk());
      assertEquals(List.of(organizationOfTenant.getId()), organizationsOf(player));
    }

    @Test
    @WithMockUser(isAdmin = true)
    @DisplayName("A detach removes the membership of the caller's own tenant only")
    void given_singleTenantCaller_should_detachFromItsOwnTenant() throws Exception {
      // -- PREPARE --
      String tenant = tenantIsolationHelper.createTenantWithCurrentUser("noselector-solo").getId();
      User member = memberOf(tenant, DEFAULT_TENANT);
      flushAndClearPersistenceContext();

      // -- EXECUTE --
      mvc.perform(
              delete(USER_URI + "/" + member.getId())
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isNoContent());

      // -- ASSERT --
      assertEquals(List.of(DEFAULT_TENANT), membershipTenantsOf(member.getEmail()));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(PlayerDeleter.class)
    @WithMockUser(isAdmin = true)
    @DisplayName("A player delete removes the membership of the caller's own tenant only")
    void given_singleTenantCaller_should_deleteThePlayerFromItsOwnTenant(PlayerDeleter deleter)
        throws Exception {
      // -- PREPARE --
      String tenant = tenantIsolationHelper.createTenantWithCurrentUser("noselector-solo").getId();
      User player = memberOf(tenant, DEFAULT_TENANT);
      flushAndClearPersistenceContext();

      // -- EXECUTE --
      mvc.perform(deleter.request(player)).andExpect(status().is2xxSuccessful());

      // -- ASSERT --
      assertEquals(List.of(DEFAULT_TENANT), membershipTenantsOf(player.getEmail()));
    }
  }

  @Nested
  @DisplayName("Caller member of the default tenant and of another")
  class DefaultAndAnotherTenant {

    @ParameterizedTest(name = "{0}")
    @EnumSource(Creator.class)
    @WithMockUser(isAdmin = true)
    @DisplayName("A create is refused and writes no membership")
    void given_callerOfDefaultAndB_should_refuseTheCreate(Creator creator) throws Exception {
      // -- PREPARE --
      tenantIsolationHelper.attachCurrentUserToTenant(DEFAULT_TENANT);
      tenantIsolationHelper.createTenantWithCurrentUser("noselector-default-and-b");
      flushAndClearPersistenceContext();
      String email = newEmail();

      // -- EXECUTE --
      mvc.perform(creator.request(email))
          // -- ASSERT --
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.message").value("TENANT_WRITE_SCOPE"));
      assertEquals(List.of(), membershipTenantsOf(email));
    }

    @Test
    @WithMockUser(isAdmin = true)
    @DisplayName("A player update assigns the organization of the default tenant")
    void given_callerOfDefaultAndB_should_updateThePlayerInTheDefaultTenant() throws Exception {
      // -- PREPARE --
      tenantIsolationHelper.attachCurrentUserToTenant(DEFAULT_TENANT);
      String tenantB =
          tenantIsolationHelper.createTenantWithCurrentUser("noselector-default-and-b").getId();
      Organization organizationOfDefault = organizationIn(DEFAULT_TENANT);
      User player = memberOf(DEFAULT_TENANT, tenantB);
      flushAndClearPersistenceContext();

      // -- EXECUTE --
      mvc.perform(playerUpdate(player, organizationOfDefault.getId()))
          // -- ASSERT --
          .andExpect(status().isOk());
      assertEquals(List.of(organizationOfDefault.getId()), organizationsOf(player));
    }

    @Test
    @WithMockUser(isAdmin = true)
    @DisplayName("A detach removes the membership of the default tenant only")
    void given_callerOfDefaultAndB_should_detachFromTheDefaultTenant() throws Exception {
      // -- PREPARE --
      tenantIsolationHelper.attachCurrentUserToTenant(DEFAULT_TENANT);
      String tenantB =
          tenantIsolationHelper.createTenantWithCurrentUser("noselector-default-and-b").getId();
      User member = memberOf(DEFAULT_TENANT, tenantB);
      flushAndClearPersistenceContext();

      // -- EXECUTE --
      mvc.perform(
              delete(USER_URI + "/" + member.getId())
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isNoContent());

      // -- ASSERT --
      assertEquals(List.of(tenantB), membershipTenantsOf(member.getEmail()));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(PlayerDeleter.class)
    @WithMockUser(isAdmin = true)
    @DisplayName("A player delete removes the membership of the default tenant only")
    void given_callerOfDefaultAndB_should_deleteThePlayerFromTheDefaultTenant(PlayerDeleter deleter)
        throws Exception {
      // -- PREPARE --
      tenantIsolationHelper.attachCurrentUserToTenant(DEFAULT_TENANT);
      String tenantB =
          tenantIsolationHelper.createTenantWithCurrentUser("noselector-default-and-b").getId();
      User player = memberOf(DEFAULT_TENANT, tenantB);
      flushAndClearPersistenceContext();

      // -- EXECUTE --
      mvc.perform(deleter.request(player)).andExpect(status().is2xxSuccessful());

      // -- ASSERT --
      assertEquals(List.of(tenantB), membershipTenantsOf(player.getEmail()));
    }
  }

  @Nested
  @DisplayName("Caller member of two tenants, neither of them the default one")
  class TwoTenantsWithoutDefault {

    @ParameterizedTest(name = "{0}")
    @EnumSource(Creator.class)
    @WithMockUser(isAdmin = true)
    @DisplayName("A create is refused with TENANT_SELECTOR_REQUIRED and writes nothing")
    void given_callerOfBAndC_should_refuseTheCreate(Creator creator) throws Exception {
      // -- PREPARE --
      tenantIsolationHelper.createTenantWithCurrentUser("noselector-b");
      tenantIsolationHelper.createTenantWithCurrentUser("noselector-c");
      flushAndClearPersistenceContext();
      String email = newEmail();

      // -- EXECUTE --
      mvc.perform(creator.request(email))
          // -- ASSERT --
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.message").value("TENANT_WRITE_SCOPE"));
      assertEquals(List.of(), membershipTenantsOf(email));
    }

    @Test
    @WithMockUser(isAdmin = true)
    @DisplayName("A detach is refused with TENANT_SELECTOR_REQUIRED and removes nothing")
    void given_callerOfBAndC_should_refuseTheDetach() throws Exception {
      // -- PREPARE --
      String tenantB = tenantIsolationHelper.createTenantWithCurrentUser("noselector-b").getId();
      String tenantC = tenantIsolationHelper.createTenantWithCurrentUser("noselector-c").getId();
      User member = memberOf(tenantB, tenantC);
      flushAndClearPersistenceContext();

      // -- EXECUTE --
      mvc.perform(
              delete(USER_URI + "/" + member.getId())
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          // -- ASSERT --
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.message").value("TENANT_SELECTOR_REQUIRED"));
      assertEquals(sorted(tenantB, tenantC), membershipTenantsOf(member.getEmail()));
    }

    @Test
    @WithMockUser(isAdmin = true)
    @DisplayName("A player update is refused with TENANT_SELECTOR_REQUIRED and writes nothing")
    void given_callerOfBAndC_should_refuseThePlayerUpdate() throws Exception {
      // -- PREPARE --
      String tenantB = tenantIsolationHelper.createTenantWithCurrentUser("noselector-b").getId();
      String tenantC = tenantIsolationHelper.createTenantWithCurrentUser("noselector-c").getId();
      User player = memberOf(tenantB, tenantC);
      String firstname = firstnameOf(player);
      flushAndClearPersistenceContext();

      // -- EXECUTE --
      mvc.perform(playerUpdate(player))
          // -- ASSERT --
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.message").value("TENANT_SELECTOR_REQUIRED"));
      assertEquals(firstname, firstnameOf(player));
      assertEquals(sorted(tenantB, tenantC), membershipTenantsOf(player.getEmail()));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(PlayerDeleter.class)
    @WithMockUser(isAdmin = true)
    @DisplayName("A player delete is refused with TENANT_SELECTOR_REQUIRED and removes nothing")
    void given_callerOfBAndC_should_refuseThePlayerDelete(PlayerDeleter deleter) throws Exception {
      // -- PREPARE --
      String tenantB = tenantIsolationHelper.createTenantWithCurrentUser("noselector-b").getId();
      String tenantC = tenantIsolationHelper.createTenantWithCurrentUser("noselector-c").getId();
      User player = memberOf(tenantB, tenantC);
      flushAndClearPersistenceContext();

      // -- EXECUTE --
      mvc.perform(deleter.request(player))
          // -- ASSERT --
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.message").value("TENANT_SELECTOR_REQUIRED"));
      assertEquals(sorted(tenantB, tenantC), membershipTenantsOf(player.getEmail()));
    }
  }

  @Nested
  @DisplayName("Header naming several tenants")
  class HeaderNamingTwoTenants {

    @Test
    @WithMockUser(isAdmin = true)
    @DisplayName("A player update is refused with TENANT_WRITE_SCOPE and writes nothing")
    void given_headerNamingTwoTenants_should_refuseThePlayerUpdate() throws Exception {
      // -- PREPARE --
      tenantIsolationHelper.attachCurrentUserToTenant(DEFAULT_TENANT);
      String tenantB = tenantIsolationHelper.createTenantWithCurrentUser("header-two-b").getId();
      User player = memberOf(DEFAULT_TENANT, tenantB);
      String firstname = firstnameOf(player);
      flushAndClearPersistenceContext();

      // -- EXECUTE --
      mvc.perform(playerUpdate(player).header("X-Tenant-Ids", DEFAULT_TENANT + "," + tenantB))
          // -- ASSERT --
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.message").value("TENANT_WRITE_SCOPE"));
      assertEquals(firstname, firstnameOf(player));
      assertEquals(sorted(DEFAULT_TENANT, tenantB), membershipTenantsOf(player.getEmail()));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(PlayerDeleter.class)
    @WithMockUser(isAdmin = true)
    @DisplayName("A player delete is refused with TENANT_WRITE_SCOPE and removes nothing")
    void given_headerNamingTwoTenants_should_refuseThePlayerDelete(PlayerDeleter deleter)
        throws Exception {
      // -- PREPARE --
      tenantIsolationHelper.attachCurrentUserToTenant(DEFAULT_TENANT);
      String tenantB = tenantIsolationHelper.createTenantWithCurrentUser("header-two-b").getId();
      User player = memberOf(DEFAULT_TENANT, tenantB);
      flushAndClearPersistenceContext();

      // -- EXECUTE --
      mvc.perform(deleter.request(player).header("X-Tenant-Ids", DEFAULT_TENANT + "," + tenantB))
          // -- ASSERT --
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.message").value("TENANT_WRITE_SCOPE"));
      assertEquals(sorted(DEFAULT_TENANT, tenantB), membershipTenantsOf(player.getEmail()));
    }
  }

  @Nested
  @DisplayName("Caller with no tenant membership")
  class NoMembership {

    @ParameterizedTest(name = "{0}")
    @EnumSource(Creator.class)
    @WithMockUser(isAdmin = true)
    @DisplayName("A create is refused with TENANT_WRITE_SCOPE and writes nothing")
    void given_callerWithoutMembership_should_refuseTheCreate(Creator creator) throws Exception {
      // -- PREPARE --
      flushAndClearPersistenceContext();
      String email = newEmail();

      // -- EXECUTE --
      mvc.perform(creator.request(email))
          // -- ASSERT --
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.message").value("TENANT_WRITE_SCOPE"));
      assertEquals(List.of(), membershipTenantsOf(email));
    }

    @Test
    @WithMockUser(isAdmin = true)
    @DisplayName("A detach is refused with TENANT_WRITE_SCOPE and removes nothing")
    void given_callerWithoutMembership_should_refuseTheDetach() throws Exception {
      // -- PREPARE --
      User member = memberOf(DEFAULT_TENANT);
      flushAndClearPersistenceContext();

      // -- EXECUTE --
      mvc.perform(
              delete(USER_URI + "/" + member.getId())
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          // -- ASSERT --
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.message").value("TENANT_WRITE_SCOPE"));
      assertEquals(List.of(DEFAULT_TENANT), membershipTenantsOf(member.getEmail()));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(PlayerDeleter.class)
    @WithMockUser(isAdmin = true)
    @DisplayName("A player delete is refused with TENANT_WRITE_SCOPE and removes nothing")
    void given_callerWithoutMembership_should_refuseThePlayerDelete(PlayerDeleter deleter)
        throws Exception {
      // -- PREPARE --
      User player = memberOf(DEFAULT_TENANT);
      flushAndClearPersistenceContext();

      // -- EXECUTE --
      mvc.perform(deleter.request(player))
          // -- ASSERT --
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.message").value("TENANT_WRITE_SCOPE"));
      assertEquals(List.of(DEFAULT_TENANT), membershipTenantsOf(player.getEmail()));
    }

    @Test
    @WithMockUser(isAdmin = true)
    @DisplayName("A player update is refused with TENANT_WRITE_SCOPE and writes nothing")
    void given_callerWithoutMembership_should_refuseThePlayerUpdate() throws Exception {
      // -- PREPARE --
      User player = memberOf(DEFAULT_TENANT);
      String firstname = firstnameOf(player);
      flushAndClearPersistenceContext();

      // -- EXECUTE --
      mvc.perform(playerUpdate(player))
          // -- ASSERT --
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.message").value("TENANT_WRITE_SCOPE"));
      assertEquals(firstname, firstnameOf(player));
    }
  }
}
