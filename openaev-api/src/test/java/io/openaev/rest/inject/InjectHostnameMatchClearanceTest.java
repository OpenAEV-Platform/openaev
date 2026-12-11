package io.openaev.rest.inject;

import static io.openaev.rest.inject.InjectApi.INJECT_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static io.openaev.utils.fixtures.MarkingDefinitionFixture.createMarkingDefinition;
import static io.openaev.utils.fixtures.MarkingDefinitionFixture.uniqueDefinition;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.config.cache.MarkingClearanceCacheManager;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Group;
import io.openaev.database.model.Inject;
import io.openaev.database.model.MarkingDefinition;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.GroupRepository;
import io.openaev.rest.inject.form.InjectHostnameMatchInput;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.PreviewFeatureService;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.MarkingDefinitionComposer;
import io.openaev.utils.fixtures.composers.TenantGroupComposer;
import io.openaev.utils.fixtures.composers.UserComposer;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

/**
 * The host name match answers what both the caller and the inject's launcher can see, end to end:
 * the real asset repository read in the caller's request scope (the statement inspector applies the
 * caller's clearance on {@code assets}), then the launcher's clearance. The caller holds WRITE on
 * the inject and a TLP:GREEN clearance; the launcher holds TLP:RED. A RED asset, visible to the
 * launcher only, is never answered; a GREEN asset, visible to both, is.
 *
 * <p>Markings are seeded with raw JDBC for the reason given in {@code AssetMarkingIsolationTest}.
 */
@Transactional
@TestPropertySource(properties = "openaev.marking.active-tables=assets")
@WithMockUser(withCapabilities = {Capability.MANAGE_ASSESSMENT, Capability.ACCESS_ASSETS})
@DisplayName("Host name match under the caller's and the launcher's clearance")
class InjectHostnameMatchClearanceTest extends IntegrationTest {

  @Autowired private MockMvc mvc;
  @Autowired private DataSource dataSource;
  @Autowired private GroupRepository groupRepository;
  @Autowired private TenantGroupComposer tenantGroupComposer;
  @Autowired private MarkingDefinitionComposer markingDefinitionComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private UserComposer userComposer;
  @Autowired private MarkingClearanceCacheManager clearanceCache;
  // A mock, not a spy: isFeatureEnabled is @Cacheable, so a spy's stub goes through the cache
  @MockitoBean private PreviewFeatureService previewFeatureService;
  @PersistenceContext private EntityManager entityManager;

  private JdbcTemplate jdbc;
  private String tenantId;
  private String callerId;
  private User launcher;
  private Group callerGroup;
  private Group launcherGroup;
  private MarkingDefinition tlpGreen;
  private MarkingDefinition tlpRed;

  @BeforeEach
  void seed() {
    when(previewFeatureService.isFeatureEnabled(any()))
        .thenAnswer(call -> call.getArgument(0) == PreviewFeature.MARKING);
    jdbc = new JdbcTemplate(dataSource);
    tenantGroupComposer.reset();
    markingDefinitionComposer.reset();
    injectComposer.reset();
    endpointComposer.reset();
    userComposer.reset();

    tenantId = Tenant.DEFAULT_TENANT_UUID;
    User caller = testUserHolder.get();
    callerId = caller.getId();
    tenantRepository.addUserToTenant(callerId, tenantId);
    tenantMembershipCacheManager.evict(callerId, tenantId);

    launcher =
        userComposer
            .forUser(
                UserFixture.getUser(
                    "Launcher", "Clearance", "launcher-" + uniqueDefinition() + "@openaev.test"))
            .persist()
            .get();
    tenantRepository.addUserToTenant(launcher.getId(), tenantId);
    tenantMembershipCacheManager.evict(launcher.getId(), tenantId);

    tlpGreen = marking(60);
    tlpRed = marking(70);
    callerGroup = groupOf(caller, "hostname-match-caller-");
    launcherGroup = groupOf(launcher, "hostname-match-launcher-");
    // The grants are raw JDBC: the groups must be in the database, not just the persistence context
    entityManager.flush();
    grant(callerGroup, tlpGreen, callerId);
    grant(launcherGroup, tlpGreen, launcher.getId());
    grant(launcherGroup, tlpRed, launcher.getId());
  }

  @Test
  @DisplayName("given an asset only the launcher can see, should not answer it to the caller")
  void given_assetAboveTheCallersClearance_should_notMatch() throws Exception {
    // -- PREPARE --
    Endpoint red = endpoint(tlpRed);
    Endpoint green = endpoint(tlpGreen);
    Inject inject = injectLaunchedByTheLauncher();

    // -- EXECUTE --
    String response = match(inject, List.of(red.getHostname(), green.getHostname()));

    // -- ASSERT --
    List<String> assetIds = JsonPath.read(response, "$[*].asset_id");
    assertThat(assetIds)
        .as("caller (GREEN) and launcher (RED): only the GREEN asset both can see")
        .containsExactly(green.getId());
  }

  @Test
  @DisplayName("given an asset only the caller can see, should not answer it for the launcher")
  void given_assetAboveTheLaunchersClearance_should_notMatch() throws Exception {
    // -- PREPARE --
    // The opposite of the case above: the caller is cleared RED, the launcher GREEN only
    grant(callerGroup, tlpRed, callerId);
    revoke(launcherGroup, tlpRed, launcher.getId());
    Endpoint red = endpoint(tlpRed);
    Endpoint green = endpoint(tlpGreen);
    Inject inject = injectLaunchedByTheLauncher();

    // -- EXECUTE --
    String response = match(inject, List.of(red.getHostname(), green.getHostname()));

    // -- ASSERT --
    List<String> assetIds = JsonPath.read(response, "$[*].asset_id");
    assertThat(assetIds)
        .as("caller (RED) and launcher (GREEN): only the GREEN asset both can see")
        .containsExactly(green.getId());
  }

  @Test
  @WithMockUser(withCapabilities = {Capability.MANAGE_ASSESSMENT})
  @DisplayName("given WRITE on the inject and no asset search right, should refuse the match")
  void given_noAssetSearchRight_should_refuse() throws Exception {
    // -- PREPARE --
    Endpoint green = endpoint(tlpGreen);
    Inject inject = injectLaunchedByTheLauncher();

    // -- EXECUTE / ASSERT --
    perform(inject, List.of(green.getHostname())).andExpect(status().isForbidden());
  }

  // -- Helpers --

  private String match(Inject inject, List<String> hostnames) throws Exception {
    return perform(inject, hostnames)
        .andExpect(status().is2xxSuccessful())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  private ResultActions perform(Inject inject, List<String> hostnames) throws Exception {
    InjectHostnameMatchInput input = new InjectHostnameMatchInput();
    input.setHostnames(hostnames);
    return mvc.perform(
        post(INJECT_URI + "/" + inject.getId() + "/assets/hostname-match")
            .content(asJsonString(input))
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.APPLICATION_JSON)
            .with(csrf()));
  }

  /** An atomic testing of the tenant, launched by the launcher (no simulation). */
  private Inject injectLaunchedByTheLauncher() {
    Inject inject = InjectFixture.getDefaultInject();
    inject.setLaunchedBy(launcher);
    Inject persisted =
        injectComposer.forInject(inject).withTenant(new Tenant(tenantId)).persist().get();
    entityManager.flush();
    entityManager.clear();
    return persisted;
  }

  /** An endpoint of the tenant with a unique lower-case host name, carrying one marking. */
  private Endpoint endpoint(MarkingDefinition marking) {
    Endpoint endpoint = EndpointFixture.createEndpoint("hostname-match-" + uniqueDefinition());
    // RFC 1034 label: uniqueDefinition() carries a colon, a random UUID does not
    endpoint.setHostname(("host-" + UUID.randomUUID() + ".test").toLowerCase(Locale.ROOT));
    Endpoint persisted =
        endpointComposer.forEndpoint(endpoint).withTenant(new Tenant(tenantId)).persist().get();
    // Flush before the raw-JDBC marking: the row must exist in the database for the UPDATE
    entityManager.flush();
    jdbc.update(
        "UPDATE assets SET marking_ids = ? WHERE asset_id = ?",
        (Object) new String[] {marking.getId()},
        persisted.getId());
    return persisted;
  }

  private Group groupOf(User user, String prefix) {
    Group group =
        tenantGroupComposer
            .forGroup(TenantGroupFixture.getGroup(prefix + uniqueDefinition()))
            .persist()
            .get();
    group.setUsers(new ArrayList<>(List.of(user)));
    return groupRepository.save(group);
  }

  /** Grants a marking to a group, and drops the cached clearance of its user. */
  private void grant(Group group, MarkingDefinition marking, String userId) {
    jdbc.update(
        "INSERT INTO groups_markings (group_id, marking_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
        group.getId(),
        marking.getId());
    clearanceCache.evictForUser(userId);
  }

  /** Takes a marking back from a group, and drops the cached clearance of its user. */
  private void revoke(Group group, MarkingDefinition marking, String userId) {
    jdbc.update(
        "DELETE FROM groups_markings WHERE group_id = ? AND marking_id = ?",
        group.getId(),
        marking.getId());
    clearanceCache.evictForUser(userId);
  }

  private MarkingDefinition marking(int order) {
    return markingDefinitionComposer
        .forMarkingDefinition(
            createMarkingDefinition(
                MarkingDefinition.TYPE_TLP, uniqueDefinition(), order, "#c62828"))
        .withTenantId(tenantId)
        .persist()
        .get();
  }
}
