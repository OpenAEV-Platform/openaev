package io.openaev.service.chaining;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.database.model.Step;
import io.openaev.database.model.Workflow;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

/**
 * With the {@code MARKING} preview feature off, a chained run computes and stores no marking (H6):
 * the steps carry none, the state entries and the attack-path rows are unmarked, and a reader sees
 * the same attack path as before markings existed.
 *
 * <p>The suite runs with {@code MARKING} on (test configuration), so this class turns it off. The
 * assets are marked anyway, and the GREEN reader holds no clearance for the RED one: with the
 * feature on, that reader would not see the RED branch, which is what makes these assertions worth
 * anything.
 */
@WithMockUser
@TestPropertySource(properties = "openaev.enabled-dev-features=")
@Import(ChainedRunMarkingScenario.RequestOf.class)
@DisplayName("A chained run with the MARKING feature off, and a RED asset")
class ChainedRunInheritedMarkingFlagOffTest extends ChainedRunMarkingScenario {

  @Test
  @DisplayName("stores no marking on a step, a state entry or an attack-path row")
  void given_markingOff_should_storeNoMarkingAnywhere() {
    // Arrange
    Chain chain = runTheChain();

    // Act
    inTenant(() -> record(chain));

    // Assert
    for (Step step : List.of(chain.discovery(), chain.consumer(), chain.control())) {
      assertThat(ChainingMarkings.fromJson(step.getData()).paths()).as("a step").isEmpty();
    }
    assertThat(
            inTenant(
                () ->
                    workflowStateService
                        .loadGlobalEntries(workflow(), List.of("Port"), false)
                        .markingOf("Port", PORT)
                        .paths()))
        .as("the value the RED step discovered")
        .isEmpty();
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM attackpath_execution"
                    + " WHERE attackpath_execution_simulation_id = ? AND marking_levels IS NOT NULL",
                Integer.class,
                simulationId))
        .as("the attack-path rows")
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM workflow_state_entries e"
                    + " JOIN workflow_states s ON s.workflow_state_id = e.workflow_state_id"
                    + " WHERE s.workflow_execution_id = ? AND e.chaining_marking_ids IS NOT NULL",
                Integer.class,
                workflowId))
        .as("the state entries")
        .isZero();
  }

  @Test
  @DisplayName("a run marked before the feature was turned off takes and freezes no marking")
  void given_markingsStoredBeforeTheFeatureWasTurnedOff_should_neitherPropagateNorFreezeThem() {
    // Arrange: the port was stored RED, and the discovery readied RED, while the feature was on
    Step discovery =
        inTenant(
            () -> {
              Step step = ready(workflow(), "discovery", red, List.of(noInput()));
              step.setData(ChainingMarkings.addToJson(step.getData(), List.of(tlpRed)));
              syncPortUnder(step, workflow());
              return step;
            });
    int marked =
        jdbc.update(
            "UPDATE workflow_state_entries e"
                + " SET chaining_marking_ids = jsonb_build_array(jsonb_build_array(?::text))"
                + " FROM workflow_states s WHERE s.workflow_state_id = e.workflow_state_id"
                + " AND s.workflow_execution_id = ? AND e.entry_value = ?",
            tlpRed,
            workflowId,
            PORT);
    assertThat(marked).as("the stored port entries").isPositive();

    // Act: the feature is off now
    Chain chain =
        inTenant(
            () -> {
              Workflow run = workflow();
              Step consumerTemplate = template("consumer");
              Step consumer =
                  ready(run, consumerTemplate, green, consumingAPort(consumerTemplate, run));
              Step control = ready(run, "control", green, List.of(noInput()));
              return new Chain(discovery, consumer, control);
            });
    inTenant(() -> record(chain));

    // Assert
    assertThat(ChainingMarkings.fromJson(chain.consumer().getData()).paths())
        .as("the step consuming the RED port")
        .isEmpty();
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM attackpath_execution"
                    + " WHERE attackpath_execution_simulation_id = ? AND marking_levels IS NOT NULL",
                Integer.class,
                simulationId))
        .as("the attack-path rows, the RED step's included")
        .isZero();
  }

  @Test
  @DisplayName("a GREEN reader sees every row, as before markings existed")
  void given_markingOff_should_showTheWholeBranchToAGreenReader() {
    // Arrange
    Chain chain = runTheChain();
    Rows rows = inTenant(() -> record(chain));

    // Act
    int seen =
        inRequestOf(greenReader, () -> graphService.buildGraph(simulationId, "full", 0))
            .attackPathExecutions()
            .size();

    // Assert
    assertThat(seen).isEqualTo(3);
    assertThat(inRequestOf(greenReader, () -> detailOf(rows.consumer()))).isNotNull();
  }
}
