package io.openaev.service.chaining;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.database.model.Step;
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
      assertThat(ChainingMarkings.fromJson(step.getData())).as("a step").isEmpty();
    }
    assertThat(
            inTenant(
                () ->
                    workflowStateService
                        .loadGlobalEntries(workflow(), List.of("Port"), false)
                        .markingOf("Port", PORT)))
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
