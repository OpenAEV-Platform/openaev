package io.openaev.api.attackpath;

import static io.openaev.utils.CsvExportUtils.neutralizeFormula;

import io.openaev.service.attackpath.dto.AttackPathResultRow;

public final class AttackPathResultsMapper {

  public static final String[] HEADER = {
    "Step Order",
    "Targeted Asset",
    "Asset Criticality",
    "Chokepoint",
    "Action ID",
    "Action Name",
    "Command/Payload",
    "Result",
    "Findings Produced",
    "Terminal Output",
    "Error Message",
    "Agent/Executor",
    "Remediation Note",
    "Start Time",
    "End Time",
    "Duration (ms)"
  };

  private AttackPathResultsMapper() {}

  public static String[] toCsvLine(AttackPathResultRow row) {
    return new String[] {
      String.valueOf(row.stepOrder()),
      text(row.targetedAsset()),
      text(row.assetCriticality()),
      text(row.chokepoint()),
      text(row.actionId()),
      text(row.actionName()),
      text(row.command()),
      text(row.result()),
      String.valueOf(row.findingsProduced()),
      text(row.terminalOutput()),
      text(row.errorMessage()),
      text(row.agentExecutor()),
      text(row.remediationNote()),
      text(row.startTime()),
      text(row.endTime()),
      row.durationMs() == null ? "" : String.valueOf(row.durationMs())
    };
  }

  private static String text(String value) {
    return value == null ? "" : neutralizeFormula(value);
  }
}
