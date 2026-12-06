package io.openaev.database.raw;

/**
 * Read projection of an INPUT {@code workflow_state_entries} row (ADR-011): key, value and the
 * marking the value was produced under.
 */
public interface RawWorkflowStateInput {

  String getEntryKey();

  String getEntryValue();

  /** Null when the value is unmarked. */
  String[] getMarkingIds();
}
