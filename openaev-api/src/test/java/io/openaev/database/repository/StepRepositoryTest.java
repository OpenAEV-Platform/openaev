package io.openaev.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.database.model.*;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.WorkflowFixture;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.WorkflowComposer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@DisplayName("StepRepository")
class StepRepositoryTest extends IntegrationTest {

  @Autowired private WorkflowComposer workflowComposer;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private StepRepository stepRepository;

  private Workflow workflowRun;
  private Step stepTemplate;

  @BeforeEach
  void setUp() {
    workflowRun =
        workflowComposer
            .forWorkflow(WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN))
            .withSimulation(exerciseComposer.forExercise(ExerciseFixture.createDefaultExercise()))
            .persist()
            .get();
    stepTemplate =
        stepRepository.save(
            Step.builder()
                .stepAction(StepActionClass.INJECT_EXECUTION)
                .status(StepStatus.TEMPLATE)
                .workflow(workflowRun)
                .limitExecution(1)
                .build());
  }

  private Step executedStep(String data) {
    return stepRepository.save(
        Step.builder()
            .stepAction(StepActionClass.INJECT_EXECUTION)
            .status(StepStatus.END)
            .workflow(workflowRun)
            .stepTemplate(stepTemplate)
            .limitExecution(1)
            .data(data)
            .build());
  }

  @Nested
  @DisplayName("marked steps of a template by hash")
  class MarkedByHash {

    @Test
    void given_executedSteps_should_returnOnlyTheMarkedOnesOfTheRequestedHashes() {
      // Arrange
      Step marked = executedStep("{\"_chaining_hash\":\"h1\",\"_chaining_markings\":[[\"red\"]]}");
      executedStep("{\"_chaining_hash\":\"h2\"}");
      executedStep("{\"_chaining_hash\":\"h3\",\"_chaining_markings\":[[\"red\"]]}");
      stepRepository.flush();

      // Act
      var found =
          stepRepository.findMarkedByStepTemplateIdAndWorkflowIdAndHashes(
              stepTemplate.getId(), workflowRun.getId(), new String[] {"h1", "h2"});

      // Assert
      assertThat(found).extracting(Step::getId).containsExactly(marked.getId());
    }
  }
}
