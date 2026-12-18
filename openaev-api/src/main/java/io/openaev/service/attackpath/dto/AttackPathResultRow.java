package io.openaev.service.attackpath.dto;

/**
 * One execution of a simulation's Attack Path, as the results export writes it. Secrets are already
 * masked and the terminal output already truncated.
 */
public record AttackPathResultRow(
    int stepOrder,
    String targetedAsset,
    String assetCriticality,
    String chokepoint,
    String actionId,
    String actionName,
    String command,
    String result,
    int findingsProduced,
    String terminalOutput,
    String errorMessage,
    String agentExecutor,
    String remediationNote,
    String startTime,
    String endTime,
    Long durationMs) {}
