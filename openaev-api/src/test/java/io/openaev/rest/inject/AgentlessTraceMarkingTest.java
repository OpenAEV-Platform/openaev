package io.openaev.rest.inject;

import static io.openaev.rest.inject.InjectApi.INJECT_URI;
import static io.openaev.utils.fixtures.MarkingDefinitionFixture.createMarkingDefinition;
import static io.openaev.utils.fixtures.MarkingDefinitionFixture.uniqueDefinition;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.config.cache.MarkingClearanceCacheManager;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.ExecutionTrace;
import io.openaev.database.model.ExecutionTraceAction;
import io.openaev.database.model.Group;
import io.openaev.database.model.Inject;
import io.openaev.database.model.MarkingDefinition;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.GroupRepository;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.PreviewFeatureService;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.InjectStatusFixture;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.InjectorFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.ExecutionTraceComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.InjectStatusComposer;
import io.openaev.utils.fixtures.composers.InjectorContractComposer;
import io.openaev.utils.fixtures.composers.MarkingDefinitionComposer;
import io.openaev.utils.fixtures.composers.TenantGroupComposer;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.ArrayList;
import java.util.List;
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
import org.springframework.transaction.annotation.Transactional;

/**
 * Traces with no agent (agentless scans such as Nuclei) follow the assets they name: a TLP:GREEN
 * reader never gets the trace of a TLP:RED asset, by target nor in the inject's execution log.
 */
@Transactional
@TestPropertySource(properties = "openaev.marking.active-tables=assets")
@WithMockUser(withCapabilities = {Capability.ACCESS_ASSESSMENT})
@DisplayName("Agentless traces follow the markings of the assets they name")
class AgentlessTraceMarkingTest extends IntegrationTest {

  private static final String TRACES_URI = INJECT_URI + "/execution-traces";
  private static final String ALL_TRACES_URI = INJECT_URI + "/status-all-traces";

  @Autowired private MockMvc mvc;
  @Autowired private DataSource dataSource;
  @Autowired private GroupRepository groupRepository;
  @Autowired private TenantGroupComposer tenantGroupComposer;
  @Autowired private MarkingDefinitionComposer markingDefinitionComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private InjectStatusComposer injectStatusComposer;
  @Autowired private ExecutionTraceComposer executionTraceComposer;
  @Autowired private MarkingClearanceCacheManager clearanceCache;
  @MockitoBean private PreviewFeatureService previewFeatureService;
  @PersistenceContext private EntityManager entityManager;

  private JdbcTemplate jdbc;
  private String userId;
  private Group group;
  private MarkingDefinition tlpGreen;
  private MarkingDefinition tlpRed;
  private Endpoint green;
  private Endpoint red;
  private String teamId;
  private Inject inject;

  @BeforeEach
  void seed() {
    when(previewFeatureService.isFeatureEnabled(any()))
        .thenAnswer(call -> call.getArgument(0) == PreviewFeature.MARKING);
    jdbc = new JdbcTemplate(dataSource);
    tenantGroupComposer.reset();
    markingDefinitionComposer.reset();
    injectComposer.reset();
    injectorContractComposer.reset();
    endpointComposer.reset();
    injectStatusComposer.reset();
    executionTraceComposer.reset();

    String tenantId = Tenant.DEFAULT_TENANT_UUID;
    User user = testUserHolder.get();
    userId = user.getId();
    tenantRepository.addUserToTenant(userId, tenantId);
    tenantMembershipCacheManager.evict(userId, tenantId);

    tlpGreen = marking(tenantId, 60);
    tlpRed = marking(tenantId, 70);
    group =
        tenantGroupComposer
            .forGroup(TenantGroupFixture.getGroup("agentless-traces-" + uniqueDefinition()))
            .persist()
            .get();
    group.setUsers(new ArrayList<>(List.of(user)));
    groupRepository.save(group);

    green = endpoint();
    red = endpoint();
    // A team id matches no asset: its trace is never hidden.
    teamId = UUID.randomUUID().toString();
    inject =
        injectWithTraces(
            agentlessTrace(green.getId()), agentlessTrace(red.getId()), agentlessTrace(teamId));

    mark(green, tlpGreen);
    mark(red, tlpRed);
    entityManager.clear();
  }

  @Test
  @DisplayName("given a GREEN reader, should return no trace for the RED asset")
  void given_greenReader_should_hideTheRedAssetTraces() throws Exception {
    // -- ARRANGE --
    grant(tlpGreen);

    // -- ACT --
    List<String> redTraces = tracesOf(red.getId());
    List<String> greenTraces = tracesOf(green.getId());

    // -- ASSERT --
    assertThat(redTraces).isEmpty();
    assertThat(greenTraces).containsExactly(green.getId());
  }

  @Test
  @DisplayName("given a GREEN reader, should leave the RED asset out of the execution log only")
  void given_greenReader_should_hideTheRedTraceFromTheLog() throws Exception {
    // -- ARRANGE --
    grant(tlpGreen);

    // -- ACT --
    List<String> log = log();

    // -- ASSERT --
    assertThat(log).containsExactlyInAnyOrder(green.getId(), teamId);
  }

  @Test
  @DisplayName("given a RED reader, should return every trace")
  void given_redReader_should_showEveryTrace() throws Exception {
    // -- ARRANGE --
    grant(tlpGreen);
    grant(tlpRed);

    // -- ACT --
    List<String> redTraces = tracesOf(red.getId());
    List<String> log = log();

    // -- ASSERT --
    assertThat(redTraces).containsExactly(red.getId());
    assertThat(log).containsExactlyInAnyOrder(green.getId(), red.getId(), teamId);
  }

  // -- HELPERS --

  /** The messages of the traces of an asset: each trace's message is the id it names. */
  private List<String> tracesOf(String assetId) throws Exception {
    String response =
        getJson(
            TRACES_URI
                + "?injectId="
                + inject.getId()
                + "&targetId="
                + assetId
                + "&targetType=ASSETS");
    return JsonPath.read(response, "$[*].execution_message");
  }

  private List<String> log() throws Exception {
    String response = getJson(ALL_TRACES_URI + "?injectId=" + inject.getId());
    return JsonPath.read(response, "$.status_main_traces[*].execution_message");
  }

  private Inject injectWithTraces(ExecutionTrace... traces) {
    InjectStatusComposer.Composer statusComposer =
        injectStatusComposer.forInjectStatus(InjectStatusFixture.createSuccessStatus());
    for (ExecutionTrace trace : traces) {
      statusComposer.withExecutionTrace(executionTraceComposer.forExecutionTrace(trace));
    }
    Inject persisted =
        injectComposer
            .forInject(InjectFixture.getDefaultInject())
            .withInjectorContract(
                injectorContractComposer
                    .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
                    .withInjector(InjectorFixture.createDefaultPayloadInjector()))
            .withInjectStatus(statusComposer)
            .persist()
            .get();
    // The markings are raw JDBC: the rows must be in the database first.
    entityManager.flush();
    return persisted;
  }

  private static ExecutionTrace agentlessTrace(String namedId) {
    return ExecutionTrace.getNewSuccessTrace(
        namedId, ExecutionTraceAction.COMPLETE, List.of(namedId));
  }

  private Endpoint endpoint() {
    return endpointComposer
        .forEndpoint(EndpointFixture.createEndpoint("agentless-" + uniqueDefinition()))
        .persist()
        .get();
  }

  private String getJson(String uri) throws Exception {
    return mvc.perform(get(uri).accept(MediaType.APPLICATION_JSON))
        .andExpect(status().is2xxSuccessful())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  private void grant(MarkingDefinition marking) {
    jdbc.update(
        "INSERT INTO groups_markings (group_id, marking_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
        group.getId(),
        marking.getId());
    clearanceCache.evictForUser(userId);
  }

  private void mark(Endpoint endpoint, MarkingDefinition marking) {
    jdbc.update(
        "UPDATE assets SET marking_ids = ? WHERE asset_id = ?",
        (Object) new String[] {marking.getId()},
        endpoint.getId());
  }

  private MarkingDefinition marking(String tenantId, int order) {
    return markingDefinitionComposer
        .forMarkingDefinition(
            createMarkingDefinition(
                MarkingDefinition.TYPE_TLP, uniqueDefinition(), order, "#c62828"))
        .withTenantId(tenantId)
        .persist()
        .get();
  }
}
