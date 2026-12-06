package io.openaev.rest.stream;

import static io.openaev.config.SessionHelper.currentUser;
import static io.openaev.config.TenantUriUtils.TENANT_ID_PATH_VARIABLE;
import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;
import static io.openaev.service.StreamService.X_ACCEL_BUFFERING;

import io.openaev.annotation.NoTenantScope;
import io.openaev.aop.AccessControl;
import io.openaev.config.OpenToCallerOfNoTenant;
import io.openaev.config.cache.TenantMembershipCacheManager;
import io.openaev.database.model.Tenant;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.service.StreamService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

@RestController
@Slf4j
@RequiredArgsConstructor
@EnableAsync
public class StreamApi extends RestBehavior {

  public static final String STREAM_URI = "/api/stream";
  public static final String TENANT_STREAM_URI = TENANT_PREFIX + "/stream";

  private final StreamService streamService;
  private final TenantMembershipCacheManager tenantMembershipCacheManager;
  private final StreamPermits streamPermits;

  /** Create a flux for current user & session */
  @GetMapping(
      path = {STREAM_URI, TENANT_STREAM_URI},
      produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  // The stream multiplexes every event of the tenant, so no single capability can gate the
  // subscription: a subscriber legitimately needs it for any resource it is entitled to read.
  // Authorisation happens per event instead, in listenDatabaseUpdate, which resolves the resource
  // governing each event and checks it against the consumer before the event is sent.
  @AccessControl(skipRBAC = true)
  @NoTenantScope
  // No TxCtx here on purpose: propagation = NEVER guarantees no transaction is ever active for
  // this method, so TenantScopeTransactionAspect's set_config(..., true) would have no
  // transaction to scope (a silent no-op at best). The method also touches no v2-active table -
  // it only merges in-memory event fluxes - so there is nothing here that needs scoping.
  // TenantInterceptor passes a caller of no tenant on this marker only: the method answers it with
  // the ping alone, and the membership of the route bounds every other caller.
  @OpenToCallerOfNoTenant
  @Transactional(
      propagation = Propagation.NEVER) // Don't start a transaction for the stream, it will be async
  public ResponseEntity<Flux<Object>> streamFlux(
      @PathVariable(name = TENANT_ID_PATH_VARIABLE, required = false) String tenantId,
      HttpServletRequest request) {
    // Taken before the flux is handed to the framework, which commits the response at that point,
    // so a refusal has to be raised here. Every open stream counts, the ping-only ones included.
    StreamPermits.Permit permit = streamPermits.acquire(currentUser().getId());
    try {
      // On both routes, a caller of no tenant gets the ping the front waits for, and no event of
      // any tenant, the default one included.
      if (tenantMembershipCacheManager.findTenantIdsByUserId(currentUser().getId()).isEmpty()) {
        return stream(permit.releasedWhenDone(streamService.makePingFlux()));
      }
      // The tenant of the route, whose membership TenantInterceptor checks before this method. The
      // route without a tenant streams the default tenant, whatever X-Tenant-Ids names.
      String consumerTenantId = tenantId != null ? tenantId : Tenant.DEFAULT_TENANT_UUID;
      // The database events of the tenant, plus the ping (see StreamService#makeStream).
      return stream(
          permit.releasedWhenDone(streamService.makeStream(sessionKey(request), consumerTenantId)));
    } catch (RuntimeException e) {
      permit.release();
      throw e;
    }
  }

  // A request with no session (an API token client) gets a key of its own and creates no session,
  // so no other stream shares it.
  private String sessionKey(HttpServletRequest request) {
    HttpSession session = request.getSession(false);
    return session != null ? session.getId() : "request-" + UUID.randomUUID();
  }

  private static ResponseEntity<Flux<Object>> stream(Flux<Object> flux) {
    return ResponseEntity.ok()
        .header(HttpHeaders.CACHE_CONTROL, "no-cache")
        .header(X_ACCEL_BUFFERING, "no")
        .body(flux);
  }
}
