package io.openaev.database.raw;

import java.util.List;

/**
 * Read projection of an INPUT {@code workflow_state_entries} row (ADR-011): key, value and the
 * marking the value was produced under.
 */
public interface RawWorkflowStateInput {

  String getEntryKey();

  String getEntryValue();

  /** The marking paths of the value, as lists of marking ids; null when it is unmarked. */
  List<List<String>> getMarkingPaths();
}
