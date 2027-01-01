package io.openaev.service.stream;

import static io.openaev.database.audit.ModelBaseListener.DATA_DELETE;
import static io.openaev.database.audit.ModelBaseListener.DATA_PERSIST;
import static io.openaev.database.audit.ModelBaseListener.DATA_UPDATE;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.api.users.dto.UserMapper;
import io.openaev.architecture.JsonReferenceFiles;
import io.openaev.config.MarkedTable;
import io.openaev.config.MarkedTables;
import io.openaev.config.MarkingDerivedTables;
import io.openaev.config.OpenAEVPrincipal;
import io.openaev.context.MarkingCtx;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TransactionTenantScope;
import io.openaev.context.TxCtx;
import io.openaev.database.audit.BaseEvent;
import io.openaev.database.model.Agent;
import io.openaev.database.model.Base;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.ExecutionTrace;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectStatus;
import io.openaev.database.model.Organization;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.helper.ObjectMapperHelper;
import io.openaev.service.PermissionService;
import io.openaev.service.StreamPermits;
import io.openaev.service.StreamService;
import io.openaev.service.UserService;
import io.openaev.service.attackpath.AttackPathAccessControl;
import io.openaev.utils.fixtures.AgentFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import java.lang.reflect.Constructor;
import java.lang.reflect.RecordComponent;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import reactor.core.publisher.FluxSink;

/**
 * Pins the data of the events the stream sends, marking filter included: what a reader receives.
 */
@DisplayName("Stream events keep their reference JSON")
class StreamEventReferenceTest {

  private static final String TENANT_ID = "tenant-id";
  private static final String SESSION_ID = "session-id";
  // Fixed, with a fraction: a clock read on a whole second would drop it and change the reference
  private static final Instant FIXED_INSTANT = Instant.parse("2026-01-02T03:04:05.123456Z");
  private static final MarkingCtx AMBER =
      MarkingCtx.forMarkings(List.of("tlp-clear", "tlp-green", "tlp-amber"));

  // The factory AppConfig's ObjectMapper bean is built from, so the references pin the bean's
  // output
  private final ObjectMapper mapper = ObjectMapperHelper.openAEVJsonMapper();
  private final PermissionService permissionService = mock(PermissionService.class);
  private final UserService userService = mock(UserService.class);
  private final StreamClearanceService clearanceService = mock(StreamClearanceService.class);
  private final TenantScopedTransaction transaction = mock(TenantScopedTransaction.class);
  private final EntityManager entityManager = mock(EntityManager.class);
  private final User reader = mock(User.class);

  @SuppressWarnings("unchecked")
  private final FluxSink<Object> sink = mock(FluxSink.class);

  /** The rows the reads find: the markings of each asset, the asset of each agent. */
  private final Map<String, String[]> assetMarkings = new HashMap<>();

  private final Map<String, String> agentAssets = new HashMap<>();

  private StreamService streamService;

  // Request attributes an earlier test left on the thread would change the tenant of the events
  private RequestAttributes previousRequestAttributes;

  @AfterEach
  void restoreRequestAttributes() {
    RequestContextHolder.setRequestAttributes(previousRequestAttributes);
  }

  @BeforeEach
  @SuppressWarnings("unchecked")
  void setUp() throws Exception {
    previousRequestAttributes = RequestContextHolder.getRequestAttributes();
    RequestContextHolder.resetRequestAttributes();
    StreamMarkingRules rules =
        new StreamMarkingRules(
            new MarkedTables(Map.of("assets", new MarkedTable("assets")))
                .withDerived(MarkingDerivedTables.ALL),
            entities(),
            mapper);
    StreamVisibilityService visibilityService =
        new StreamVisibilityService(rules, transaction, clearanceService, mapper);
    ReflectionTestUtils.setField(visibilityService, "entityManager", entityManager);
    when(transaction.execute(any(TxCtx.class), any(Supplier.class)))
        .thenAnswer(invocation -> ((Supplier<?>) invocation.getArgument(1)).get());
    when(entityManager.createQuery(anyString(), any(Class.class)))
        .thenAnswer(invocation -> query(invocation.getArgument(0)));
    assetMarkings.put("asset-green", new String[] {"tlp-green"});
    assetMarkings.put("asset-red", new String[] {"tlp-red"});
    agentAssets.put("agent-on-red", "asset-red");

    streamService =
        new StreamService(
            permissionService,
            userService,
            mock(AttackPathAccessControl.class),
            clearanceService,
            visibilityService,
            mapper,
            mock(StreamPermits.class),
            StreamService.DEFAULT_BUFFER_SIZE);
    // The reader may read everything: what it receives is then the mapper's and the markings'
    when(permissionService.rightsIn(any(), any()))
        .thenAnswer(invocation -> invocation.getArgument(0));
    when(permissionService.hasPermission(any(), any(), any(), any(), any())).thenReturn(true);
    when(permissionService.hasPermissionInTenant(any(), any(), any(), any(), any()))
        .thenReturn(true);
    // Marking filtering on, as on a platform that uses markings; the reader sees everything
    // unless a test lowers its clearance
    when(clearanceService.isFiltering()).thenReturn(true);
    when(clearanceService.clearanceFor(any(), any())).thenReturn(MarkingCtx.all());
    OpenAEVPrincipal principal = mock(OpenAEVPrincipal.class);
    when(principal.getId()).thenReturn("reader-id");
    when(userService.userWithRoles("reader-id")).thenReturn(reader);
    registerConsumer(principal);
  }

  @Nested
  @DisplayName("Events of a tenant")
  class Events {

    @Test
    @Tag("rfc_oaev_0002_tst_018")
    @DisplayName("given a created scenario, the event data matches the reference")
    void given_a_created_scenario_should_send_the_reference_data() throws Exception {
      // Act
      streamService.listenDatabaseUpdate(eventWrittenIn(DATA_PERSIST, scenario()));

      // Assert
      assertSentReference("stream/scenario-create.json");
    }

    @Test
    @Tag("rfc_oaev_0002_tst_018")
    @DisplayName("given an updated scenario, the event data matches the reference")
    void given_an_updated_scenario_should_send_the_reference_data() throws Exception {
      // Act
      streamService.listenDatabaseUpdate(eventWrittenIn(DATA_UPDATE, scenario()));

      // Assert
      assertSentReference("stream/scenario-update.json");
    }

    @Test
    @Tag("rfc_oaev_0002_tst_018")
    @DisplayName("given a deleted scenario, the event data matches the reference")
    void given_a_deleted_scenario_should_send_the_reference_data() throws Exception {
      // Act
      streamService.listenDatabaseUpdate(eventWrittenIn(DATA_DELETE, scenario()));

      // Assert
      assertSentReference("stream/scenario-delete.json");
    }

    @Test
    @Tag("rfc_oaev_0002_tst_018")
    @DisplayName("given an updated user, the event data matches the reference")
    void given_an_updated_user_should_send_the_reference_data() throws Exception {
      // Arrange
      User player = new User();
      player.setId("player-id");
      player.setEmail("player@filigran.io");
      player.setFirstname("Reference");
      player.setLastname("Player");
      player.setCreatedAt(FIXED_INSTANT);
      player.setUpdatedAt(FIXED_INSTANT);
      Organization organization = new Organization();
      organization.setId("organization-id");
      organization.setName("reference-organization");
      organization.setTenant(tenant());
      player.setOrganizationForTenant(TENANT_ID, organization);
      when(permissionService.rightsIn(eq(player), any()))
          .thenAnswer(
              invocation ->
                  UserMapper.withRightsIn(player, invocation.getArgument(1, String.class)));

      // Act
      streamService.listenDatabaseUpdate(eventWrittenIn(DATA_UPDATE, player));

      // Assert
      assertSentReference("stream/user-update.json");
    }

    @Test
    @Tag("rfc_oaev_0002_tst_018")
    @DisplayName("given an inject on a red asset, a reader without red receives it filtered")
    void given_an_inject_on_a_marked_asset_should_send_the_filtered_reference_data()
        throws Exception {
      // Arrange
      when(clearanceService.clearanceFor(eq(reader), any())).thenReturn(AMBER);
      Endpoint red = endpoint("asset-red", "tlp-red");
      ExecutionTrace agentTrace = new ExecutionTrace();
      agentTrace.setId("trace-of-agent");
      agentTrace.setAgent(agentOn("agent-on-red", red));
      ExecutionTrace globalTrace = new ExecutionTrace();
      globalTrace.setId("trace-global");
      for (ExecutionTrace trace : List.of(agentTrace, globalTrace)) {
        trace.setCreationDate(FIXED_INSTANT);
        trace.setUpdateDate(FIXED_INSTANT);
      }
      InjectStatus status = new InjectStatus();
      status.setId("status-id");
      status.setTraces(List.of(globalTrace, agentTrace));
      Inject inject = InjectFixture.getDefaultInject();
      inject.setId("inject-id");
      inject.setTitle("reference-inject");
      inject.setCreatedAt(FIXED_INSTANT);
      inject.setUpdatedAt(FIXED_INSTANT);
      inject.setTenant(tenant());
      inject.setAssets(List.of(endpoint("asset-green", "tlp-green"), red));
      inject.setStatus(status);

      // Act
      streamService.listenDatabaseUpdate(eventWrittenIn(DATA_UPDATE, inject));

      // Assert
      assertSentReference("stream/inject-update-filtered.json");
    }
  }

  private void assertSentReference(String path) throws Exception {
    @SuppressWarnings("rawtypes")
    ArgumentCaptor<ServerSentEvent> captor = ArgumentCaptor.forClass(ServerSentEvent.class);
    verify(sink).next(captor.capture());
    String data = mapper.writeValueAsString(captor.getValue().data());
    JsonReferenceFiles.assertSameOutboundJson(path, data);
  }

  private static Tenant tenant() {
    Tenant tenant = new Tenant();
    tenant.setId(TENANT_ID);
    return tenant;
  }

  private static Scenario scenario() {
    Scenario scenario = ScenarioFixture.getScenario();
    scenario.setId("scenario-id");
    scenario.setName("reference-scenario");
    scenario.setCreatedAt(FIXED_INSTANT);
    scenario.setUpdatedAt(FIXED_INSTANT);
    scenario.setTenant(tenant());
    return scenario;
  }

  private static Endpoint endpoint(String id, String... markingIds) {
    Endpoint endpoint = new Endpoint();
    endpoint.setId(id);
    endpoint.setName(id);
    endpoint.setTenant(tenant());
    endpoint.setMarkingIds(markingIds);
    return endpoint;
  }

  private static Agent agentOn(String id, Endpoint asset) {
    Agent agent = AgentFixture.createDefaultAgentService();
    agent.setId(id);
    agent.setAsset(asset);
    return agent;
  }

  /** The event of a write whose transaction scope pins the tenant, as a request writes it. */
  private BaseEvent eventWrittenIn(String type, Base row) {
    TransactionSynchronizationManager.initSynchronization();
    TransactionSynchronizationManager.setActualTransactionActive(true);
    try {
      TransactionTenantScope.write(mock(EntityManager.class, RETURNS_DEEP_STUBS), TENANT_ID);
      return new BaseEvent(type, row, mapper);
    } finally {
      TransactionSynchronizationManager.getSynchronizations()
          .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
      TransactionSynchronizationManager.clear();
    }
  }

  /** A consumer of the tenant's stream, as the stream endpoint registers it. */
  @SuppressWarnings("unchecked")
  private void registerConsumer(OpenAEVPrincipal principal) throws Exception {
    Class<?> consumerClass = Class.forName("io.openaev.service.StreamService$StreamConsumer");
    RecordComponent[] components = consumerClass.getRecordComponents();
    Constructor<?> constructor =
        consumerClass.getDeclaredConstructor(
            components[0].getType(), components[1].getType(), components[2].getType());
    constructor.setAccessible(true);
    Map<String, Object> consumers =
        (Map<String, Object>) ReflectionTestUtils.getField(streamService, "consumers");
    consumers.put(SESSION_ID, constructor.newInstance(principal, TENANT_ID, sink));
  }

  @SuppressWarnings("unchecked")
  private TypedQuery<Object[]> query(String jpql) {
    TypedQuery<Object[]> query = mock(TypedQuery.class);
    Map<String, Collection<String>> ids = new HashMap<>();
    when(query.setParameter(any(String.class), any()))
        .thenAnswer(
            invocation -> {
              ids.put(invocation.getArgument(0), invocation.getArgument(1));
              return query;
            });
    Matcher entity = Pattern.compile("from (\\w+) e").matcher(jpql);
    entity.find();
    when(query.getResultList())
        .thenAnswer(
            invocation -> {
              List<Object[]> rows = new ArrayList<>();
              for (String id : ids.get("ids")) {
                if ("Asset".equals(entity.group(1)) && assetMarkings.containsKey(id)) {
                  rows.add(new Object[] {id, assetMarkings.get(id)});
                } else if ("Agent".equals(entity.group(1)) && agentAssets.containsKey(id)) {
                  rows.add(new Object[] {id, agentAssets.get(id)});
                }
              }
              return rows;
            });
    return query;
  }

  private static List<Class<?>> entities() {
    ClassPathScanningCandidateComponentProvider scanner =
        new ClassPathScanningCandidateComponentProvider(false);
    scanner.addIncludeFilter(new AnnotationTypeFilter(Entity.class));
    return scanner.findCandidateComponents("io.openaev.database.model").stream()
        .<Class<?>>map(
            definition -> {
              try {
                return Class.forName(definition.getBeanClassName());
              } catch (ClassNotFoundException e) {
                throw new IllegalStateException(e);
              }
            })
        .toList();
  }
}
