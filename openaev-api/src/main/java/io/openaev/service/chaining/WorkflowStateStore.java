package io.openaev.service.chaining;

import io.openaev.database.model.MarkingPaths;
import io.openaev.database.model.Step;
import io.openaev.database.model.Workflow;
import io.openaev.database.model.WorkflowStateEntries;
import io.openaev.database.raw.RawWorkflowStateEntry;
import io.openaev.database.raw.RawWorkflowStateInput;
import io.openaev.database.repository.WorkflowStateEntryRepository;
import io.openaev.database.repository.WorkflowStateRepository;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Persistence of the chaining engine execution state (ADR-011): one {@code workflow_states} row per
 * global/local state, and one {@code workflow_state_entries} row per input value, correlated-tuple
 * field and execution hash.
 *
 * <p>This is the only component aware of the row layout. Callers exchange {@link
 * WorkflowStateEntries} objects with it: deltas to append on the write side, views restricted to
 * the keys they need on the read side. Writes never read the existing state, and their cost does
 * not depend on the state size.
 */
@Component
@RequiredArgsConstructor
public class WorkflowStateStore {

  private final WorkflowStateRepository workflowStateRepository;
  private final WorkflowStateEntryRepository workflowStateEntryRepository;

  // -- States ------------------------------------------------------------------------------------

  /** Id of the global state of a run, if it exists. */
  public Optional<String> findGlobalStateId(String workflowRunId) {
    return workflowStateRepository.findGlobalStateId(workflowRunId);
  }

  /** Id of the local state of a step template in a run, if it exists. */
  public Optional<String> findLocalStateId(String stepTemplateId, String workflowRunId) {
    return workflowStateRepository.findLocalStateId(stepTemplateId, workflowRunId);
  }

  /** Id of the global state of a run, created atomically if missing. */
  public String getOrCreateGlobalStateId(Workflow workflowRun) {
    return findGlobalStateId(workflowRun.getId())
        .orElseGet(
            () -> {
              workflowStateRepository.insertGlobalStateIfAbsent(
                  UUID.randomUUID().toString(), workflowRun.getId());
              return findGlobalStateId(workflowRun.getId())
                  .orElseThrow(
                      () ->
                          new IllegalStateException(
                              "Global state of workflow run "
                                  + workflowRun.getId()
                                  + " not found after insert-or-ignore"));
            });
  }

  /** Id of the local state of a step template in a run, created atomically if missing. */
  public String getOrCreateLocalStateId(Step stepTemplate, Workflow workflowRun) {
    return findLocalStateId(stepTemplate.getId(), workflowRun.getId())
        .orElseGet(
            () -> {
              workflowStateRepository.insertLocalStateIfAbsent(
                  UUID.randomUUID().toString(), workflowRun.getId(), stepTemplate.getId());
              return findLocalStateId(stepTemplate.getId(), workflowRun.getId())
                  .orElseThrow(
                      () ->
                          new IllegalStateException(
                              "Local state of step template "
                                  + stepTemplate.getId()
                                  + " in workflow run "
                                  + workflowRun.getId()
                                  + " not found after insert-or-ignore"));
            });
  }

  /** Deletes every state of the runs of a simulation (entries are removed by cascade). */
  public int deleteAllBySimulationId(String simulationId) {
    return workflowStateRepository.deleteAllBySimulationId(simulationId);
  }

  // -- Writes ------------------------------------------------------------------------------------

  /**
   * Appends the inputs and correlated tuples of {@code delta} to a state. Entries already stored
   * are ignored (database-level deduplication); the hashes of {@code delta} are not written, see
   * {@link #commitExecutionHashes}.
   */
  public void append(String stateId, WorkflowStateEntries delta) {
    InputRows inputs = inputRows(delta);
    if (!inputs.isEmpty()) {
      workflowStateEntryRepository.insertInputs(stateId, inputs.keys(), inputs.values());
    }
    CorrelatedRows correlated = correlatedRows(delta);
    if (!correlated.isEmpty()) {
      workflowStateEntryRepository.insertCorrelated(
          stateId, correlated.keys(), correlated.values(), correlated.hashes(), correlated.types());
    }
  }

  /**
   * Same as {@link #append(String, WorkflowStateEntries)}, stamping {@code marking} on every entry
   * of {@code delta}. An entry already stored merges it into its own (ADR-027): a value found again
   * by an unmarked, less restricted or differently restricted producer becomes visible to the
   * readers of that producer.
   */
  public void append(String stateId, WorkflowStateEntries delta, MarkingPaths marking) {
    String markings = ChainingMarkings.toJsonArray(marking);
    InputRows inputs = inputRows(delta);
    if (!inputs.isEmpty()) {
      workflowStateEntryRepository.insertMarkedInputs(
          stateId, inputs.keys(), inputs.values(), markings);
    }
    CorrelatedRows correlated = correlatedRows(delta);
    if (!correlated.isEmpty()) {
      workflowStateEntryRepository.insertMarkedCorrelated(
          stateId,
          correlated.keys(),
          correlated.values(),
          correlated.hashes(),
          correlated.types(),
          markings);
    }
    mergeMarking(stateId, inputs, correlated, markings);
  }

  /**
   * Merges {@code marking} into the marking of the entries of {@code delta} already stored in a
   * state (ADR-027). Nothing is inserted: an entry the state does not hold stays out of it.
   */
  public void mergeMarking(String stateId, WorkflowStateEntries delta, MarkingPaths marking) {
    mergeMarking(
        stateId, inputRows(delta), correlatedRows(delta), ChainingMarkings.toJsonArray(marking));
  }

  private void mergeMarking(
      String stateId, InputRows inputs, CorrelatedRows correlated, String markings) {
    if (!inputs.isEmpty()) {
      workflowStateEntryRepository.mergeMarkingOfInputs(
          stateId, inputs.keys(), inputs.values(), markings);
    }
    if (!correlated.isEmpty()) {
      workflowStateEntryRepository.mergeMarkingOfCorrelated(
          stateId, correlated.keys(), correlated.values(), correlated.hashes(), markings);
    }
  }

  /** The INPUT rows of a delta, as parallel arrays: {@code keys[i]} = {@code values[i]}. */
  private record InputRows(String[] keys, String[] values) {
    boolean isEmpty() {
      return keys.length == 0;
    }
  }

  /** The CORRELATED rows of a delta, one per tuple field, as parallel arrays. */
  private record CorrelatedRows(String[] keys, String[] values, String[] hashes, String[] types) {
    boolean isEmpty() {
      return keys.length == 0;
    }
  }

  private static InputRows inputRows(WorkflowStateEntries delta) {
    List<String> keys = new ArrayList<>();
    List<String> values = new ArrayList<>();
    List<WorkflowStateEntries.Input> inputs = delta.getInputs();
    if (inputs != null) {
      for (WorkflowStateEntries.Input input : inputs) {
        if (input.getKey() == null || input.getValues() == null) {
          continue;
        }
        for (String value : new LinkedHashSet<>(input.getValues())) {
          if (value != null) {
            keys.add(input.getKey());
            values.add(value);
          }
        }
      }
    }
    return new InputRows(keys.toArray(String[]::new), values.toArray(String[]::new));
  }

  private static CorrelatedRows correlatedRows(WorkflowStateEntries delta) {
    List<String> keys = new ArrayList<>();
    List<String> values = new ArrayList<>();
    List<String> hashes = new ArrayList<>();
    List<String> types = new ArrayList<>();
    // Each field once, even when the same tuple is in the delta twice.
    Set<List<String>> seenFields = new HashSet<>();
    List<WorkflowStateEntries.Correlated> tuples = delta.getCorrelated();
    if (tuples != null) {
      for (WorkflowStateEntries.Correlated tuple : tuples) {
        if (tuple.getValues() == null) {
          continue;
        }
        List<WorkflowStateEntries.Pair> pairs =
            tuple.getValues().stream()
                .filter(pair -> pair.key() != null && pair.value() != null)
                .toList();
        if (pairs.isEmpty()) {
          continue;
        }
        // Must stay consistent with the hash computed by the JSONB conversion migration.
        String hash = ChainingHashUtils.hashTuple(pairs);
        for (WorkflowStateEntries.Pair pair : pairs) {
          if (!seenFields.add(List.of(hash, pair.key(), pair.value()))) {
            continue;
          }
          keys.add(pair.key());
          values.add(pair.value());
          hashes.add(hash);
          types.add(tuple.getType());
        }
      }
    }
    return new CorrelatedRows(
        keys.toArray(String[]::new),
        values.toArray(String[]::new),
        hashes.toArray(String[]::new),
        types.toArray(String[]::new));
  }

  /**
   * Commits execution hashes and returns the ones actually inserted (anti-replay guard): a hash
   * already committed, including by a concurrent transaction, is not returned.
   */
  public Set<String> commitExecutionHashes(String stateId, Collection<String> hashes) {
    String[] distinct = hashes.stream().filter(Objects::nonNull).distinct().toArray(String[]::new);
    if (distinct.length == 0) {
      return Set.of();
    }
    return new LinkedHashSet<>(
        workflowStateEntryRepository.insertExecutionHashes(stateId, distinct));
  }

  /** Deletes the committed execution hashes of a state. */
  public void clearExecutionHashes(String stateId) {
    workflowStateEntryRepository.deleteExecutionHashes(stateId);
  }

  // -- Reads -------------------------------------------------------------------------------------

  /**
   * Builds a view of a state restricted to {@code keys}: the input values of these keys and, when
   * {@code withCorrelated} is set, every correlated tuple holding at least one of them (with all
   * its fields). Execution hashes are loaded only when {@code withHashes} is set. Each part costs
   * its own queries, so callers ask only for what they read.
   */
  public WorkflowStateEntries load(
      String stateId, Collection<String> keys, boolean withCorrelated, boolean withHashes) {
    WorkflowStateEntries view = WorkflowStateEntries.empty();
    if (keys != null && !keys.isEmpty()) {
      Set<String> distinctKeys = new HashSet<>(keys);
      for (RawWorkflowStateInput row :
          workflowStateEntryRepository.findInputs(stateId, distinctKeys)) {
        view.getInputByKey(row.getEntryKey()).getValues().add(row.getEntryValue());
        view.putMarking(
            row.getEntryKey(),
            row.getEntryValue(),
            ChainingMarkings.fromStoredPaths(row.getMarkingPaths()));
      }
      if (withCorrelated) {
        List<String> candidateHashes =
            workflowStateEntryRepository.findCorrelationHashesHoldingKeys(stateId, distinctKeys);
        if (!candidateHashes.isEmpty()) {
          List<RawWorkflowStateEntry> rows =
              workflowStateEntryRepository.findCorrelatedByHashes(
                  stateId, candidateHashes.toArray(String[]::new));
          // A tuple keeps its own marking: merged into its values' input entries, a RED tuple
          // would raise back a value a GREEN producer lowered.
          view.getCorrelated().addAll(toTuples(rows));
        }
      }
    }
    if (withHashes) {
      view.getHashExecution().addAll(loadExecutionHashes(stateId));
    }
    return view;
  }

  /** Committed execution hashes of a state. */
  public Set<String> loadExecutionHashes(String stateId) {
    return new HashSet<>(workflowStateEntryRepository.findExecutionHashes(stateId));
  }

  /** Input values of a state for the given keys. */
  public Set<String> loadInputValues(String stateId, Collection<String> keys) {
    if (keys == null || keys.isEmpty()) {
      return Set.of();
    }
    Set<String> values = new LinkedHashSet<>();
    for (RawWorkflowStateInput row :
        workflowStateEntryRepository.findInputs(stateId, new HashSet<>(keys))) {
      values.add(row.getEntryValue());
    }
    return values;
  }

  private static List<WorkflowStateEntries.Correlated> toTuples(List<RawWorkflowStateEntry> rows) {
    Map<String, WorkflowStateEntries.Correlated> byHash = new LinkedHashMap<>();
    for (RawWorkflowStateEntry row : rows) {
      WorkflowStateEntries.Correlated tuple =
          byHash.computeIfAbsent(
              row.getCorrelationHash(),
              hash ->
                  new WorkflowStateEntries.Correlated(new HashSet<>(), row.getCorrelationType()));
      tuple.getValues().add(new WorkflowStateEntries.Pair(row.getEntryKey(), row.getEntryValue()));
      // Every field of a tuple holds the tuple's marking; should two ever differ, all of them are
      // required rather than the lowest.
      MarkingPaths marking = ChainingMarkings.fromJsonArray(row.getMarkingPaths());
      if (tuple.getValues().size() == 1) {
        tuple.setMarking(marking);
      } else if (!marking.equals(tuple.getMarking())) {
        tuple.setMarking(tuple.getMarking().and(marking));
      }
    }
    return new ArrayList<>(byHash.values());
  }
}
