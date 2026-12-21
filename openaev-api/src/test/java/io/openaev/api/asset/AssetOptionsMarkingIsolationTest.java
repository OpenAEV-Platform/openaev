package io.openaev.api.asset;

import static io.openaev.api.asset.AssetOptionsApi.ASSET_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static io.openaev.utils.fixtures.MarkingDefinitionFixture.createMarkingDefinition;
import static io.openaev.utils.fixtures.MarkingDefinitionFixture.uniqueDefinition;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.config.cache.MarkingClearanceCacheManager;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Group;
import io.openaev.database.model.MarkingDefinition;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.GroupRepository;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.MarkingDefinitionComposer;
import io.openaev.utils.fixtures.composers.TenantGroupComposer;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * A dashboard widget filter can hold the id of an asset the reader may not see. The frontend
 * resolves the label of that id through {@code POST /api/assets/options}: with {@code assets}
 * marking-active, a reader cleared {@code TLP:GREEN} must get no option for a {@code TLP:RED} id.
 *
 * <p>Seeding is raw JDBC, as in {@link AssetLinkMarkingIsolationTest}: the marking guard would
 * refuse an ORM write of a {@code TLP:RED} row by a caller who does not hold it.
 */
@Transactional
@TestPropertySource(
    properties = {"openaev.marking.active-tables=assets", "openaev.enabled-dev-features=MARKING"})
@WithMockUser(withCapabilities = {Capability.ACCESS_ASSETS})
@DisplayName("asset options under markings")
class AssetOptionsMarkingIsolationTest extends IntegrationTest {

  @Autowired private MockMvc mvc;
  @Autowired private DataSource dataSource;
  @Autowired private GroupRepository groupRepository;
  @Autowired private TenantGroupComposer tenantGroupComposer;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private MarkingDefinitionComposer markingDefinitionComposer;
  @Autowired private MarkingClearanceCacheManager clearanceCache;
  @PersistenceContext private EntityManager entityManager;

  private JdbcTemplate jdbc;
  private Endpoint green;
  private Endpoint red;

  @BeforeEach
  void seed() {
    jdbc = new JdbcTemplate(dataSource);
    tenantGroupComposer.reset();
    endpointComposer.reset();
    markingDefinitionComposer.reset();

    String tenantId = Tenant.DEFAULT_TENANT_UUID;
    User user = testUserHolder.get();
    tenantRepository.addUserToTenant(user.getId(), tenantId);
    tenantMembershipCacheManager.evict(user.getId(), tenantId);

    // Orders above the seeded 10..50 band so a fixture never ties with a default.
    MarkingDefinition tlpGreen = marking(60, tenantId);
    MarkingDefinition tlpRed = marking(70, tenantId);

    green = endpoint("green");
    red = endpoint("red");

    Group group =
        tenantGroupComposer
            .forGroup(TenantGroupFixture.getGroup("options-marking-" + uniqueDefinition()))
            .persist()
            .get();
    group.setUsers(new ArrayList<>(List.of(user)));
    groupRepository.save(group);

    entityManager.flush();

    mark(green, tlpGreen);
    mark(red, tlpRed);
    jdbc.update(
        "INSERT INTO groups_markings (group_id, marking_id) VALUES (?, ?)",
        group.getId(),
        tlpGreen.getId());
    clearanceCache.evictForUser(user.getId());
    entityManager.clear();
  }

  @Test
  @DisplayName("given a GREEN and a RED asset id, should resolve the GREEN one only")
  void given_greenAndRedIds_should_resolveGreenOnly() throws Exception {
    // -- ACT --
    String response =
        mvc.perform(
                post(ASSET_URI + "/options")
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .content(asJsonString(List.of(green.getId(), red.getId()))))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // -- ASSERT --
    // The GREEN option proves the list is not simply empty.
    List<String> ids = JsonPath.read(response, "$[*].id");
    assertThat(ids).containsExactly(green.getId());
  }

  // -- HELPERS --

  /** Out-of-band write: see the class javadoc for why this is not an ORM save. */
  private void mark(Endpoint endpoint, MarkingDefinition marking) {
    jdbc.update(
        "UPDATE assets SET marking_ids = ? WHERE asset_id = ?",
        (Object) new String[] {marking.getId()},
        endpoint.getId());
  }

  private MarkingDefinition marking(int order, String tenantId) {
    return markingDefinitionComposer
        .forMarkingDefinition(
            createMarkingDefinition(
                MarkingDefinition.TYPE_TLP, uniqueDefinition(), order, "#c62828"))
        .withTenantId(tenantId)
        .persist()
        .get();
  }

  private Endpoint endpoint(String name) {
    return endpointComposer
        .forEndpoint(EndpointFixture.createEndpoint("options-marking-" + name))
        .persist()
        .get();
  }
}
