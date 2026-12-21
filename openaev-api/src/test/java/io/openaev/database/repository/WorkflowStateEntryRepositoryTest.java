package io.openaev.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.openaev.IntegrationTest;
import io.openaev.database.model.*;
import io.openaev.database.model.WorkflowStateEntry.EntryType;
import io.openaev.database.raw.RawWorkflowStateEntry;
import io.openaev.database.raw.RawWorkflowStateInput;
import io.openaev.service.chaining.ChainingMarkings;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.WorkflowFixture;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.WorkflowComposer;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Transactional;

/**
 * Repository tests (ADR-011) for {@link WorkflowStateEntryRepository}: the per-entry-type
 * deduplication enforced by the partial unique indexes of {@code workflow_state_entries}, the
 * key-restricted reads, and the insert-or-ignore writes.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@DisplayName("WorkflowStateEntryRepository")
class WorkflowStateEntryRepositoryTest extends IntegrationTest {

  @Autowired private WorkflowComposer workflowComposer;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private WorkflowStateRepository workflowStateRepository;
  @Autowired private WorkflowStateEntryRepository workflowStateEntryRepository;
  @Autowired private EntityManager entityManager;

  private static final String CORRELATION_HASH = "0123456789abcdef0123456789abcdef";
  private static final String OTHER_CORRELATION_HASH = "fedcba9876543210fedcba9876543210";

  private WorkflowState workflowState;

  @BeforeEach
  void setUp() {
    workflowState = newState();
  }

  private WorkflowState newState() {
    Workflow workflow =
        workflowComposer
            .forWorkflow(WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN))
            .withSimulation(exerciseComposer.forExercise(ExerciseFixture.createDefaultExercise()))
            .persist()
            .get();
    WorkflowState state = new WorkflowState();
    state.setWorkflowExecution(workflow);
    return workflowStateRepository.save(state);
  }

  private WorkflowStateEntry entry(EntryType type, String key, String value) {
    return entry(workflowState, type, key, value, null);
  }

  private WorkflowStateEntry entry(
      WorkflowState state, EntryType type, String key, String value, String hash) {
    WorkflowStateEntry e = new WorkflowStateEntry();
    e.setWorkflowState(state);
    e.setEntryType(type);
    e.setEntryKey(key);
    e.setEntryValue(value);
    if (hash != null) {
      e.setCorrelationHash(hash);
      e.setCorrelationType("PortsScan");
    }
    return workflowStateEntryRepository.saveAndFlush(e);
  }

  private static List<String> values(List<? extends RawWorkflowStateInput> rows) {
    return rows.stream().map(RawWorkflowStateInput::getEntryValue).toList();
  }

  @Nested
  @DisplayName("per-type deduplication (partial unique indexes)")
  class Deduplication {

    @Test
    @DisplayName("two correlated tuples sharing a field value are both fully stored")
    void given_tuplesSharingAValue_should_storeBothTuples() {
      // Arrange — {IPv4=10.0.0.1, Port=80} and {IPv4=10.0.0.1, Port=443}
      entry(workflowState, EntryType.CORRELATED, "IPv4", "10.0.0.1", CORRELATION_HASH);
      entry(workflowState, EntryType.CORRELATED, "Port", "80", CORRELATION_HASH);

      // Act
      entry(workflowState, EntryType.CORRELATED, "IPv4", "10.0.0.1", OTHER_CORRELATION_HASH);
      entry(workflowState, EntryType.CORRELATED, "Port", "443", OTHER_CORRELATION_HASH);

      // Assert
      assertThat(
              workflowStateEntryRepository.findCorrelatedByHashes(
                  workflowState.getId(), new String[] {CORRELATION_HASH, OTHER_CORRELATION_HASH}))
          .hasSize(4);
    }

    @Test
    @DisplayName("a same value may exist as INPUT and as a CORRELATED field")
    void given_sameValueAsInputAndTupleField_should_storeBoth() {
      // Arrange
      entry(EntryType.INPUT, "IPv4", "10.0.0.1");

      // Act
      entry(workflowState, EntryType.CORRELATED, "IPv4", "10.0.0.1", CORRELATION_HASH);

      // Assert
      assertThat(
              values(
                  workflowStateEntryRepository.findInputs(workflowState.getId(), Set.of("IPv4"))))
          .containsExactly("10.0.0.1");
      assertThat(
              workflowStateEntryRepository.findCorrelationHashesHoldingKeys(
                  workflowState.getId(), Set.of("IPv4")))
          .containsExactly(CORRELATION_HASH);
    }

    @Test
    @DisplayName("a duplicate INPUT value is rejected by uq_wse_input")
    void given_duplicateInput_should_beRejected() {
      // Arrange
      entry(EntryType.INPUT, "IPv4", "10.0.0.1");

      // Act + Assert
      assertThatThrownBy(() -> entry(EntryType.INPUT, "IPv4", "10.0.0.1"))
          .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("a duplicate execution hash is rejected by uq_wse_hash")
    void given_duplicateExecutionHash_should_beRejected() {
      // Arrange
      entry(EntryType.HASH_EXECUTION, "HASH_EXECUTION", CORRELATION_HASH);

      // Act + Assert
      assertThatThrownBy(() -> entry(EntryType.HASH_EXECUTION, "HASH_EXECUTION", CORRELATION_HASH))
          .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("a duplicate field within the same tuple is rejected by uq_wse_correlated")
    void given_duplicateTupleField_should_beRejected() {
      // Arrange
      entry(workflowState, EntryType.CORRELATED, "IPv4", "10.0.0.1", CORRELATION_HASH);

      // Act + Assert
      assertThatThrownBy(
              () ->
                  entry(workflowState, EntryType.CORRELATED, "IPv4", "10.0.0.1", CORRELATION_HASH))
          .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("values larger than the B-tree row size limit can be stored and deduplicated")
    void given_valueLargerThanBtreeLimit_should_beIndexedAndDeduplicated() {
      // Arrange — incompressible (random hex) so the raw value would exceed the limit even after
      // the inline compression Postgres applies to index entries
      StringBuilder sb = new StringBuilder();
      Random random = new Random(42);
      while (sb.length() < 10_000) {
        sb.append(Long.toHexString(random.nextLong()));
      }
      String largeValue = sb.toString();

      // Act
      entry(EntryType.INPUT, "Text", largeValue);

      // Assert
      assertThat(
              values(
                  workflowStateEntryRepository.findInputs(workflowState.getId(), Set.of("Text"))))
          .containsExactly(largeValue);
      assertThatThrownBy(() -> entry(EntryType.INPUT, "Text", largeValue))
          .isInstanceOf(DataIntegrityViolationException.class);
    }
  }

  @Nested
  @DisplayName("reads")
  class Reads {

    @Test
    @DisplayName("findInputs returns the INPUT values of the requested keys only")
    void given_inputsOfSeveralKeys_should_returnOnlyTheRequestedKeys() {
      // Arrange
      entry(EntryType.INPUT, "IPv4", "10.0.0.1");
      entry(EntryType.INPUT, "Port", "8080");
      entry(EntryType.HASH_EXECUTION, "HASH_EXECUTION", "h1");

      // Act
      List<RawWorkflowStateInput> inputs =
          workflowStateEntryRepository.findInputs(workflowState.getId(), Set.of("IPv4"));

      // Assert
      assertThat(inputs).hasSize(1);
      assertThat(inputs.getFirst().getEntryKey()).isEqualTo("IPv4");
      assertThat(inputs.getFirst().getEntryValue()).isEqualTo("10.0.0.1");
    }

    @Test
    @DisplayName("tuple reads are scoped to the requested state")
    void given_sameTupleInTwoStates_should_readOnlyTheRequestedState() {
      // Arrange — same content, hence same hash, e.g. global state + a local state
      WorkflowState otherState = newState();
      entry(workflowState, EntryType.CORRELATED, "IPv4", "10.0.0.1", CORRELATION_HASH);
      entry(workflowState, EntryType.CORRELATED, "Port", "22", CORRELATION_HASH);
      entry(otherState, EntryType.CORRELATED, "IPv4", "10.0.0.1", CORRELATION_HASH);
      entry(otherState, EntryType.CORRELATED, "Port", "22", CORRELATION_HASH);

      // Act
      List<String> hashes =
          workflowStateEntryRepository.findCorrelationHashesHoldingKeys(
              workflowState.getId(), Set.of("Port"));
      List<RawWorkflowStateEntry> rows =
          workflowStateEntryRepository.findCorrelatedByHashes(
              workflowState.getId(), hashes.toArray(String[]::new));

      // Assert
      assertThat(hashes).containsExactly(CORRELATION_HASH);
      assertThat(rows).hasSize(2);
      assertThat(rows).allMatch(row -> "PortsScan".equals(row.getCorrelationType()));
    }

    @Test
    @DisplayName("findExecutionHashes returns the committed hashes of the state")
    void given_committedHashes_should_returnThem() {
      // Arrange
      entry(EntryType.HASH_EXECUTION, "HASH_EXECUTION", "h1");
      entry(EntryType.INPUT, "IPv4", "10.0.0.1");

      // Act
      List<String> hashes = workflowStateEntryRepository.findExecutionHashes(workflowState.getId());

      // Assert
      assertThat(hashes).containsExactly("h1");
    }
  }

  @Nested
  @DisplayName("writes")
  class Writes {

    @Test
    @DisplayName("insertInputs ignores the values already stored")
    void given_partlyStoredInputs_should_insertOnlyTheNewOnes() {
      // Arrange
      entry(EntryType.INPUT, "IPv4", "10.0.0.1");

      // Act
      int inserted =
          workflowStateEntryRepository.insertInputs(
              workflowState.getId(),
              new String[] {"IPv4", "IPv4"},
              new String[] {"10.0.0.1", "10.0.0.2"});

      // Assert
      assertThat(inserted).isEqualTo(1);
      assertThat(
              values(
                  workflowStateEntryRepository.findInputs(workflowState.getId(), Set.of("IPv4"))))
          .containsExactlyInAnyOrder("10.0.0.1", "10.0.0.2");
    }

    private List<List<String>> markingOfPort(String value) {
      return workflowStateEntryRepository.findInputs(workflowState.getId(), Set.of("Port")).stream()
          .filter(row -> row.getEntryValue().equals(value))
          .findFirst()
          .orElseThrow()
          .getMarkingPaths();
    }

    /** The marking ids as one path in JSON, or null when there is none (unmarked). */
    private String onePath(String... markingIds) {
      return ChainingMarkings.toJsonArray(MarkingPaths.single(List.of(markingIds)));
    }

    /** Inserts the value under the marking, then merges it when stored, as a marked sync does. */
    private int insertPort(String value, String... markingIds) {
      return workflowStateEntryRepository.insertMarkedInputs(
              workflowState.getId(),
              new String[] {"Port"},
              new String[] {value},
              onePath(markingIds))
          + mergePort(value, markingIds);
    }

    private int mergePort(String value, String... markingIds) {
      return workflowStateEntryRepository.mergeMarkingOfInputs(
          workflowState.getId(), new String[] {"Port"}, new String[] {value}, onePath(markingIds));
    }

    private Object lockerOfPort(String value) {
      return entityManager
          .createNativeQuery(
              "SELECT CAST(xmax AS text) FROM workflow_state_entries"
                  + " WHERE workflow_state_id = :stateId AND entry_key = 'Port'"
                  + " AND entry_value = :value")
          .setParameter("stateId", workflowState.getId())
          .setParameter("value", value)
          .getSingleResult();
    }

    @Test
    @DisplayName("a lowering never inserts a value the state does not hold")
    void given_valueNotStored_when_lowered_should_stayOutOfTheState() {
      // Act
      int lowered = mergePort("445");

      // Assert
      assertThat(lowered).isZero();
      assertThat(
              values(
                  workflowStateEntryRepository.findInputs(workflowState.getId(), Set.of("Port"))))
          .isEmpty();
    }

    @Test
    @DisplayName("a replay of values not lowered locks none of their rows")
    void given_replayNotLowering_should_lockNoRow() {
      // Arrange
      insertPort("445");
      insertPort("22", "red");

      // Act
      insertPort("445");
      insertPort("22", "red", "amber");

      // Assert
      assertThat(lockerOfPort("445")).isEqualTo("0");
      assertThat(lockerOfPort("22")).isEqualTo("0");
    }

    @Test
    @DisplayName("insertInputs stamps the marking of the producing step, unmarked stays null")
    void given_markedAndUnmarkedValues_should_storeTheMarkingOnlyOnTheMarkedOne() {
      // Act
      insertPort("445", "red");
      insertPort("80");

      // Assert
      assertThat(markingOfPort("445")).containsExactly(List.of("red"));
      assertThat(markingOfPort("80")).isNull();
    }

    @Test
    @DisplayName("a value stored unmarked stays unmarked when a marked step finds it again")
    void given_unmarkedValue_when_foundByMarkedStep_should_stayUnmarked() {
      // Arrange
      insertPort("445");

      // Act
      int rewritten = insertPort("445", "red");

      // Assert
      assertThat(rewritten).isZero();
      assertThat(markingOfPort("445")).isNull();
    }

    @Test
    @DisplayName("a marked value found again by an unmarked step becomes unmarked")
    void given_markedValue_when_foundUnmarked_should_dropTheMarking() {
      // Arrange
      insertPort("445", "red");

      // Act
      int rewritten = insertPort("445");

      // Assert
      assertThat(rewritten).isEqualTo(1);
      assertThat(markingOfPort("445")).isNull();
    }

    @Test
    @DisplayName("a marked value found again under a strict subset of its marking takes the subset")
    void given_markedValue_when_foundUnderSubset_should_takeTheSubset() {
      // Arrange
      insertPort("445", "red", "amber");

      // Act
      insertPort("445", "amber");

      // Assert
      assertThat(markingOfPort("445")).containsExactly(List.of("amber"));
    }

    @Test
    @DisplayName("a wider or the same marking never changes the stored one")
    void given_widerOrSameMarking_should_keepTheStoredOne() {
      // Arrange
      insertPort("445", "red");

      // Act
      int wider = insertPort("445", "red", "amber");
      int same = insertPort("445", "red");

      // Assert
      assertThat(wider + same).isZero();
      assertThat(markingOfPort("445")).containsExactly(List.of("red"));
    }

    @Test
    @DisplayName("an incomparable marking is added to the stored one as a second path")
    void given_incomparableMarking_should_addAPath() {
      // Arrange
      insertPort("445", "red");

      // Act
      int rewritten = insertPort("445", "amber");

      // Assert
      assertThat(rewritten).isEqualTo(1);
      assertThat(markingOfPort("445")).containsExactly(List.of("amber"), List.of("red"));
    }

    @Test
    @DisplayName("a writer that does not track markings leaves the stored marking alone")
    void given_untrackedWriter_should_keepTheStoredMarking() {
      // Arrange
      insertPort("445", "red");

      // Act
      int rewritten =
          workflowStateEntryRepository.insertInputs(
              workflowState.getId(), new String[] {"Port"}, new String[] {"445"});

      // Assert
      assertThat(rewritten).isZero();
      assertThat(markingOfPort("445")).containsExactly(List.of("red"));
    }

    @Test
    @DisplayName("mergeMarkingOfCorrelated merges the marking of a tuple field like the inputs")
    void given_tupleFieldFoundByUnmarkedStep_should_dropTheMarking() {
      // Arrange
      workflowStateEntryRepository.insertMarkedCorrelated(
          workflowState.getId(),
          new String[] {"IPv4", "Port"},
          new String[] {"10.0.0.1", "445"},
          new String[] {CORRELATION_HASH, CORRELATION_HASH},
          new String[] {"PortsScan", "PortsScan"},
          onePath("red"));

      // Act
      workflowStateEntryRepository.insertMarkedCorrelated(
          workflowState.getId(),
          new String[] {"IPv4", "Port"},
          new String[] {"10.0.0.1", "445"},
          new String[] {CORRELATION_HASH, CORRELATION_HASH},
          new String[] {"PortsScan", "PortsScan"},
          null);
      workflowStateEntryRepository.mergeMarkingOfCorrelated(
          workflowState.getId(),
          new String[] {"IPv4", "Port"},
          new String[] {"10.0.0.1", "445"},
          new String[] {CORRELATION_HASH, CORRELATION_HASH},
          null);

      // Assert
      assertThat(
              workflowStateEntryRepository
                  .findCorrelatedByHashes(workflowState.getId(), new String[] {CORRELATION_HASH})
                  .stream()
                  .map(RawWorkflowStateEntry::getMarkingPaths))
          .containsOnlyNulls();
    }

    @Test
    @DisplayName("insertExecutionHashes returns only the hashes it inserted")
    void given_partlyCommittedHashes_should_returnOnlyTheInsertedOnes() {
      // Arrange
      entry(EntryType.HASH_EXECUTION, "HASH_EXECUTION", "h1");

      // Act
      List<String> inserted =
          workflowStateEntryRepository.insertExecutionHashes(
              workflowState.getId(), new String[] {"h1", "h2"});

      // Assert
      assertThat(inserted).containsExactly("h2");
    }

    @Test
    @DisplayName("deleteExecutionHashes removes the hashes and nothing else")
    void given_hashesAndInputs_should_deleteOnlyTheHashes() {
      // Arrange
      entry(EntryType.HASH_EXECUTION, "HASH_EXECUTION", "h1");
      entry(EntryType.INPUT, "IPv4", "10.0.0.1");

      // Act
      int deleted = workflowStateEntryRepository.deleteExecutionHashes(workflowState.getId());

      // Assert
      assertThat(deleted).isEqualTo(1);
      assertThat(workflowStateEntryRepository.findExecutionHashes(workflowState.getId())).isEmpty();
      assertThat(workflowStateEntryRepository.findInputs(workflowState.getId(), Set.of("IPv4")))
          .hasSize(1);
    }
  }
}
