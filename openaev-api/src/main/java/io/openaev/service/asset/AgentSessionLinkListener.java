package io.openaev.service.asset;

import io.openaev.api.asset.AgentSessionLinkService;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/** Links the reported account to the endpoint once the registration is committed. */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentSessionLinkListener {

  private final AgentSessionLinkService agentSessionLinkService;
  private final TenantScopedTransaction tenantTx;

  // After commit, in its own transaction: the link is optional and never fails a registration.
  @TransactionalEventListener
  public void onAgentSessionReported(AgentSessionReported event) {
    try {
      tenantTx.executeNew(
          TxCtx.forTenant(event.tenantId()),
          () -> {
            agentSessionLinkService.recordSession(
                event.tenantId(), event.endpointId(), event.account(), event.seenAt());
          });
    } catch (RuntimeException e) {
      log.warn("Session link not recorded for endpoint {}", event.endpointId(), e);
    }
  }
}
