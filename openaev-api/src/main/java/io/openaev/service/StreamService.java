package io.openaev.service;

import static io.openaev.config.SessionHelper.currentUser;
import static io.openaev.database.audit.ModelBaseListener.DATA_DELETE;
import static java.time.Instant.now;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.openaev.config.OpenAEVPrincipal;
import io.openaev.context.MarkingCtx;
import io.openaev.context.TxCtx;
import io.openaev.database.audit.BaseEvent;
import io.openaev.database.model.*;
import io.openaev.service.attackpath.AttackPathAccessControl;
import io.openaev.service.attackpath.ingestion.AttackPathVersionEvent;
import io.openaev.service.exception.TooManyStreamsException;
import io.openaev.service.stream.StreamClearanceService;
import io.openaev.service.stream.StreamVisibility;
import io.openaev.service.stream.StreamVisibilityService;
import io.openaev.service.utils.BulkOperationMonitor;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.Hibernate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionalEventListener;
import reactor.core.publisher.BufferOverflowStrategy;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;
import reactor.core.publisher.Sinks;

@Service
@Slf4j
public class StreamService {

  public static final String EVENT_TYPE_MESSAGE = "message";
  public static final String EVENT_TYPE_PING = "ping";
  public static final String EVENT_TYPE_BULK_OPERATION = "bulk-operation";
  public static final String EVENT_TYPE_ATTACK_PATH_VERSION = "attack-path-version";
  public static final int DEFAULT_BUFFER_SIZE = 1000;
  public static final String X_ACCEL_BUFFERING = "X-Accel-Buffering";

  /**
   * Most streams one session keeps open on one tenant. A browser shares one stream per tenant
   * across its tabs, so it needs only a few; the cap bounds the streams whose client left without
   * the server seeing it (half-open connection), which would otherwise go through every event's
   * checks.
   */
  public static final int MAX_STREAMS_PER_SESSION = 10;

  // Mutated from several threads: SSE connect (request thread), disconnect (reactor
  // onDispose) and iteration in the @Async broadcast path, so it must be concurrent.
  private final Map<String, StreamConsumer> consumers = new ConcurrentHashMap<>();

  // Orders the streams of a session, so the cap closes the oldest first.
  private final AtomicLong streamSequence = new AtomicLong();

  // Short-lived per-principal user cache for the broadcast path. listenDatabaseUpdate
  // runs for EVERY database mutation and fans out to EVERY connected consumer; reloading
  // each user from the database per event drained the Hikari connection pool and hung the
  // platform (typically while viewing a running simulation, which emits many events). See
  // the resolveUser javadoc.
  private final Map<String, CachedUser> userCache = new ConcurrentHashMap<>();
  private static final Duration USER_CACHE_TTL = Duration.ofSeconds(60);

  // Short-lived per-(principal, resource) permission decisions for the broadcast path.
  // hasPermission is @Transactional and, for inject events (the most frequent mutation while a
  // simulation is running), resolves the parent permission by loading the FULL Inject entity
  // graph plus a grant query — per event, per consumer. Under a running simulation this produced
  // hundreds of queries per second, saturated Postgres and exhausted the Hikari pool, freezing
  // the whole platform (#6868). Repeated mutations of the same resource are the norm (every
  // trace/status/expectation update re-touches the same inject), so a 30s TTL absorbs almost all
  // of it; permission changes propagate to the stream within 30s, consistent with the 60s user
  // cache above. Bounded so mass disconnects / huge simulations cannot grow it unboundedly.
  private final Cache<PermissionCacheKey, Boolean> permissionDecisionCache =
      Caffeine.newBuilder().expireAfterWrite(Duration.ofSeconds(30)).maximumSize(100_000).build();

  private final PermissionService permissionService;
  private final UserService userService;
  private final AttackPathAccessControl attackPathAccessControl;
  private final StreamClearanceService streamClearanceService;
  private final StreamVisibilityService streamVisibilityService;
  private final ObjectMapper mapper;

  // Built on the first user event: the stream's own mapper is untouched, REST keeps its output.
  private volatile ObjectMapper userStreamMapper;

  private final StreamPermits streamPermits;

  // About this many events queued for one stream before it is closed (the reactive operators in
  // front of the queue hold a few hundred more): the front reloads from scratch beyond as many
  // pending events, so a client that far behind reconnects anyway.
  private final int bufferSize;

  private Instant lastUpdate = Instant.now();

  private record StreamConsumer(
      OpenAEVPrincipal principal, String tenantId, FluxSink<Object> fluxSink) {}

  private record CachedUser(User user, Instant fetchedAt) {}

  /**
   * A cached decision. {@code checkId} identifies the predicate that produced it, so two listeners
   * asking different questions about the same resource can never reuse each other's answer: the
   * attack-path gate accepts synthetic seed ids unconditionally, and without this discriminator
   * that "yes" could be replayed by the generic entity path, which delivers the full serialized
   * entity.
   */
  private record PermissionCacheKey(
      String principalId,
      String resourceId,
      ResourceType resourceType,
      String tenantId,
      String checkId) {}

  private static final String CHECK_ENTITY_EVENT = "entity-event";
  private static final String CHECK_ATTACK_PATH = "attack-path";

  /**
   * Resolves the per-event READ permission through the short-lived decision cache. The user is the
   * one {@link #consumerRights} gives, whose rights are the ones of the consumer's tenant. Cache
   * misses of the same key may race and both hit the database: bounded and far cheaper than one
   * resolution per event per consumer.
   *
   * <p>The check targets the resource captured on the event (the parent simulation, scenario or
   * atomic testing for child entities, see {@link BaseEvent#getPermissionResourceId()}), so it
   * needs no reload of the entity and is cached per parent rather than per child.
   *
   * <p>Runs in the tenant of the row the event is about, else the consumer's: this thread carries
   * no request {@code TxCtx}, and resolving a parent permission loads the child row from a table
   * that may be v2-active. With neither tenant, the check runs unscoped.
   *
   * <p>Fails closed: a check that throws counts as denied and is not cached.
   */
  private boolean hasReadPermission(StreamConsumer consumer, User user, BaseEvent event) {
    String resourceId = event.getPermissionResourceId();
    ResourceType resourceType = event.getPermissionResourceType();
    String checkTenantId = checkTenantOf(consumer, event);
    try {
      return hasReadPermission(
          consumer,
          resourceId,
          resourceType,
          CHECK_ENTITY_EVENT,
          () ->
              checkTenantId != null
                  ? permissionService.hasPermissionInTenant(
                      TxCtx.forTenant(checkTenantId), user, resourceId, resourceType, Action.READ)
                  : permissionService.hasPermission(
                      user, Optional.empty(), resourceId, resourceType, Action.READ));
    } catch (IllegalArgumentException e) {
      // PermissionService refuses a resource it cannot resolve in a scope: an inject with no tenant
      // to resolve it in. Fails closed like any other failed check, but a refusal is not routine.
      log.warn(
          "Stream permission check refused for {} {}, treated as denied: {}",
          resourceType,
          resourceId,
          e.getMessage());
      return false;
    } catch (Exception e) {
      log.debug(
          "Stream permission check failed for {} {}, treated as denied",
          resourceType,
          resourceId,
          e);
      return false;
    }
  }

  /** The tenant the checks of an event run in: the row's, else the consumer's, else none. */
  private static String checkTenantOf(StreamConsumer consumer, BaseEvent event) {
    return Optional.ofNullable(tenantOf(event.getInstance()))
        .or(() -> Optional.ofNullable(consumer.tenantId()).filter(id -> !id.isBlank()))
        .orElse(null);
  }

  /**
   * The marking clearance the event is checked against for this consumer. Checked after the READ
   * permission: reading assets does not mean reading every asset.
   */
  private MarkingCtx clearanceOf(StreamConsumer consumer, User user, BaseEvent event) {
    String tenantId =
        Optional.ofNullable(markingTenantOf(event))
            .or(() -> Optional.ofNullable(consumer.tenantId()).filter(id -> !id.isBlank()))
            .orElse(null);
    return streamClearanceService.clearanceFor(user, tenantId);
  }

  /**
   * The tenant an event's markings are read in, and its readers' clearance resolved in: the
   * entity's, else the one the event was written in (an expectation has no tenant).
   */
  private static String markingTenantOf(BaseEvent event) {
    String rowTenantId = tenantOf(event.getInstance());
    return rowTenantId != null ? rowTenantId : event.getTenantId();
  }

  /**
   * Whether a denied event must still reach the consumer, as an id-only tombstone: only the
   * deletion of a grant-managed root (scenario, simulation, atomic testing). Also read by the
   * notification engine, which captures the readers of such a root before the delete. Its grants
   * are deleted with it, so the check, run after commit, denies everyone who read it through a
   * grant, and the tombstone is what removes it from their client. Any other denial is a real one:
   * capability checks still hold once the row is gone, and a child is checked against its parent,
   * which still exists.
   */
  public static boolean isGrantManagedRootDeletion(BaseEvent event) {
    return DATA_DELETE.equals(event.getType())
        && Objects.equals(event.getInstance().getId(), event.getPermissionResourceId())
        && PermissionService.isManagedByGrants(event.getPermissionResourceType());
  }

  /**
   * The cached decision path, independent of {@link BaseEvent}: callers that broadcast a plain
   * notification (no entity to derive a resource from) supply the resource identity and the check
   * to run on a miss. Same cache, so a consumer's decision is resolved once per TTL whichever
   * listener asks — the constraint that made the per-event checks affordable at all (#6868).
   */
  private boolean hasReadPermission(
      StreamConsumer consumer,
      String resourceId,
      ResourceType resourceType,
      String checkId,
      java.util.function.BooleanSupplier check) {
    PermissionCacheKey key =
        new PermissionCacheKey(
            consumer.principal().getId(), resourceId, resourceType, consumer.tenantId(), checkId);
    Boolean cached = permissionDecisionCache.getIfPresent(key);
    if (cached != null) {
      return cached;
    }
    boolean allowed = check.getAsBoolean();
    permissionDecisionCache.put(key, allowed);
    return allowed;
  }

  /**
   * Resolves a consumer's user for the per-event permission check without hitting the database on
   * every event.
   *
   * <p>{@code listenDatabaseUpdate} runs for every DB mutation and iterates over every connected
   * consumer. Loading each user with a transactional {@code findById} per event per consumer
   * exhausted the connection pool (total=20) under load and blocked all other requests, including
   * session lookups. Users eagerly load their capabilities/permissions, so a short-lived detached
   * copy is safe for {@link PermissionService#hasPermission}; changes are picked up within {@link
   * #USER_CACHE_TTL}.
   */
  private User resolveUser(String principalId) {
    CachedUser cached = userCache.get(principalId);
    if (cached != null && cached.fetchedAt().isAfter(Instant.now().minus(USER_CACHE_TTL))) {
      return cached.user();
    }
    // Not cached / stale: a handful of concurrent stream threads may refresh the same
    // principal at TTL expiry, which is bounded and far cheaper than one query per event.
    User user = userService.userWithRoles(principalId);
    userCache.put(principalId, new CachedUser(user, Instant.now()));
    return user;
  }

  /** Refuses to start with a buffer size below 1, which no stream can open with. */
  public StreamService(
      PermissionService permissionService,
      UserService userService,
      AttackPathAccessControl attackPathAccessControl,
      StreamClearanceService streamClearanceService,
      StreamVisibilityService streamVisibilityService,
      ObjectMapper mapper,
      StreamPermits streamPermits,
      @Value("${openaev.stream.buffer-size:" + DEFAULT_BUFFER_SIZE + "}") int bufferSize) {
    if (bufferSize < 1) {
      throw new IllegalStateException(
          "openaev.stream.buffer-size must be at least 1, got " + bufferSize);
    }
    this.permissionService = permissionService;
    this.userService = userService;
    this.attackPathAccessControl = attackPathAccessControl;
    this.streamClearanceService = streamClearanceService;
    this.streamVisibilityService = streamVisibilityService;
    this.mapper = mapper;
    this.streamPermits = streamPermits;
    this.bufferSize = bufferSize;
  }

  private void sendStreamEvent(FluxSink<Object> flux, BaseEvent event) {
    // Serialize the instance now for lazy session decoupling
    sendStreamEvent(flux, event, mapper.valueToTree(event.getInstance()));
  }

  /** A deletion carrying the id only. */
  private void sendTombstone(FluxSink<Object> flux, BaseEvent event) {
    try {
      String propertyId = event.getAttributeId();
      if (propertyId == null || propertyId.isBlank()) {
        log.warn(
            "Class {} can't be streamed without an identifier",
            event.getInstance().getClass().getSimpleName());
        return;
      }
      ObjectNode deleteNode = mapper.createObjectNode();
      deleteNode.set(propertyId, mapper.convertValue(event.getInstance().getId(), JsonNode.class));
      sendStreamEvent(flux, event.clone(), deleteNode);
    } catch (Exception e) {
      String simpleName = event.getInstance().getClass().getSimpleName();
      log.warn(String.format("Class %s can't be streamed", simpleName), e);
    }
  }

  private void sendStreamEvent(FluxSink<Object> flux, BaseEvent event, JsonNode instanceData) {
    event.setInstanceData(instanceData);
    ServerSentEvent<BaseEvent> message =
        ServerSentEvent.builder(event).event(EVENT_TYPE_MESSAGE).build();
    flux.next(message);
  }

  private static final String USER_ORGANIZATION_FIELD = "user_organization";
  private static final String USER_TEAMS_FIELD = "user_teams";
  private static final String USER_TAGS_FIELD = "user_tags";
  private static final String USER_COMMUNICATIONS_FIELD = "user_communications";
  private static final String USER_EXERCISE_TEAM_USERS_FIELD = "team_exercises_users";
  private static final String USER_IS_PLAYER_FIELD = "user_is_player";
  private static final String USER_GRANTS_FIELD = "user_grants";
  private static final String USER_HOME_DASHBOARD_FIELD = "user_home_dashboard";
  private static final String USER_PASSWORD_CHANGE_REQUIRED_FIELD = "user_password_change_required";
  // Derived from the user's groups and the roles loaded with them, in the scope of the write.
  private static final List<String> USER_GROUP_DERIVED_FIELDS =
      List.of(
          "user_groups",
          "user_capabilities",
          "user_is_planner",
          "user_is_observer",
          "user_is_manager",
          USER_IS_PLAYER_FIELD,
          "user_is_external",
          "user_is_only_player",
          "user_is_admin_or_bypass",
          "user_is_platform_administrator");

  /**
   * The user as the stream serializes it: the fields that read a lazy collection are not
   * serialized, so the serializer never touches {@code teams}, {@code tags}, {@code communications}
   * nor {@code exerciseTeamUsers}, and a collection that was not loaded is never initialized from
   * the stream thread. {@code user_teams} and {@code user_tags} are rebuilt from the collections
   * when they are loaded, {@code user_is_player} from them, and the other two are never sent: their
   * ids carry no tenant and no screen reads them from the stream. {@code unscopedGroups} is not
   * serialized either.
   *
   * <p>That guarantee stops there: {@code user_organization} is still serialized, and reads {@code
   * organizations}, which the writer of the event loads ({@code User#loadOrganizations}).
   */
  @JsonIgnoreProperties({
    USER_TEAMS_FIELD,
    USER_TAGS_FIELD,
    USER_COMMUNICATIONS_FIELD,
    USER_EXERCISE_TEAM_USERS_FIELD,
    USER_IS_PLAYER_FIELD,
    "unscopedGroups"
  })
  private abstract static class UserStreamMixIn {}

  private static final List<Class<? extends Base>> PLATFORM_ROWS =
      List.of(
          User.class,
          Tenant.class,
          UserEvent.class,
          CatalogConnector.class,
          CatalogConnectorConfiguration.class,
          CatalogConnectorInjectorContract.class);

  private static final EnumSet<ResourceType> RESOURCES_STREAM_EXCLUSION =
      EnumSet.of(
          ResourceType.VULNERABILITY,
          ResourceType.PAYLOAD,
          ResourceType.THREAT_ARSENAL,
          ResourceType.CONNECTOR_INSTANCE_LOG);

  @Async("streamExecutor")
  @TransactionalEventListener
  public void listenDatabaseUpdate(BaseEvent event) {
    if (RESOURCES_STREAM_EXCLUSION.contains(event.getInstance().getResourceType())
        || !event.isListened()) {
      return;
    }
    if (lastUpdate.isBefore(Instant.now().minus(5, ChronoUnit.MINUTES))) {
      List<String> principalIds =
          consumers.values().stream()
              .map(StreamConsumer::principal)
              .map(OpenAEVPrincipal::getId)
              .toList();
      log.info("Stream: {}", streamsSummary(principalIds));
      if (log.isDebugEnabled()) {
        log.debug("Stream users connected: {}", String.join(", ", new TreeSet<>(principalIds)));
      }

      lastUpdate = Instant.now();
    }

    StreamVisibility visibility =
        streamVisibilityService.visibilityOrUnresolved(event, markingTenantOf(event));
    consumers.forEach(
        (key, consumer) -> {
          // Isolated per consumer: one failing delivery must not stop the fan-out to the others.
          try {
            streamDatabaseEvent(consumer, event, visibility);
          } catch (Exception e) {
            log.warn(
                "Failed to stream {} event on {} to user {}",
                event.getType(),
                event.getSchema(),
                consumer.principal().getId(),
                e);
          }
        });
  }

  private void streamDatabaseEvent(
      StreamConsumer consumer, BaseEvent event, StreamVisibility visibility) {
    if (!isVisibleForTenant(event, consumer.tenantId())) {
      return;
    }

    // User-scoped entities (e.g. notifications) are only delivered to their owner,
    // bypassing the capability-based masking below.
    if (event.getInstance() instanceof UserScoped userScoped) {
      if (consumer.principal().getId().equals(userScoped.getOwnerUserId())) {
        sendStreamEvent(consumer.fluxSink(), event);
      }
      return;
    }

    // Resolved from a short-lived cache instead of a DB query per event per consumer,
    // which used to exhaust the connection pool while viewing busy simulations.
    deliver(consumer, consumerRights(consumer), event, visibility);
  }

  /**
   * The consumer's user with its rights read in the tenant of the consumer: the permission checks,
   * the capabilities and grants of the user all read the rights of the user in that tenant. A
   * consumer with no tenant reads them in the default tenant; the stream API names a tenant for
   * every consumer.
   */
  private User consumerRights(StreamConsumer consumer) {
    return permissionService.rightsIn(
        resolveUser(consumer.principal().getId()), consumerTenantOf(consumer));
  }

  private static String consumerTenantOf(StreamConsumer consumer) {
    return consumer.tenantId() != null && !consumer.tenantId().isBlank()
        ? consumer.tenantId()
        : Tenant.DEFAULT_TENANT_UUID;
  }

  private void deliver(
      StreamConsumer consumer, User user, BaseEvent event, StreamVisibility visibility) {
    FluxSink<Object> fluxSink = consumer.fluxSink();
    if (!hasReadPermission(consumer, user, event)) {
      // A consumer that cannot read the entity gets nothing: even an id-only tombstone
      // discloses the id, schema and timing of an unreadable mutation.
      if (isGrantManagedRootDeletion(event)) {
        sendTombstone(fluxSink, event);
      }
      return;
    }
    MarkingCtx clearance =
        visibility.isUnfiltered() ? MarkingCtx.all() : clearanceOf(consumer, user, event);
    if (!visibility.visibleUnder(clearance)) {
      // Above the consumer's clearance: like a READ denial, nothing is sent, not even a
      // tombstone, since the id and timing of a hidden asset are already a disclosure.
      // Accepted disclosure: a deleted row whose parent is gone has no markings left to read,
      // so its tombstone goes to every READ consumer, who may learn its id and deletion time.
      if (DATA_DELETE.equals(event.getType()) && visibility.parentDeleted()) {
        sendTombstone(fluxSink, event);
      }
      return;
    }
    if (event.getInstance().getResourceType() == ResourceType.NOTIFIER
        && !permissionService.hasCapabilityPermission(user, ResourceType.NOTIFIER, Action.READ)) {
      ObjectNode instanceData = mapper.valueToTree(event.getInstance());
      instanceData.putNull("notifier_configuration");
      sendStreamEvent(fluxSink, event.clone(), instanceData);
    } else if (event.getInstance() instanceof User streamedUser) {
      sendStreamEvent(fluxSink, event.clone(), userInTenantOf(consumer, event, streamedUser));
    } else if (visibility.filtersPayload() && !(clearance instanceof MarkingCtx.All)) {
      sendStreamEvent(fluxSink, event.clone(), visibility.payloadFor(clearance));
    } else {
      sendStreamEvent(fluxSink, event);
    }
  }

  /**
   * The user as the consumer's tenant holds it, in a tree of its own: a user is platform-level, so
   * its event is delivered to the consumers of each tenant, and the instance it holds was loaded in
   * the scope of the write.
   *
   * <ul>
   *   <li>{@code user_teams} and {@code user_tags} keep the ids of the consumer's tenant, read from
   *       the entities already loaded, nothing is initialized. The field is left out, so the
   *       consumer keeps what it holds, when a collection or one of its links was not loaded, or
   *       when nothing of its tenant was loaded and the write was made in another tenant.
   *   <li>{@code user_is_player}, for a write made in the consumer's tenant, is true for an admin,
   *       a planner or an observer, as serialized for the consumer's tenant, and otherwise follows
   *       the {@code user_teams} sent: true when it holds an id, false when it is sent empty, left
   *       out when {@code user_teams} is.
   *   <li>{@code user_organization} is left out when the write was made in another tenant, as the
   *       user is only loaded with the organizations of the write.
   *   <li>{@code user_groups}, {@code user_capabilities} and every {@code user_is_*} flag are left
   *       out when the write was made in another tenant: the roles of the groups are loaded in the
   *       scope of the write, which does not read the roles of the consumer's tenant.
   *   <li>{@code user_communications}, {@code team_exercises_users} and {@code unscopedGroups} are
   *       never sent.
   *   <li>{@code user_grants} and {@code user_home_dashboard} hold ids of the tenant that set them,
   *       and only the user reads them: they go to the consumer of that user.
   *   <li>{@code user_password_change_required} goes to the consumer of that user only: it would
   *       tell the others which accounts hold a temporary password.
   * </ul>
   *
   * When the write was made in the consumer's tenant, the groups, capabilities and flags are
   * derived from the rights of the user in the consumer's tenant, which the user is serialized
   * with, and need no trim.
   *
   * <p>When the consumer's tenant is null, the write is never in the consumer's tenant: no id is of
   * its tenant, and {@code user_teams} and {@code user_tags} are left out, not sent empty.
   *
   * <p>A field added to {@code User} is ruled on here, and added to {@code STREAMED_USER_FIELDS} in
   * {@code UserStreamEventConsumerTenantTest}.
   */
  private ObjectNode userInTenantOf(StreamConsumer consumer, BaseEvent event, User user) {
    String consumerTenantId = consumer.tenantId();
    boolean writtenInConsumerTenant =
        consumerTenantId != null && consumerTenantId.equals(event.getTenantId());
    ObjectNode data =
        userStreamMapper()
            .valueToTree(permissionService.rightsIn(user, consumerTenantOf(consumer)));
    putIdsOfTenant(
        data, USER_TEAMS_FIELD, user.getTeams(), consumerTenantId, writtenInConsumerTenant);
    putIdsOfTenant(
        data, USER_TAGS_FIELD, user.getTags(), consumerTenantId, writtenInConsumerTenant);
    putIsPlayer(data);
    if (!writtenInConsumerTenant) {
      data.remove(USER_ORGANIZATION_FIELD);
      data.remove(USER_GROUP_DERIVED_FIELDS);
    }
    if (!consumer.principal().getId().equals(user.getId())) {
      data.remove(USER_GRANTS_FIELD);
      data.remove(USER_HOME_DASHBOARD_FIELD);
      data.remove(USER_PASSWORD_CHANGE_REQUIRED_FIELD);
    }
    return data;
  }

  private ObjectMapper userStreamMapper() {
    ObjectMapper userMapper = userStreamMapper;
    if (userMapper == null) {
      userMapper = mapper.copy().addMixIn(User.class, UserStreamMixIn.class);
      userStreamMapper = userMapper;
    }
    return userMapper;
  }

  private void putIdsOfTenant(
      ObjectNode data,
      String field,
      Collection<? extends Base> links,
      String tenantId,
      boolean writtenInConsumerTenant) {
    if (!Hibernate.isInitialized(links)) {
      return;
    }
    ArrayNode ids = mapper.createArrayNode();
    for (Base link : links) {
      if (!Hibernate.isInitialized(link)) {
        return;
      }
      if (tenantId != null && tenantId.equals(tenantOf(link))) {
        ids.add(link.getId());
      }
    }
    if (!ids.isEmpty() || writtenInConsumerTenant) {
      data.set(field, ids);
    }
  }

  /** The rule of {@code User#isPlayer}, over the flags and the teams as sent to the consumer. */
  private void putIsPlayer(ObjectNode data) {
    if (data.path("user_admin").asBoolean()
        || data.path("user_is_planner").asBoolean()
        || data.path("user_is_observer").asBoolean()) {
      data.set(USER_IS_PLAYER_FIELD, BooleanNode.TRUE);
    } else if (data.has(USER_TEAMS_FIELD)) {
      data.set(USER_IS_PLAYER_FIELD, BooleanNode.valueOf(!data.path(USER_TEAMS_FIELD).isEmpty()));
    }
  }

  /**
   * Delivers massive-operation progress snapshots to the stream consumers of the user who launched
   * the operation (massive operations are per user, never shared). These aggregated events replace
   * the per-entity events suppressed during bulk operations (see {@link
   * io.openaev.context.BulkOperationContext}): the frontend renders a progress indicator from them
   * and refreshes its data once, on the terminal event. The payload carries only counts and an
   * entity label, so no per-resource permission check is needed.
   */
  @Async("streamExecutor")
  @EventListener
  public void listenBulkOperation(BulkOperationMonitor.BulkOperationEvent event) {
    BulkOperationMonitor.BulkOperation operation = event.operation();
    if (operation.userId() == null) {
      // System operations (no launching user) belong to no one's history or stream.
      return;
    }
    ServerSentEvent<BulkOperationMonitor.BulkOperation> message =
        ServerSentEvent.builder(operation).event(EVENT_TYPE_BULK_OPERATION).build();
    consumers.forEach(
        (key, consumer) -> {
          if (!operation.userId().equals(consumer.principal().getId())) {
            return;
          }
          // Defensive tenant check on top of the user scoping, mirroring isVisibleForTenant:
          // tenant-scoped consumers see operations carrying their tenant id. An operation with no
          // tenant spans several tenants of its launcher, so every stream of that user shows it.
          if (operation.tenantId() != null
              && consumer.tenantId() != null
              && !consumer.tenantId().isBlank()
              && !consumer.tenantId().equals(operation.tenantId())) {
            return;
          }
          consumer.fluxSink().next(message);
        });
  }

  /**
   * Delivers a simulation's attack-path version nudge to the consumers allowed to read it (#6647,
   * spec 003). The payload is the notification only ({@code simulation_id}, {@code version}) —
   * every byte of graph data still comes from the per-request delta read, so this listener can
   * never leak state, and a client that misses a nudge is merely stale until its safety-net poll.
   *
   * <p>{@code @TransactionalEventListener} on purpose, unlike {@link #listenBulkOperation}'s plain
   * {@code @EventListener}: delivery must wait for the ingestion commit, or a client fetching on
   * the nudge could read a version lower than the announced one.
   *
   * <p>The gate is explicit, in this order: strict tenant equality (fail closed — a consumer whose
   * tenant cannot be matched gets nothing, deliberately stricter than the bulk-operation clause),
   * then the delta read's own predicate through {@link AttackPathAccessControl#canRead}, resolved
   * via the shared decision cache under its own {@code checkId} so its seed exception can never be
   * replayed by the generic entity path. Calling that predicate rather than re-implementing it is
   * what keeps the nudge's audience equal to the read's, seed simulations included.
   *
   * <p>A bump published with no transaction bound is dropped ({@code fallbackExecution} is false),
   * which is the safe direction: no nudge, and the client converges on its safety-net poll.
   */
  @Async("streamExecutor")
  @TransactionalEventListener
  public void listenAttackPathVersion(AttackPathVersionEvent event) {
    if (event.tenantId() == null) {
      return; // no routing tenant: fail closed rather than broadcast to everyone
    }
    ServerSentEvent<AttackPathVersionEvent> message =
        ServerSentEvent.builder(event).event(EVENT_TYPE_ATTACK_PATH_VERSION).build();
    consumers.forEach(
        (key, consumer) -> {
          if (!event.tenantId().equals(consumer.tenantId())) {
            return;
          }
          // The read check resolves the simulation and the user's grants in the consumer's tenant.
          User user = consumerRights(consumer);
          if (hasReadPermission(
              consumer,
              event.simulationId(),
              ResourceType.SIMULATION,
              CHECK_ATTACK_PATH,
              () -> attackPathAccessControl.canRead(user, event.simulationId()))) {
            consumer.fluxSink().next(message);
          }
        });
  }

  /** The tenant of the row, or null for a row outside the tenant model or a platform row. */
  private static String tenantOf(Base instance) {
    if (instance instanceof TenantBase tenantScoped) {
      return tenantScoped.getTenant() != null ? tenantScoped.getTenant().getId() : null;
    }
    if (instance instanceof DualScopeBase dualScope) {
      return dualScope.getTenant() != null ? dualScope.getTenant().getId() : null;
    }
    if (instance instanceof TenantIdBase tenantIdScoped) {
      return tenantIdScoped.getTenantId();
    }
    return null;
  }

  /**
   * Whether the event goes to a consumer of {@code consumerTenantId}: a row of a tenant goes to the
   * consumers of that tenant, and a platform row ({@link #isPlatformRow}) to the consumers of every
   * tenant. A row with no tenant column (an objective, an expectation, a lessons category) belongs
   * to the tenant of its parent, the tenant it is written in, so it goes to the consumers of the
   * tenant its event carries. That tenant is read without a query: the fan-out runs this check for
   * each consumer of each event. When the event names no tenant the change is made in ({@link
   * BaseEvent#isTenantAttributed()}: a write whose scope holds no tenant or several), such a row
   * goes to the consumers of no tenant.
   *
   * <p>A consumer with no tenant receives the events of every tenant. The stream API names a tenant
   * for every consumer it registers.
   */
  private boolean isVisibleForTenant(BaseEvent event, String consumerTenantId) {
    if (consumerTenantId == null || consumerTenantId.isBlank()) {
      return true;
    }
    if (event.getInstance() instanceof TenantBase tenantScoped) {
      return consumerTenantId.equals(tenantScoped.getTenant().getId());
    }
    if (event.getInstance() instanceof DualScopeBase dualScope) {
      Tenant tenant = dualScope.getTenant();
      return tenant != null && consumerTenantId.equals(tenant.getId());
    }
    // Connectors (Collector / Injector / Executor) are TenantIdBase, not TenantBase:
    // without this branch their create/ping events leaked to every tenant's stream,
    // causing the connector card to flicker in/out (appearing only on each ping).
    if (event.getInstance() instanceof TenantIdBase tenantIdScoped) {
      return consumerTenantId.equals(tenantIdScoped.getTenantId());
    }
    if (isPlatformRow(event.getInstance())) {
      return true;
    }
    return event.isTenantAttributed() && consumerTenantId.equals(event.getTenantId());
  }

  /**
   * A row of the platform, which belongs to no tenant: a user (delivered with the fields of each
   * consumer's tenant, {@link #userInTenantOf}), a tenant, a user event, the shared connector
   * catalogue, or a row of one user, which goes to that user alone.
   */
  private static boolean isPlatformRow(Base instance) {
    return instance instanceof UserScoped
        || PLATFORM_ROWS.stream().anyMatch(type -> type.isInstance(instance));
  }

  /**
   * @param tenantId the tenant whose events the consumer receives, and in which its rights are read
   */
  public Flux<Object> makeDataFlux(String sessionId, String tenantId) {
    // The state of an overflow belongs to one subscription.
    return Flux.defer(
        () -> {
          Sinks.One<Boolean> closeNow = Sinks.one();
          // A subscriber that requests nothing receives no queued event, so the end is signalled
          // here at once, not after the queue drains.
          return boundedDataFlux(sessionId, tenantId, closeNow).takeUntilOther(closeNow.asMono());
        });
  }

  // The queue of a subscriber that requests nothing is bounded. Beyond the bound the data ends
  // normally and signals closeNow: the source is cancelled and frees its registry entry, and the
  // client reconnects and reloads, as it does when the per-session cap closes a stream. Below the
  // bound every event is delivered. The caller ends its own response on closeNow.
  private Flux<Object> boundedDataFlux(
      String sessionId, String tenantId, Sinks.One<Boolean> closeNow) {
    OpenAEVPrincipal principal = currentUser();
    AtomicBoolean overflowed = new AtomicBoolean();
    return createDataFlux(sessionId, tenantId, principal)
        .onBackpressureBuffer(
            bufferSize,
            dropped -> {
              overflowed.set(true);
              closeNow.tryEmitValue(Boolean.TRUE);
              log.warn(
                  "Stream closed: more than {} events queued for user {} on tenant {}",
                  bufferSize,
                  principal.getId(),
                  tenantId);
            },
            BufferOverflowStrategy.ERROR)
        .onErrorResume(error -> overflowed.get(), error -> Flux.empty());
  }

  private Flux<Object> createDataFlux(
      String sessionId, String tenantId, OpenAEVPrincipal principal) {
    Objects.requireNonNull(tenantId, "tenantId must not be null");
    return Flux.create(
        fluxSinkConsumer -> {
          StreamConsumer consumer = new StreamConsumer(principal, tenantId, fluxSinkConsumer);
          // One key per stream, not per session: the tabs of a browser share one session cookie,
          // and a stream keyed by session alone would replace the one another tab still reads.
          String key = sessionId + "/" + streamSequence.incrementAndGet();
          consumers.put(key, consumer);
          // Registered after the put: a client already gone runs it at once, and it must find the
          // entry to remove. The stream never ends on its own: a client leaving cancels it
          // instead of terminating it, so the cleanup must run on dispose.
          fluxSinkConsumer.onDispose(() -> removeConsumer(key, consumer));
          closeOldestStreamsBeyondCap(sessionId, tenantId);
        });
  }

  /**
   * Completes the oldest streams of a session on one tenant beyond {@link
   * #MAX_STREAMS_PER_SESSION}: a browser keeps one stream per tenant, so the tenants are counted
   * apart. Completing ends the whole response (see {@link #makeStream}) and runs the cleanup; a
   * client still reading it reconnects. Two connections racing may close one stream too many:
   * harmless, it reconnects.
   */
  private void closeOldestStreamsBeyondCap(String sessionId, String tenantId) {
    List<Map.Entry<String, StreamConsumer>> streams =
        consumers.entrySet().stream()
            .filter(entry -> sessionId.equals(sessionOf(entry.getKey())))
            .filter(entry -> tenantId.equals(entry.getValue().tenantId()))
            .sorted(Comparator.comparingLong(entry -> sequenceOf(entry.getKey())))
            .toList();
    for (int i = 0; i < streams.size() - MAX_STREAMS_PER_SESSION; i++) {
      Map.Entry<String, StreamConsumer> oldest = streams.get(i);
      // Out of the fan-out and of the count at once: a client that stopped reading would only
      // complete once its buffer drains, which may never happen.
      consumers.remove(oldest.getKey(), oldest.getValue());
      oldest.getValue().fluxSink().complete();
    }
  }

  // Null for a key not made by makeDataFlux, so it is never counted against a session.
  private static String sessionOf(String key) {
    int separator = key.lastIndexOf('/');
    return separator < 0 ? null : key.substring(0, separator);
  }

  private static long sequenceOf(String key) {
    return Long.parseLong(key.substring(key.lastIndexOf('/') + 1));
  }

  private void removeConsumer(String key, StreamConsumer consumer) {
    // Each stream has its own key and is disposed once, so nothing else can hold this entry.
    consumers.remove(key);
    // Drop the cached user once the principal has no stream left open.
    String principalId = consumer.principal().getId();
    if (consumers.values().stream().noneMatch(c -> principalId.equals(c.principal().getId()))) {
      userCache.remove(principalId);
    }
  }

  /**
   * The stream a client reads: the database events of its tenant, plus a ping every second. The
   * pings end with the events, so closing the data stream (the per-session cap) closes the whole
   * response and the client reconnects, instead of a stream kept alive by pings alone.
   */
  public Flux<Object> makeStream(String sessionId, String tenantId) {
    return Flux.defer(
        () -> {
          Sinks.One<Boolean> closeNow = Sinks.one();
          // The operators in front of the response can hold a completion while the client requests
          // nothing, so the bound ends the final flux itself: the cancel reaches the source and
          // whatever the response registered is released at once.
          return boundedDataFlux(sessionId, tenantId, closeNow)
              .publish(
                  data ->
                      Flux.merge(
                          data,
                          makePingFlux().takeUntilOther(data.then().thenReturn(Boolean.TRUE))))
              .takeUntilOther(closeNow.asMono());
        });
  }

  /**
   * The stream of a route: the events of the route's tenant, plus the ping (see {@link
   * #makeStream}). The route without a tenant streams the default tenant, whatever {@code
   * X-Tenant-Ids} names. A caller who is not a member of that tenant (a caller of no tenant, or a
   * member of other tenants only) gets the ping the front waits for, and no event of any tenant.
   *
   * <p>The caller's permit is taken here, before the flux is handed to the framework, which commits
   * the response at that point. Every open stream counts, the ping-only ones included, and the
   * permit is given back when the stream ends or when building it fails.
   *
   * @param principalId the caller
   * @param sessionId the key the caller's streams are counted under, see {@link #makeDataFlux}
   * @param routeTenantId the tenant of the route, {@code null} on the route without a tenant
   * @throws TooManyStreamsException when the caller holds the most streams it may open
   */
  public Flux<Object> makeStreamOfRoute(
      String principalId, String sessionId, String routeTenantId) {
    StreamPermits.Permit permit = streamPermits.acquire(principalId);
    try {
      return permit.releasedWhenDone(makeStreamOfTenant(principalId, sessionId, routeTenantId));
    } catch (RuntimeException e) {
      permit.release();
      throw e;
    }
  }

  private Flux<Object> makeStreamOfTenant(
      String principalId, String sessionId, String routeTenantId) {
    String tenantId = routeTenantId != null ? routeTenantId : Tenant.DEFAULT_TENANT_UUID;
    if (!permissionService.isMemberOfTenant(principalId, tenantId)) {
      return makePingFlux();
    }
    return makeStream(sessionId, tenantId);
  }

  /** The streams the event fan-out reaches; a stream that ended is not among them. */
  int countRegisteredStreams() {
    return consumers.size();
  }

  /**
   * Counts for the periodic log: streams, distinct users, and the most streams one user holds,
   * which shows a user opening many streams without printing one id per stream.
   */
  static String streamsSummary(List<String> principalIds) {
    Map<String, Long> streamsPerUser =
        principalIds.stream().collect(Collectors.groupingBy(id -> id, Collectors.counting()));
    long largest = streamsPerUser.values().stream().mapToLong(Long::longValue).max().orElse(0);
    return principalIds.size()
        + " streams open for "
        + streamsPerUser.size()
        + " users, at most "
        + largest
        + " for one user";
  }

  public Flux<Object> makePingFlux() {
    return Flux.interval(Duration.ofSeconds(1))
        .map(l -> ServerSentEvent.builder(now().getEpochSecond()).event(EVENT_TYPE_PING).build());
  }
}
