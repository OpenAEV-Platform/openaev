package io.openaev.rest.stream;

import static io.openaev.database.audit.ModelBaseListener.DATA_DELETE;
import static io.openaev.database.audit.ModelBaseListener.DATA_PERSIST;
import static io.openaev.database.audit.ModelBaseListener.DATA_UPDATE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.api.users.dto.UserMapper;
import io.openaev.config.OpenAEVPrincipal;
import io.openaev.context.MarkingCtx;
import io.openaev.context.TransactionTenantScope;
import io.openaev.context.TxCtx;
import io.openaev.database.audit.BaseEvent;
import io.openaev.database.model.*;
import io.openaev.helper.ObjectMapperHelper;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.service.PermissionService;
import io.openaev.service.StreamPermits;
import io.openaev.service.StreamService;
import io.openaev.service.UserService;
import io.openaev.service.attackpath.AttackPathAccessControl;
import io.openaev.service.attackpath.ingestion.AttackPathVersionEvent;
import io.openaev.service.stream.StreamClearanceService;
import io.openaev.service.stream.StreamVisibility;
import io.openaev.service.stream.StreamVisibilityService;
import io.openaev.service.utils.BulkOperationMonitor.BulkOperation;
import io.openaev.service.utils.BulkOperationMonitor.BulkOperationEvent;
import io.openaev.service.utils.BulkOperationMonitor.BulkOperationStatus;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import jakarta.persistence.EntityManager;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import reactor.core.publisher.FluxSink;

@MockitoSettings(strictness = Strictness.LENIENT) // class-wide
@ExtendWith(MockitoExtension.class)
public class StreamServiceTest {

  private static final String RESOURCE_ID = "id";
  private static final String USER_ID = "userid";
  private static final String SESSION_ID = "sessionid";
  private static final String TENANT_ID = "tenant-a";
  private static final String OTHER_TENANT_ID = "tenant-b";
  private static final String OTHER_USER_ID = "other-user";
  private static final String OTHER_SESSION_ID = "other-session";

  @Mock private User mockUser;

  @Mock private FluxSink<Object> mockSink;

  @Mock private PermissionService permissionService;

  @Mock private UserService userService;

  @Mock private ObjectMapper mapper;

  @Mock private AttackPathAccessControl attackPathAccessControl;

  @Mock private StreamClearanceService streamClearanceService;

  @Mock private StreamVisibilityService streamVisibilityService;

  @Mock private StreamPermits streamPermits;

  private StreamService streamService;

  @BeforeEach
  public void setup() throws Exception {
    streamService =
        new StreamService(
            permissionService,
            userService,
            attackPathAccessControl,
            streamClearanceService,
            streamVisibilityService,
            mapper,
            streamPermits,
            StreamService.DEFAULT_BUFFER_SIZE);
    // The consumer's rights are read in its tenant: the view of the user is the user itself here.
    when(permissionService.rightsIn(any(), any()))
        .thenAnswer(invocation -> invocation.getArgument(0));
    // Marking filtering is opt-in per test: by default every reader sees everything.
    when(streamClearanceService.clearanceFor(any(), any())).thenReturn(MarkingCtx.all());
    when(streamVisibilityService.visibilityOrUnresolved(any(), any()))
        .thenReturn(StreamVisibility.UNFILTERED);

    // mock consumer
    OpenAEVPrincipal mockPrincipal = mock(OpenAEVPrincipal.class);
    when(mockPrincipal.getId()).thenReturn(USER_ID);
    when(userService.userWithRoles(USER_ID)).thenReturn(mockUser);

    // mock objectmapper using reflection
    Field mapperField = StreamService.class.getDeclaredField("mapper");
    mapperField.setAccessible(true);
    mapperField.set(streamService, mapper);

    // inject into consumers using reflection
    Field consumersField = StreamService.class.getDeclaredField("consumers");
    consumersField.setAccessible(true);
    @SuppressWarnings("unchecked")
    Map<String, Object> consumers = (Map<String, Object>) consumersField.get(streamService);
    consumers.put(SESSION_ID, buildStreamConsumer(mockPrincipal, null, mockSink));
  }

  private static Object buildStreamConsumer(
      OpenAEVPrincipal principal, String tenantId, FluxSink<Object> sink) throws Exception {
    Class<?> streamConsumerClass = Class.forName("io.openaev.service.StreamService$StreamConsumer");
    RecordComponent[] components = streamConsumerClass.getRecordComponents();
    Class<?>[] parameterTypes =
        new Class<?>[] {
          components[0].getType(), components[1].getType(), components[2].getType(),
        };
    Constructor<?> constructor = streamConsumerClass.getDeclaredConstructor(parameterTypes);
    constructor.setAccessible(true);
    return constructor.newInstance(principal, tenantId, sink);
  }

  private boolean invokeIsVisibleForTenant(BaseEvent event, String tenantId) throws Exception {
    Method method =
        StreamService.class.getDeclaredMethod("isVisibleForTenant", BaseEvent.class, String.class);
    method.setAccessible(true);
    return (boolean) method.invoke(streamService, event, tenantId);
  }

  private static Tenant tenant(String id) {
    Tenant tenant = new Tenant();
    tenant.setId(id);
    return tenant;
  }

  private ObjectMapper useRealMapper() {
    ObjectMapper jsonMapper = ObjectMapperHelper.openAEVJsonMapper();
    ReflectionTestUtils.setField(streamService, "mapper", jsonMapper);
    return jsonMapper;
  }

  private JsonNode captureWireEvent(FluxSink<Object> sink, ObjectMapper jsonMapper) {
    ArgumentCaptor<ServerSentEvent> captor = ArgumentCaptor.forClass(ServerSentEvent.class);
    verify(sink).next(captor.capture());
    assertEquals(StreamService.EVENT_TYPE_MESSAGE, captor.getValue().event());
    return jsonMapper.valueToTree(captor.getValue().data());
  }

  private void denyRead(Base resource) {
    stubRead(mockUser, resource, false);
  }

  private void stubRead(User user, Base resource, boolean allowed) {
    when(permissionService.hasPermission(
            user,
            Optional.empty(),
            resource.getPermissionResourceId(),
            resource.getPermissionResourceType(),
            Action.READ))
        .thenReturn(allowed);
  }

  private void failRead(User user, Base resource) {
    when(permissionService.hasPermission(
            user,
            Optional.empty(),
            resource.getPermissionResourceId(),
            resource.getPermissionResourceType(),
            Action.READ))
        .thenThrow(new ElementNotFoundException("Not found with id: " + RESOURCE_ID));
  }

  /** Adds a second tenant-less consumer next to the default one and returns its sink. */
  private FluxSink<Object> registerSecondConsumer(User user) throws Exception {
    OpenAEVPrincipal principal = mock(OpenAEVPrincipal.class);
    when(principal.getId()).thenReturn(OTHER_USER_ID);
    when(userService.userWithRoles(OTHER_USER_ID)).thenReturn(user);
    FluxSink<Object> sink = mock(FluxSink.class);
    @SuppressWarnings("unchecked")
    Map<String, Object> consumers =
        (Map<String, Object>) ReflectionTestUtils.getField(streamService, "consumers");
    consumers.put(OTHER_SESSION_ID, buildStreamConsumer(principal, null, sink));
    return sink;
  }

  private void assertDeniedDeletionIsMasked(Base resource, String idProperty) {
    ObjectMapper jsonMapper = useRealMapper();
    denyRead(resource);

    BaseEvent event = new BaseEvent(DATA_DELETE, resource, jsonMapper);
    JsonNode originalData = event.getInstanceData().deepCopy();
    streamService.listenDatabaseUpdate(event);

    JsonNode wire = captureWireEvent(mockSink, jsonMapper);
    ObjectNode expectedInstance = jsonMapper.createObjectNode().put(idProperty, RESOURCE_ID);
    assertEquals(DATA_DELETE, wire.path("event_type").asText());
    assertEquals(idProperty, wire.path("attribute_id").asText());
    assertEquals(expectedInstance, wire.path("instance"));
    assertEquals(originalData, event.getInstanceData());
  }

  private void assertDeniedMutationIsDropped(Base resource, String eventType) {
    ObjectMapper jsonMapper = useRealMapper();
    denyRead(resource);

    BaseEvent event = new BaseEvent(eventType, resource, jsonMapper);
    JsonNode originalData = event.getInstanceData().deepCopy();
    streamService.listenDatabaseUpdate(event);

    verify(mockSink, never()).next(any());
    assertEquals(eventType, event.getType());
    assertEquals(originalData, event.getInstanceData());
  }

  @Test
  public void test_listenDatabaseUpdate_WHEN_user_has_permission() {

    // mock PermissionService method
    when(permissionService.hasPermission(
            mockUser, Optional.empty(), RESOURCE_ID, ResourceType.SCENARIO, Action.READ))
        .thenReturn(true);

    Scenario scenario = tenantlessScenario();
    scenario.setId(RESOURCE_ID);
    BaseEvent event = new BaseEvent(DATA_UPDATE, scenario, mock(ObjectMapper.class));

    // call the method
    streamService.listenDatabaseUpdate(event);

    // capture the event and verify data
    ArgumentCaptor<ServerSentEvent> captor = ArgumentCaptor.forClass(ServerSentEvent.class);
    verify(mockSink).next(captor.capture());

    ServerSentEvent<?> serverSentEvent = captor.getValue();
    BaseEvent baseEventCaptured = (BaseEvent) serverSentEvent.data();
    assertEquals(event.getType(), baseEventCaptured.getType());
    assertTrue(baseEventCaptured.getInstance() instanceof Scenario);
    assertEquals(scenario.getId(), ((Scenario) baseEventCaptured.getInstance()).getId());
  }

  private FluxSink<Object> registerConsumerOfTenant(String sessionId, String tenantId)
      throws Exception {
    OpenAEVPrincipal principal = mock(OpenAEVPrincipal.class);
    when(principal.getId()).thenReturn(USER_ID);
    @SuppressWarnings("unchecked")
    FluxSink<Object> sink = mock(FluxSink.class);
    @SuppressWarnings("unchecked")
    Map<String, Object> consumers =
        (Map<String, Object>) ReflectionTestUtils.getField(streamService, "consumers");
    consumers.put(sessionId, buildStreamConsumer(principal, tenantId, sink));
    return sink;
  }

  @Test
  public void given_userEventOfTenantA_should_leaveOutTheOrganizationForConsumersOfTenantB()
      throws Exception {
    // Arrange
    ObjectMapper jsonMapper = useRealMapper();
    User player = new User();
    player.setId(RESOURCE_ID);
    player.setEmail("player@filigran.io");
    Organization organization = new Organization();
    organization.setId("organization-a");
    organization.setTenant(tenant(TENANT_ID));
    player.setOrganizationForTenant(TENANT_ID, organization);
    when(permissionService.hasPermissionInTenant(
            any(), eq(mockUser), any(), any(), eq(Action.READ)))
        .thenReturn(true);
    when(permissionService.rightsIn(eq(player), any()))
        .thenAnswer(
            invocation -> UserMapper.withRightsIn(player, invocation.getArgument(1, String.class)));
    BaseEvent event = eventWrittenIn(TENANT_ID, player, jsonMapper);
    FluxSink<Object> sinkOfTenantA = registerConsumerOfTenant("session-a", TENANT_ID);
    FluxSink<Object> sinkOfTenantB = registerConsumerOfTenant("session-b", OTHER_TENANT_ID);

    // Act
    streamService.listenDatabaseUpdate(event);

    // Assert
    JsonNode wireOfTenantA = captureWireEvent(sinkOfTenantA, jsonMapper);
    JsonNode wireOfTenantB = captureWireEvent(sinkOfTenantB, jsonMapper);
    assertEquals(
        "organization-a", wireOfTenantA.path("instance").path("user_organization").asText());
    assertFalse(wireOfTenantB.path("instance").has("user_organization"));
    assertEquals(RESOURCE_ID, wireOfTenantB.path("instance").path("user_id").asText());
  }

  private static Agent restrictedAgent() {
    Agent agent = new Agent();
    agent.setId(RESOURCE_ID);
    agent.setVersion("restricted-agent-version");
    return agent;
  }

  private static Endpoint restrictedEndpoint() {
    Endpoint endpoint = new Endpoint();
    endpoint.setId(RESOURCE_ID);
    endpoint.setName("restricted-endpoint");
    return endpoint;
  }

  private static PreventionInjectExpectation restrictedExpectation() {
    PreventionInjectExpectation expectation = new PreventionInjectExpectation();
    expectation.setId(RESOURCE_ID);
    return expectation;
  }

  /**
   * A scenario that belongs to no tenant, the premise of the tests that check permissions without a
   * tenant: the scenario fixture carries a tenant of its own.
   */
  private static Scenario tenantlessScenario() {
    Scenario scenario = ScenarioFixture.getScenario();
    scenario.setTenant(null);
    return scenario;
  }

  private static Scenario restrictedScenario() {
    Scenario scenario = tenantlessScenario();
    scenario.setId(RESOURCE_ID);
    return scenario;
  }

  private static Exercise simulation(String id) {
    Exercise simulation = ExerciseFixture.getExercise();
    simulation.setId(id);
    return simulation;
  }

  private static PreventionInjectExpectation simulationExpectation(String id) {
    PreventionInjectExpectation expectation = new PreventionInjectExpectation();
    expectation.setId(id);
    expectation.setExercise(simulation(SIMULATION_ID));
    return expectation;
  }

  // -- Denied events --
  //
  // A consumer that cannot read an entity receives nothing about it, deletions included: an id-only
  // tombstone would still disclose the id, schema and timing of the change.

  @ParameterizedTest
  @ValueSource(strings = {DATA_PERSIST, DATA_UPDATE, DATA_DELETE})
  public void given_agentEvent_when_userCannotRead_should_notReceiveIt(String eventType) {
    assertDeniedMutationIsDropped(restrictedAgent(), eventType);
  }

  @ParameterizedTest
  @ValueSource(strings = {DATA_PERSIST, DATA_UPDATE, DATA_DELETE})
  public void given_assetEvent_when_userCannotRead_should_notReceiveIt(String eventType) {
    Asset asset = new Asset();
    asset.setId(RESOURCE_ID);
    assertDeniedMutationIsDropped(asset, eventType);
  }

  @ParameterizedTest
  @ValueSource(strings = {DATA_PERSIST, DATA_UPDATE, DATA_DELETE})
  public void given_endpointEvent_when_userCannotRead_should_notReceiveIt(String eventType) {
    assertDeniedMutationIsDropped(restrictedEndpoint(), eventType);
  }

  @ParameterizedTest
  @ValueSource(strings = {DATA_PERSIST, DATA_UPDATE, DATA_DELETE})
  public void given_expectationEvent_when_userCannotRead_should_notReceiveIt(String eventType) {
    assertDeniedMutationIsDropped(restrictedExpectation(), eventType);
  }

  @ParameterizedTest
  @ValueSource(strings = {DATA_PERSIST, DATA_UPDATE, DATA_DELETE})
  public void given_simulationChildEvent_when_userCannotReadTheSimulation_should_notReceiveIt(
      String eventType) {
    assertDeniedMutationIsDropped(simulationExpectation(RESOURCE_ID), eventType);
  }

  @ParameterizedTest
  @ValueSource(strings = {DATA_PERSIST, DATA_UPDATE})
  public void given_scenarioMutation_when_userCannotRead_should_notReceiveIt(String eventType) {
    assertDeniedMutationIsDropped(restrictedScenario(), eventType);
  }

  @Test
  public void given_scenarioDeletion_when_userCannotRead_should_receiveAnIdOnlyTombstone() {
    // Its grants are deleted with it, so the check after commit denies everyone who read it
    // through a grant: the tombstone is what removes it from their client.
    assertDeniedDeletionIsMasked(restrictedScenario(), "scenario_id");
  }

  @Test
  public void given_simulationDeletion_when_userCannotRead_should_receiveAnIdOnlyTombstone() {
    assertDeniedDeletionIsMasked(simulation(RESOURCE_ID), "exercise_id");
  }

  // -- Parent permissions --
  //
  // Child entities are checked against the resource captured on the event, without reloading
  // them: expectations against their simulation, agents against their asset.

  @ParameterizedTest
  @ValueSource(strings = {DATA_PERSIST, DATA_UPDATE, DATA_DELETE})
  public void given_simulationExpectation_when_userCanReadTheSimulation_should_receiveIt(
      String eventType) {
    ObjectMapper jsonMapper = useRealMapper();
    when(permissionService.hasPermission(
            mockUser, Optional.empty(), SIMULATION_ID, ResourceType.SIMULATION, Action.READ))
        .thenReturn(true);

    BaseEvent event = new BaseEvent(eventType, simulationExpectation(RESOURCE_ID), jsonMapper);
    JsonNode originalData = event.getInstanceData().deepCopy();
    streamService.listenDatabaseUpdate(event);

    JsonNode wire = captureWireEvent(mockSink, jsonMapper);
    assertEquals(eventType, wire.path("event_type").asText());
    assertEquals(originalData, wire.path("instance"));
  }

  @Test
  public void given_childrenOfOneSimulation_should_resolvePermissionOnce() {
    ObjectMapper jsonMapper = useRealMapper();
    when(permissionService.hasPermission(
            mockUser, Optional.empty(), SIMULATION_ID, ResourceType.SIMULATION, Action.READ))
        .thenReturn(true);

    streamService.listenDatabaseUpdate(
        new BaseEvent(DATA_UPDATE, simulationExpectation("expectation-1"), jsonMapper));
    streamService.listenDatabaseUpdate(
        new BaseEvent(DATA_UPDATE, simulationExpectation("expectation-2"), jsonMapper));

    verify(permissionService, times(1))
        .hasPermission(
            mockUser, Optional.empty(), SIMULATION_ID, ResourceType.SIMULATION, Action.READ);
    verify(mockSink, times(2)).next(any());
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  public void given_agentEvent_should_followTheReadPermissionOfItsAsset(boolean canReadAssets) {
    ObjectMapper jsonMapper = useRealMapper();
    Endpoint endpoint = restrictedEndpoint();
    endpoint.setId("endpoint-1");
    Agent agent = restrictedAgent();
    agent.setAsset(endpoint);
    when(permissionService.hasPermission(
            mockUser, Optional.empty(), "endpoint-1", ResourceType.ASSET, Action.READ))
        .thenReturn(canReadAssets);

    streamService.listenDatabaseUpdate(new BaseEvent(DATA_UPDATE, agent, jsonMapper));

    verify(mockSink, times(canReadAssets ? 1 : 0)).next(any());
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {"  "})
  public void given_deniedDeletion_when_eventHasNoIdAttribute_should_sendNothing(
      String attributeId) {
    ObjectMapper jsonMapper = useRealMapper();
    Scenario scenario = restrictedScenario();
    denyRead(scenario);
    BaseEvent event = new BaseEvent(DATA_DELETE, scenario, jsonMapper);
    event.setAttributeId(attributeId);

    streamService.listenDatabaseUpdate(event);

    verify(mockSink, never()).next(any());
  }

  // -- Fan-out isolation --
  //
  // Each consumer's outcome is computed on its own: a denied, failing or masked consumer must
  // neither alter what the others receive nor stop delivery to them. Every test swaps which of the
  // two consumers is the odd one out, so both iteration orders of the consumer map are covered.

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  public void given_deletion_when_oneConsumerCannotRead_should_maskOnlyThatConsumer(
      boolean defaultConsumerDenied) throws Exception {
    ObjectMapper jsonMapper = useRealMapper();
    User otherUser = mock(User.class);
    FluxSink<Object> otherSink = registerSecondConsumer(otherUser);
    Scenario scenario = restrictedScenario();
    stubRead(mockUser, scenario, !defaultConsumerDenied);
    stubRead(otherUser, scenario, defaultConsumerDenied);
    FluxSink<Object> deniedSink = defaultConsumerDenied ? mockSink : otherSink;
    FluxSink<Object> allowedSink = defaultConsumerDenied ? otherSink : mockSink;

    BaseEvent event = new BaseEvent(DATA_DELETE, scenario, jsonMapper);
    JsonNode originalData = event.getInstanceData().deepCopy();
    streamService.listenDatabaseUpdate(event);

    assertEquals(
        jsonMapper.createObjectNode().put("scenario_id", RESOURCE_ID),
        captureWireEvent(deniedSink, jsonMapper).path("instance"));
    assertEquals(originalData, captureWireEvent(allowedSink, jsonMapper).path("instance"));
    assertEquals(originalData, event.getInstanceData());
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  public void given_deletion_when_permissionCheckThrows_should_sendTombstoneAndServeOthers(
      boolean defaultConsumerFails) throws Exception {
    // A check that throws counts as denied: a deleted scenario still reaches the failing consumer
    // as a tombstone, and the other consumer is served as usual.
    ObjectMapper jsonMapper = useRealMapper();
    User otherUser = mock(User.class);
    FluxSink<Object> otherSink = registerSecondConsumer(otherUser);
    Scenario scenario = restrictedScenario();
    failRead(defaultConsumerFails ? mockUser : otherUser, scenario);
    stubRead(defaultConsumerFails ? otherUser : mockUser, scenario, true);
    FluxSink<Object> failingSink = defaultConsumerFails ? mockSink : otherSink;
    FluxSink<Object> healthySink = defaultConsumerFails ? otherSink : mockSink;

    BaseEvent event = new BaseEvent(DATA_DELETE, scenario, jsonMapper);
    JsonNode originalData = event.getInstanceData().deepCopy();
    streamService.listenDatabaseUpdate(event);

    assertEquals(
        jsonMapper.createObjectNode().put("scenario_id", RESOURCE_ID),
        captureWireEvent(failingSink, jsonMapper).path("instance"));
    assertEquals(originalData, captureWireEvent(healthySink, jsonMapper).path("instance"));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  public void given_update_when_permissionCheckThrows_should_dropItAndServeOthers(
      boolean defaultConsumerFails) throws Exception {
    ObjectMapper jsonMapper = useRealMapper();
    User otherUser = mock(User.class);
    FluxSink<Object> otherSink = registerSecondConsumer(otherUser);
    Agent agent = restrictedAgent();
    failRead(defaultConsumerFails ? mockUser : otherUser, agent);
    stubRead(defaultConsumerFails ? otherUser : mockUser, agent, true);
    FluxSink<Object> failingSink = defaultConsumerFails ? mockSink : otherSink;
    FluxSink<Object> healthySink = defaultConsumerFails ? otherSink : mockSink;

    streamService.listenDatabaseUpdate(new BaseEvent(DATA_UPDATE, agent, jsonMapper));

    verify(failingSink, never()).next(any());
    verify(healthySink).next(any());
  }

  @Test
  public void given_permissionCheckThrows_should_notCacheTheDenial() {
    ObjectMapper jsonMapper = useRealMapper();
    Agent agent = restrictedAgent();
    when(permissionService.hasPermission(
            mockUser, Optional.empty(), RESOURCE_ID, agent.getResourceType(), Action.READ))
        .thenThrow(new ElementNotFoundException("transient"))
        .thenReturn(true);

    streamService.listenDatabaseUpdate(new BaseEvent(DATA_UPDATE, agent, jsonMapper));
    streamService.listenDatabaseUpdate(new BaseEvent(DATA_UPDATE, agent, jsonMapper));

    verify(permissionService, times(2))
        .hasPermission(
            mockUser, Optional.empty(), RESOURCE_ID, agent.getResourceType(), Action.READ);
    verify(mockSink, times(1)).next(any());
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  public void given_oneConsumerFails_should_keepServingTheOthers(boolean defaultConsumerFails)
      throws Exception {
    ObjectMapper jsonMapper = useRealMapper();
    User otherUser = mock(User.class);
    FluxSink<Object> otherSink = registerSecondConsumer(otherUser);
    Agent agent = restrictedAgent();
    stubRead(mockUser, agent, true);
    stubRead(otherUser, agent, true);
    when(userService.userWithRoles(defaultConsumerFails ? USER_ID : OTHER_USER_ID))
        .thenThrow(new ElementNotFoundException("User not found"));
    FluxSink<Object> failingSink = defaultConsumerFails ? mockSink : otherSink;
    FluxSink<Object> healthySink = defaultConsumerFails ? otherSink : mockSink;

    streamService.listenDatabaseUpdate(new BaseEvent(DATA_UPDATE, agent, jsonMapper));

    verify(failingSink, never()).next(any());
    verify(healthySink).next(any());
  }

  @ParameterizedTest
  @ValueSource(strings = {DATA_PERSIST, DATA_UPDATE, DATA_DELETE})
  public void given_notifierEvent_should_maskConfigurationPerConsumer(String eventType)
      throws Exception {
    ObjectMapper jsonMapper = useRealMapper();
    FluxSink<Object> restrictedSink = registerTenantConsumer(TENANT_ID);
    User privilegedUser = mock(User.class);
    OpenAEVPrincipal privilegedPrincipal = mock(OpenAEVPrincipal.class);
    when(privilegedPrincipal.getId()).thenReturn("privileged-user");
    when(userService.userWithRoles("privileged-user")).thenReturn(privilegedUser);
    FluxSink<Object> privilegedSink = mock(FluxSink.class);
    @SuppressWarnings("unchecked")
    Map<String, Object> consumers =
        (Map<String, Object>) ReflectionTestUtils.getField(streamService, "consumers");
    consumers.put(
        "privileged-session", buildStreamConsumer(privilegedPrincipal, TENANT_ID, privilegedSink));

    when(permissionService.hasPermissionInTenant(
            TxCtx.forTenant(TENANT_ID), mockUser, RESOURCE_ID, ResourceType.NOTIFIER, Action.READ))
        .thenReturn(true);
    when(permissionService.hasPermissionInTenant(
            TxCtx.forTenant(TENANT_ID),
            privilegedUser,
            RESOURCE_ID,
            ResourceType.NOTIFIER,
            Action.READ))
        .thenReturn(true);
    when(permissionService.hasCapabilityPermission(mockUser, ResourceType.NOTIFIER, Action.READ))
        .thenReturn(false);
    when(permissionService.hasCapabilityPermission(
            privilegedUser, ResourceType.NOTIFIER, Action.READ))
        .thenReturn(true);

    Map<String, Object> configuration =
        Map.of("headers", Map.of("Authorization", "synthetic-stream-secret"));
    Notifier notifier = new Notifier();
    notifier.setId(RESOURCE_ID);
    notifier.setTenant(tenant(TENANT_ID));
    notifier.setConfiguration(configuration);
    BaseEvent event = new BaseEvent(eventType, notifier, jsonMapper);
    JsonNode originalData = event.getInstanceData().deepCopy();

    streamService.listenDatabaseUpdate(event);

    JsonNode restrictedWire = captureWireEvent(restrictedSink, jsonMapper);
    JsonNode privilegedWire = captureWireEvent(privilegedSink, jsonMapper);
    assertEquals(eventType, restrictedWire.path("event_type").asText());
    assertEquals(eventType, privilegedWire.path("event_type").asText());
    assertEquals(RESOURCE_ID, restrictedWire.path("instance").path("notifier_id").asText());
    assertTrue(restrictedWire.path("instance").path("notifier_configuration").isNull());
    // The capability is read in the tenant of each consumer
    verify(permissionService, atLeastOnce()).rightsIn(mockUser, TENANT_ID);
    verify(permissionService, atLeastOnce()).rightsIn(privilegedUser, TENANT_ID);
    assertEquals(originalData, privilegedWire.path("instance"));
    assertEquals(originalData, event.getInstanceData());
    assertEquals(configuration, notifier.getConfiguration());
    verify(permissionService).hasCapabilityPermission(mockUser, ResourceType.NOTIFIER, Action.READ);
    verify(permissionService)
        .hasCapabilityPermission(privilegedUser, ResourceType.NOTIFIER, Action.READ);
  }

  @Test
  public void given_notificationEvent_when_consumerDoesNotOwnIt_should_notReceiveIt() {
    User owner = mock(User.class);
    when(owner.getId()).thenReturn("other-user");
    Notification notification = new Notification();
    notification.setId(RESOURCE_ID);
    notification.setUser(owner);

    streamService.listenDatabaseUpdate(
        new BaseEvent(DATA_UPDATE, notification, mock(ObjectMapper.class)));

    verify(mockSink, never()).next(any());
  }

  @Test
  public void given_bulkOperation_when_consumerIsNotOwner_should_notReceiveIt() {
    streamService.listenBulkOperation(
        new BulkOperationEvent(bulkOperation(TENANT_ID, "other-user")));

    verify(mockSink, never()).next(any());
  }

  @Test
  public void given_bulkOperation_when_consumerIsInAnotherTenant_should_notReceiveIt()
      throws Exception {
    FluxSink<Object> sink = registerTenantConsumer(OTHER_TENANT_ID);

    streamService.listenBulkOperation(new BulkOperationEvent(bulkOperation(TENANT_ID, USER_ID)));

    verify(sink, never()).next(any());
  }

  @Test
  public void given_bulkOperationWithNoTenant_should_reachEveryTenantStreamOfItsLauncher()
      throws Exception {
    // Arrange
    FluxSink<Object> sinkOfTenantA = registerConsumerOfTenant("launcher-session-a", TENANT_ID);
    FluxSink<Object> sinkOfTenantB =
        registerConsumerOfTenant("launcher-session-b", OTHER_TENANT_ID);

    // Act
    streamService.listenBulkOperation(new BulkOperationEvent(bulkOperation(null, USER_ID)));

    // Assert
    verify(sinkOfTenantA).next(any());
    verify(sinkOfTenantB).next(any());
    verify(mockSink).next(any());
  }

  @Test
  public void given_bulkOperationWithNoTenant_when_consumerIsNotOwner_should_notReceiveIt()
      throws Exception {
    // Arrange
    FluxSink<Object> sinkOfTenantA = registerConsumerOfTenant("launcher-session-a", TENANT_ID);

    // Act
    streamService.listenBulkOperation(new BulkOperationEvent(bulkOperation(null, OTHER_USER_ID)));

    // Assert
    verify(sinkOfTenantA, never()).next(any());
    verify(mockSink, never()).next(any());
  }

  private static BulkOperation bulkOperation(String tenantId, String userId) {
    return new BulkOperation(
        "bulk-operation-id",
        "delete",
        "assets",
        2,
        1,
        BulkOperationStatus.RUNNING,
        Instant.EPOCH,
        null,
        tenantId,
        userId);
  }

  @Test
  public void test_listenDatabaseUpdate_WHEN_same_resource_should_resolve_permission_once() {
    // The broadcast path used to resolve permissions per event per consumer, flooding the
    // database while viewing a running simulation (#6868): repeated events on the same
    // resource must be served from the decision cache.
    when(permissionService.hasPermission(
            mockUser, Optional.empty(), RESOURCE_ID, ResourceType.SCENARIO, Action.READ))
        .thenReturn(true);

    Scenario scenario = tenantlessScenario();
    scenario.setId(RESOURCE_ID);

    streamService.listenDatabaseUpdate(
        new BaseEvent(DATA_UPDATE, scenario, mock(ObjectMapper.class)));
    streamService.listenDatabaseUpdate(
        new BaseEvent(DATA_UPDATE, scenario, mock(ObjectMapper.class)));

    verify(permissionService, times(1))
        .hasPermission(mockUser, Optional.empty(), RESOURCE_ID, ResourceType.SCENARIO, Action.READ);
    verify(mockSink, times(2)).next(any());
  }

  // -- Marking clearance --
  //
  // Checked after the READ permission: a reader allowed to read assets still receives nothing about
  // an asset carrying a marking they do not hold, deletions included (same reason as above). What
  // an event shows each clearance is StreamVisibilityService's (StreamVisibilityServiceTest): here,
  // how
  // the stream applies it.

  private static final MarkingCtx AMBER =
      MarkingCtx.forMarkings(List.of("tlp-clear", "tlp-green", "tlp-amber"));

  private void readerHolds(User user, MarkingCtx clearance) {
    // In the tenant the event's markings are read in, the subject of its own test
    when(streamClearanceService.clearanceFor(eq(user), any())).thenReturn(clearance);
  }

  /** Visible to every clearance but AMBER's, with no payload to filter. */
  private StreamVisibility hiddenFromAmber() {
    StreamVisibility visibility = mock(StreamVisibility.class);
    when(visibility.visibleUnder(any())).thenReturn(true);
    when(visibility.visibleUnder(AMBER)).thenReturn(false);
    when(streamVisibilityService.visibilityOrUnresolved(any(), any())).thenReturn(visibility);
    return visibility;
  }

  @ParameterizedTest
  @ValueSource(strings = {DATA_PERSIST, DATA_UPDATE, DATA_DELETE})
  public void given_eventHiddenFromTheReader_should_sendNothing(String eventType) {
    // Arrange
    Endpoint endpoint = restrictedEndpoint();
    stubRead(mockUser, endpoint, true);
    hiddenFromAmber();
    readerHolds(mockUser, AMBER);

    // Act
    streamService.listenDatabaseUpdate(
        new BaseEvent(eventType, endpoint, mock(ObjectMapper.class)));

    // Assert
    verify(mockSink, never()).next(any());
  }

  @Test
  public void given_markedEvent_should_serveEachReaderByTheirOwnClearance() throws Exception {
    // Arrange
    User admin = mock(User.class);
    FluxSink<Object> adminSink = registerSecondConsumer(admin);
    Endpoint endpoint = restrictedEndpoint();
    stubRead(mockUser, endpoint, true);
    stubRead(admin, endpoint, true);
    hiddenFromAmber();
    readerHolds(mockUser, AMBER);
    readerHolds(admin, MarkingCtx.all());

    // Act
    streamService.listenDatabaseUpdate(
        new BaseEvent(DATA_UPDATE, endpoint, mock(ObjectMapper.class)));

    // Assert
    verify(mockSink, never()).next(any());
    verify(adminSink).next(any());
    verify(streamVisibilityService, times(1)).visibilityOrUnresolved(any(), any());
  }

  @Test
  public void given_markedAssetInATenant_should_readTheMarkingsAndClearanceInTheRowsTenant() {
    // Arrange
    Endpoint endpoint = restrictedEndpoint();
    endpoint.setTenant(tenant(TENANT_ID));
    when(permissionService.hasPermissionInTenant(
            TxCtx.forTenant(TENANT_ID),
            mockUser,
            RESOURCE_ID,
            endpoint.getPermissionResourceType(),
            Action.READ))
        .thenReturn(true);
    hiddenFromAmber();
    when(streamClearanceService.clearanceFor(mockUser, TENANT_ID)).thenReturn(AMBER);
    BaseEvent event = new BaseEvent(DATA_UPDATE, endpoint, mock(ObjectMapper.class));

    // Act
    streamService.listenDatabaseUpdate(event);

    // Assert
    verify(streamVisibilityService).visibilityOrUnresolved(event, TENANT_ID);
    verify(streamClearanceService).clearanceFor(mockUser, TENANT_ID);
    verify(mockSink, never()).next(any());
  }

  @Test
  public void given_unfilteredVisibility_should_readNeitherTheMarkingsNorTheClearance() {
    // Arrange: StreamVisibilityServiceTest covers isFiltering() gating the read itself; here
    // only the downstream effect of an unfiltered visibility on the stream matters.
    Endpoint endpoint = restrictedEndpoint();
    stubRead(mockUser, endpoint, true);
    when(streamVisibilityService.visibilityOrUnresolved(any(), any()))
        .thenReturn(StreamVisibility.UNFILTERED);

    // Act
    streamService.listenDatabaseUpdate(
        new BaseEvent(DATA_UPDATE, endpoint, mock(ObjectMapper.class)));

    // Assert
    verify(mockSink).next(any());
    verify(streamClearanceService, never()).clearanceFor(any(), any());
  }

  @Test
  public void given_entityWithoutTenant_should_readItsMarkingsInTheEventsTenant() {
    // Arrange: an expectation has no tenant of its own; its event keeps the tenant it was written
    // in
    PreventionInjectExpectation expectation = restrictedExpectation();
    BaseEvent event = eventWrittenIn(TENANT_ID, expectation);

    // Act
    streamService.listenDatabaseUpdate(event);

    // Assert
    verify(streamVisibilityService).visibilityOrUnresolved(event, TENANT_ID);
  }

  @Test
  public void given_entityWithoutTenant_should_resolveTheClearanceInTheEventsTenant() {
    // Arrange: the default consumer has no tenant; the markings are read in the event's tenant
    PreventionInjectExpectation expectation = restrictedExpectation();
    stubRead(mockUser, expectation, true);
    hiddenFromAmber();
    BaseEvent event = eventWrittenIn(TENANT_ID, expectation);

    // Act
    streamService.listenDatabaseUpdate(event);

    // Assert
    verify(streamClearanceService).clearanceFor(mockUser, TENANT_ID);
  }

  @Test
  public void given_entityWithoutTenantWrittenWithNoPin_should_reachNoConsumer() throws Exception {
    // Arrange: a write whose transaction scope pins no tenant, read by a consumer of the default
    // tenant and of another one
    PreventionInjectExpectation expectation = restrictedExpectation();
    allowEveryRead();
    FluxSink<Object> sinkOfDefaultTenant =
        registerConsumerOfTenant("session-default", Tenant.DEFAULT_TENANT_UUID);
    FluxSink<Object> sinkOfTenantB = registerConsumerOfTenant("session-b", OTHER_TENANT_ID);
    BaseEvent event = new BaseEvent(DATA_UPDATE, expectation, mock(ObjectMapper.class));

    // Act
    streamService.listenDatabaseUpdate(event);

    // Assert
    assertNull(event.getTenantId());
    verify(sinkOfDefaultTenant, never()).next(any());
    verify(sinkOfTenantB, never()).next(any());
  }

  @Test
  public void given_entityWithoutTenantWrittenWithAPin_should_reachTheConsumersOfThatTenantOnly()
      throws Exception {
    // Arrange: a write whose transaction scope pins one tenant
    PreventionInjectExpectation expectation = restrictedExpectation();
    allowEveryRead();
    FluxSink<Object> sinkOfTenantA = registerConsumerOfTenant("session-a", TENANT_ID);
    FluxSink<Object> sinkOfTenantB = registerConsumerOfTenant("session-b", OTHER_TENANT_ID);
    BaseEvent event = eventWrittenIn(TENANT_ID, expectation);

    // Act
    streamService.listenDatabaseUpdate(event);

    // Assert
    verify(sinkOfTenantA).next(any());
    verify(sinkOfTenantB, never()).next(any());
  }

  private void allowEveryRead() {
    lenient()
        .when(permissionService.hasPermission(any(), any(), any(), any(), eq(Action.READ)))
        .thenReturn(true);
    lenient()
        .when(permissionService.hasPermissionInTenant(any(), any(), any(), any(), eq(Action.READ)))
        .thenReturn(true);
  }

  @Test
  public void given_unfilteredEvent_should_notResolveTheReadersClearance() {
    // Arrange
    Endpoint endpoint = restrictedEndpoint();
    stubRead(mockUser, endpoint, true);

    // Act
    streamService.listenDatabaseUpdate(
        new BaseEvent(DATA_UPDATE, endpoint, mock(ObjectMapper.class)));

    // Assert
    verify(mockSink).next(any());
    verify(streamClearanceService, never()).clearanceFor(any(), any());
  }

  @Test
  public void given_markedEvent_when_readerCannotRead_should_notResolveTheReadersClearance() {
    // Arrange
    Endpoint endpoint = restrictedEndpoint();
    denyRead(endpoint);
    hiddenFromAmber();

    // Act
    streamService.listenDatabaseUpdate(
        new BaseEvent(DATA_UPDATE, endpoint, mock(ObjectMapper.class)));

    // Assert
    verify(mockSink, never()).next(any());
    verify(streamClearanceService, never()).clearanceFor(any(), any());
  }

  @Test
  public void given_payloadToFilter_should_sendEachReaderTheirs() throws Exception {
    // Arrange
    ObjectMapper jsonMapper = useRealMapper();
    User admin = mock(User.class);
    FluxSink<Object> adminSink = registerSecondConsumer(admin);
    Inject inject = InjectFixture.getDefaultInject();
    inject.setId(RESOURCE_ID);
    // The read checks are stubbed without a tenant, as for the tenantless scenario: the fixture
    // carries a tenant of its own, so it is cleared here.
    inject.setTenant(null);
    stubRead(mockUser, inject, true);
    stubRead(admin, inject, true);
    StreamVisibility visibility = mock(StreamVisibility.class);
    when(visibility.visibleUnder(any())).thenReturn(true);
    when(visibility.filtersPayload()).thenReturn(true);
    ObjectNode amberPayload = jsonMapper.createObjectNode().put("inject_title", "for amber");
    when(visibility.payloadFor(AMBER)).thenReturn(amberPayload);
    when(streamVisibilityService.visibilityOrUnresolved(any(), any())).thenReturn(visibility);
    readerHolds(mockUser, AMBER);
    readerHolds(admin, MarkingCtx.all());

    // Act
    streamService.listenDatabaseUpdate(new BaseEvent(DATA_UPDATE, inject, jsonMapper));

    // Assert
    assertEquals(
        "for amber",
        captureWireEvent(mockSink, jsonMapper).path("instance").path("inject_title").asText());
    assertEquals(
        inject.getTitle(),
        captureWireEvent(adminSink, jsonMapper).path("instance").path("inject_title").asText());
  }

  @ParameterizedTest
  @ValueSource(strings = {DATA_UPDATE, DATA_DELETE})
  public void given_rowDeletedWithItsParent_should_sendItsIdOnlyOnDeletion(String eventType) {
    // Arrange: the agents of a deleted endpoint, whose markings are gone with it
    ObjectMapper jsonMapper = useRealMapper();
    Agent agent = restrictedAgent();
    stubRead(mockUser, agent, true);
    StreamVisibility visibility = hiddenFromAmber();
    when(visibility.parentDeleted()).thenReturn(true);
    readerHolds(mockUser, AMBER);

    // Act
    streamService.listenDatabaseUpdate(new BaseEvent(eventType, agent, jsonMapper));

    // Assert
    if (DATA_UPDATE.equals(eventType)) {
      verify(mockSink, never()).next(any());
      return;
    }
    JsonNode wire = captureWireEvent(mockSink, jsonMapper);
    assertEquals(DATA_DELETE, wire.path("event_type").asText());
    assertEquals(jsonMapper.createObjectNode().put("agent_id", RESOURCE_ID), wire.path("instance"));
  }

  @Test
  public void given_markingsThatCannotBeRead_should_reachOnlyUnrestrictedReaders()
      throws Exception {
    // Arrange
    User admin = mock(User.class);
    FluxSink<Object> adminSink = registerSecondConsumer(admin);
    Endpoint endpoint = restrictedEndpoint();
    stubRead(mockUser, endpoint, true);
    stubRead(admin, endpoint, true);
    // StreamVisibilityService.visibilityOrUnresolved() never throws: a read failure fails closed
    // to unresolved() internally (see StreamVisibilityServiceTest).
    when(streamVisibilityService.visibilityOrUnresolved(any(), any()))
        .thenReturn(StreamVisibility.unresolved());
    readerHolds(mockUser, AMBER);
    readerHolds(admin, MarkingCtx.all());

    // Act
    streamService.listenDatabaseUpdate(
        new BaseEvent(DATA_UPDATE, endpoint, mock(ObjectMapper.class)));

    // Assert
    verify(mockSink, never()).next(any());
    verify(adminSink).next(any());
  }

  @Test
  public void given_rowInATenant_when_consumerHasNoTenant_should_checkInTheRowsTenant() {
    // Arrange
    Scenario scenario = ScenarioFixture.getScenario();
    scenario.setId(RESOURCE_ID);
    scenario.setTenant(tenant(TENANT_ID));
    when(permissionService.hasPermissionInTenant(
            TxCtx.forTenant(TENANT_ID), mockUser, RESOURCE_ID, ResourceType.SCENARIO, Action.READ))
        .thenReturn(true);

    // Act
    streamService.listenDatabaseUpdate(
        new BaseEvent(DATA_UPDATE, scenario, mock(ObjectMapper.class)));

    // Assert
    verify(mockSink).next(any());
    verify(permissionService, never()).hasPermission(any(), any(), any(), any(), any());
  }

  @Test
  public void given_rowWithoutTenant_when_consumerHasATenant_should_checkInTheConsumersTenant()
      throws Exception {
    // Arrange
    FluxSink<Object> sink = registerTenantConsumer(TENANT_ID);
    Communication communication = new Communication();
    communication.setId(RESOURCE_ID);
    when(permissionService.hasPermissionInTenant(
            TxCtx.forTenant(TENANT_ID),
            mockUser,
            RESOURCE_ID,
            communication.getPermissionResourceType(),
            Action.READ))
        .thenReturn(true);
    BaseEvent event = eventWrittenIn(TENANT_ID, communication);

    // Act
    streamService.listenDatabaseUpdate(event);

    // Assert
    verify(sink).next(any());
    verify(permissionService, never()).hasPermission(any(), any(), any(), any(), any());
  }

  @Test
  public void test_given_databaseEvent_when_eventIsCVE_then_doNothing() {
    Vulnerability vulnerability = new Vulnerability();
    BaseEvent event = new BaseEvent(DATA_UPDATE, vulnerability, mock(ObjectMapper.class));

    streamService.listenDatabaseUpdate(event);

    verify(mockSink, never()).next(any());
  }

  @Test
  public void given_tenantScopedEvent_when_tenantMatches_should_beVisible() throws Exception {
    // Arrange
    Scenario scenario = ScenarioFixture.getScenario();
    scenario.setTenant(tenant(TENANT_ID));
    BaseEvent event = new BaseEvent(DATA_UPDATE, scenario, mock(ObjectMapper.class));

    // Act
    boolean visible = invokeIsVisibleForTenant(event, TENANT_ID);

    // Assert
    assertTrue(visible);
  }

  @Test
  public void given_tenantScopedEvent_when_tenantDiffers_should_notBeVisible() throws Exception {
    // Arrange
    Scenario scenario = ScenarioFixture.getScenario();
    scenario.setTenant(tenant(TENANT_ID));
    BaseEvent event = new BaseEvent(DATA_UPDATE, scenario, mock(ObjectMapper.class));

    // Act
    boolean visible = invokeIsVisibleForTenant(event, OTHER_TENANT_ID);

    // Assert
    assertFalse(visible);
  }

  @Test
  public void given_dualScopeEventWithoutTenant_when_consumerHasTenant_should_notBeVisible()
      throws Exception {
    // Arrange
    Setting setting = new Setting();
    setting.setId("setting-id");
    BaseEvent event = new BaseEvent(DATA_UPDATE, setting, mock(ObjectMapper.class));

    // Act
    boolean visible = invokeIsVisibleForTenant(event, TENANT_ID);

    // Assert
    assertFalse(visible);
  }

  private static BaseEvent eventWrittenIn(String tenantId, Base row) {
    return eventWrittenIn(tenantId, row, mock(ObjectMapper.class));
  }

  /** The event of a write whose transaction scope pins {@code tenantId}. */
  private static BaseEvent eventWrittenIn(String tenantId, Base row, ObjectMapper jsonMapper) {
    TransactionSynchronizationManager.initSynchronization();
    TransactionSynchronizationManager.setActualTransactionActive(true);
    try {
      TransactionTenantScope.write(mock(EntityManager.class, RETURNS_DEEP_STUBS), tenantId);
      return new BaseEvent(DATA_UPDATE, row, jsonMapper);
    } finally {
      TransactionSynchronizationManager.getSynchronizations()
          .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
      TransactionSynchronizationManager.clear();
    }
  }

  @Test
  public void given_rowWithoutTenantColumn_when_writtenInTheConsumersTenant_should_beVisible()
      throws Exception {
    // Arrange
    Communication communication = new Communication();
    communication.setId(RESOURCE_ID);
    BaseEvent event = eventWrittenIn(TENANT_ID, communication);

    // Act
    boolean visible = invokeIsVisibleForTenant(event, TENANT_ID);

    // Assert
    assertTrue(visible);
  }

  @Test
  public void given_rowWithoutTenantColumn_when_writtenInAnotherTenant_should_notBeVisible()
      throws Exception {
    // Arrange
    Communication communication = new Communication();
    communication.setId(RESOURCE_ID);
    BaseEvent event = eventWrittenIn(OTHER_TENANT_ID, communication);

    // Act
    boolean visible = invokeIsVisibleForTenant(event, TENANT_ID);

    // Assert
    assertFalse(visible);
  }

  @Test
  public void given_tenantRow_when_writtenInAnotherTenant_should_beVisible() throws Exception {
    // Arrange: a tenant is a platform row, shown to the platform screens of every tenant
    BaseEvent event = eventWrittenIn(OTHER_TENANT_ID, new Tenant(RESOURCE_ID));

    // Act
    boolean visible = invokeIsVisibleForTenant(event, TENANT_ID);

    // Assert
    assertTrue(visible);
  }

  @Test
  public void given_rowOfOneUser_when_writtenInAnotherTenant_should_beVisible() throws Exception {
    // Arrange: a row of one user goes to that user alone, whatever the tenant of the stream
    NewsFeedItem item = new NewsFeedItem();
    item.setId(RESOURCE_ID);
    BaseEvent event = eventWrittenIn(OTHER_TENANT_ID, item);

    // Act
    boolean visible = invokeIsVisibleForTenant(event, TENANT_ID);

    // Assert
    assertTrue(visible);
  }

  static Stream<Base> platformRowsOfNoTenant() {
    return Stream.of(
        new UserEvent(),
        new CatalogConnector(),
        new CatalogConnectorConfiguration(),
        new CatalogConnectorInjectorContract());
  }

  @ParameterizedTest
  @MethodSource("platformRowsOfNoTenant")
  public void given_platformRow_when_writtenInAnotherTenant_should_beVisible(Base row)
      throws Exception {
    // Arrange: a row of the platform reaches the consumers of every tenant
    BaseEvent event = eventWrittenIn(OTHER_TENANT_ID, row);

    // Act
    boolean visible = invokeIsVisibleForTenant(event, TENANT_ID);

    // Assert
    assertTrue(visible);
  }

  @Test
  public void given_rowOfOneUser_when_writtenInAnotherTenant_should_reachItsOwnerAlone()
      throws Exception {
    // Arrange: the owner and another user, both consumers of a tenant the row is not written in
    FluxSink<Object> ownerSink = registerTenantConsumer(TENANT_ID);
    FluxSink<Object> otherUserSink = mock(FluxSink.class);
    OpenAEVPrincipal otherUser = mock(OpenAEVPrincipal.class);
    when(otherUser.getId()).thenReturn(OTHER_USER_ID);
    consumersOf(streamService)
        .put(OTHER_SESSION_ID, buildStreamConsumer(otherUser, TENANT_ID, otherUserSink));
    User owner = new User();
    owner.setId(USER_ID);
    NewsFeedItem item = new NewsFeedItem();
    item.setId(RESOURCE_ID);
    item.setUser(owner);
    BaseEvent event = eventWrittenIn(OTHER_TENANT_ID, item);

    // Act
    streamService.listenDatabaseUpdate(event);

    // Assert
    verify(ownerSink).next(any());
    verify(otherUserSink, never()).next(any());
  }

  /**
   * The event of {@code row} built on a request whose transaction scope holds two tenants and pins
   * none: a short route with no header, for a caller in several tenants.
   */
  private static BaseEvent eventOfARequestScopedToTwoTenants(Base row) {
    RequestContextHolder.setRequestAttributes(
        new ServletRequestAttributes(new MockHttpServletRequest()));
    TransactionSynchronizationManager.initSynchronization();
    TransactionSynchronizationManager.setActualTransactionActive(true);
    try {
      TransactionTenantScope.write(
          mock(EntityManager.class, RETURNS_DEEP_STUBS), TENANT_ID + "," + OTHER_TENANT_ID);
      return new BaseEvent(DATA_UPDATE, row, mock(ObjectMapper.class));
    } finally {
      TransactionSynchronizationManager.getSynchronizations()
          .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
      TransactionSynchronizationManager.clear();
      RequestContextHolder.resetRequestAttributes();
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {TENANT_ID, OTHER_TENANT_ID})
  public void given_rowWithoutTenantColumn_when_writtenOnARequestOfTwoTenants_should_notBeVisible(
      String consumerTenantId) throws Exception {
    // Arrange: a consumer of each of the two tenants of the scope
    Communication communication = new Communication();
    communication.setId(RESOURCE_ID);
    BaseEvent event = eventOfARequestScopedToTwoTenants(communication);

    // Act
    boolean visible = invokeIsVisibleForTenant(event, consumerTenantId);

    // Assert
    assertFalse(visible);
  }

  @Test
  public void given_platformRow_when_writtenOnARequestOfTwoTenants_should_beVisible()
      throws Exception {
    // Arrange
    BaseEvent event = eventOfARequestScopedToTwoTenants(new CatalogConnector());

    // Act
    boolean visible = invokeIsVisibleForTenant(event, OTHER_TENANT_ID);

    // Assert
    assertTrue(visible);
  }

  @Test
  public void
      given_rowWithoutTenantColumn_when_writtenOnARequestOfTwoTenants_should_reachAConsumerWithNoTenant()
          throws Exception {
    // Arrange
    Communication communication = new Communication();
    communication.setId(RESOURCE_ID);
    BaseEvent event = eventOfARequestScopedToTwoTenants(communication);

    // Act
    boolean visible = invokeIsVisibleForTenant(event, null);

    // Assert
    assertTrue(visible);
  }

  @Test
  public void given_rowOfOneUser_when_writtenOnARequestOfTwoTenants_should_reachItsOwner()
      throws Exception {
    // Arrange
    FluxSink<Object> ownerSink = registerTenantConsumer(OTHER_TENANT_ID);
    User owner = new User();
    owner.setId(USER_ID);
    NewsFeedItem item = new NewsFeedItem();
    item.setId(RESOURCE_ID);
    item.setUser(owner);
    BaseEvent event = eventOfARequestScopedToTwoTenants(item);

    // Act
    streamService.listenDatabaseUpdate(event);

    // Assert
    verify(ownerSink).next(any());
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> consumersOf(StreamService service) throws Exception {
    Field consumersField = StreamService.class.getDeclaredField("consumers");
    consumersField.setAccessible(true);
    return (Map<String, Object>) consumersField.get(service);
  }

  @Test
  public void given_tenantScopedEvent_when_consumerHasNoTenant_should_beVisible() throws Exception {
    // Arrange
    Scenario scenario = ScenarioFixture.getScenario();
    scenario.setTenant(tenant(TENANT_ID));
    BaseEvent event = new BaseEvent(DATA_UPDATE, scenario, mock(ObjectMapper.class));

    // Act
    boolean visible = invokeIsVisibleForTenant(event, null);

    // Assert
    assertTrue(visible);
  }

  // -- Attack-path version nudge (#6647, spec 003) --
  //
  // The nudge announces that a simulation's attack-path version moved. It carries no graph data, so
  // what these tests pin is who receives it: the audience of the delta read it announces, in the
  // owning tenant, and nobody else.

  private static final String SIMULATION_ID = "simulation-1";
  private static final String SEED_SIMULATION_ID = "ap-seed-demo";

  /** Replaces the default (tenant-less) consumer with one scoped to the given tenant. */
  private FluxSink<Object> registerTenantConsumer(String tenantId) throws Exception {
    OpenAEVPrincipal principal = mock(OpenAEVPrincipal.class);
    when(principal.getId()).thenReturn(USER_ID);
    FluxSink<Object> sink = mock(FluxSink.class);
    Field consumersField = StreamService.class.getDeclaredField("consumers");
    consumersField.setAccessible(true);
    @SuppressWarnings("unchecked")
    Map<String, Object> consumers = (Map<String, Object>) consumersField.get(streamService);
    consumers.clear();
    consumers.put(SESSION_ID, buildStreamConsumer(principal, tenantId, sink));
    return sink;
  }

  @Test
  public void
      given_attackPathNudge_when_consumerCanReadTheSimulation_should_receiveTheNotificationOnly()
          throws Exception {
    // Arrange: a non-admin consumer whose only right is READ on this simulation — the case that
    // proves the gate consults grants instead of falling back to "admins only".
    FluxSink<Object> sink = registerTenantConsumer(TENANT_ID);
    when(attackPathAccessControl.canRead(mockUser, SIMULATION_ID)).thenReturn(true);

    // Act
    streamService.listenAttackPathVersion(
        new AttackPathVersionEvent(SIMULATION_ID, TENANT_ID, 42L));

    // Assert: one event, of the attack-path type, carrying the notification and nothing else.
    ArgumentCaptor<ServerSentEvent> captor = ArgumentCaptor.forClass(ServerSentEvent.class);
    verify(sink).next(captor.capture());
    ServerSentEvent<?> sent = captor.getValue();
    assertEquals(StreamService.EVENT_TYPE_ATTACK_PATH_VERSION, sent.event());
    AttackPathVersionEvent payload = (AttackPathVersionEvent) sent.data();
    assertEquals(SIMULATION_ID, payload.simulationId());
    assertEquals(42L, payload.version());
    // The check reads the grants of the consumer's tenant, not the default tenant.
    verify(permissionService).rightsIn(mockUser, TENANT_ID);

    // And on the wire: exactly the two notification fields. Asserted on the serialized form, not on
    // the record's accessors, because the invariant that matters is that the routing tenant never
    // leaves the server — a check the accessors cannot make.
    JsonNode wire = new ObjectMapper().valueToTree(payload);
    assertEquals(
        Set.of("simulation_id", "version"),
        wire.properties().stream().map(Map.Entry::getKey).collect(Collectors.toSet()));
    assertEquals(SIMULATION_ID, wire.get("simulation_id").asText());
    assertEquals(42L, wire.get("version").asLong());
  }

  @Test
  public void given_attackPathNudge_when_consumerCannotReadTheSimulation_should_receiveNothing()
      throws Exception {
    // Arrange: no READ on the simulation. The point is silence — never the DATA_DELETE masking
    // event the generic path sends, which would evict the simulation from the client's store.
    FluxSink<Object> sink = registerTenantConsumer(TENANT_ID);
    when(attackPathAccessControl.canRead(mockUser, SIMULATION_ID)).thenReturn(false);

    // Act
    streamService.listenAttackPathVersion(new AttackPathVersionEvent(SIMULATION_ID, TENANT_ID, 7L));

    // Assert
    verify(sink, never()).next(any());
  }

  @Test
  public void given_attackPathNudge_when_consumerIsInAnotherTenant_should_receiveNothing()
      throws Exception {
    // Arrange: authorized on paper, but connected under another tenant.
    FluxSink<Object> sink = registerTenantConsumer(OTHER_TENANT_ID);
    when(attackPathAccessControl.canRead(mockUser, SIMULATION_ID)).thenReturn(true);

    // Act
    streamService.listenAttackPathVersion(new AttackPathVersionEvent(SIMULATION_ID, TENANT_ID, 3L));

    // Assert: tenant equality runs before the permission check, so nothing is delivered — and the
    // check is never even consulted.
    verify(sink, never()).next(any());
    verify(attackPathAccessControl, never()).canRead(any(), any());
  }

  @Test
  public void given_attackPathNudge_when_eventCarriesNoTenant_should_receiveNothing()
      throws Exception {
    // Arrange: a routing tenant we cannot match must fail closed, not broadcast to everyone.
    FluxSink<Object> sink = registerTenantConsumer(TENANT_ID);

    // Act
    streamService.listenAttackPathVersion(new AttackPathVersionEvent(SIMULATION_ID, null, 1L));

    // Assert
    verify(sink, never()).next(any());
  }

  @Test
  public void given_attackPathNudge_when_simulationIsSeeded_should_beDelivered() throws Exception {
    // Arrange: a seeded simulation is not a real exercise, so a bare grant check would refuse it
    // while the delta read serves it — the nudge must follow the read, hence the shared predicate.
    FluxSink<Object> sink = registerTenantConsumer(TENANT_ID);
    when(attackPathAccessControl.canRead(mockUser, SEED_SIMULATION_ID)).thenReturn(true);

    // Act
    streamService.listenAttackPathVersion(
        new AttackPathVersionEvent(SEED_SIMULATION_ID, TENANT_ID, 5L));

    // Assert
    verify(sink).next(any());
  }
}
