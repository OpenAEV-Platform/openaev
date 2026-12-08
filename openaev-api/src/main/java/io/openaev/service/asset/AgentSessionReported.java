package io.openaev.service.asset;

import java.time.Instant;

/** An agent registered on an endpoint, running as {@code account}. */
public record AgentSessionReported(
    String tenantId, String endpointId, String account, Instant seenAt) {}
