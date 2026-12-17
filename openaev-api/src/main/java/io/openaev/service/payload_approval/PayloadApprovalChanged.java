package io.openaev.service.payload_approval;

/**
 * A version started waiting for approval, or was rejected. {@code wasApproved} when an approver
 * took back an approval: the injects still on the version can no longer run.
 */
public record PayloadApprovalChanged(
    String tenantId, String payloadId, boolean rejected, boolean wasApproved, String reason) {}
