package io.openaev.service;

import static io.openaev.helper.StreamHelper.fromIterable;
import static java.time.Instant.now;

import io.openaev.context.TxCtx;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Variable;
import io.openaev.database.repository.VariableRepository;
import io.openaev.database.specification.VariableSpecification;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.exercise.service.ExerciseService;
import io.openaev.service.scenario.ScenarioService;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@RequiredArgsConstructor
@Service
public class VariableService {

  private final VariableRepository variableRepository;

  // Lazy: both services are built from this one.
  private final ObjectProvider<ExerciseService> exerciseServiceProvider;
  private final ObjectProvider<ScenarioService> scenarioServiceProvider;

  public Variable createVariable(@NotNull final Variable variable) {
    return this.variableRepository.save(variable);
  }

  public List<Variable> createVariables(@NotNull final List<Variable> variables) {
    return fromIterable(this.variableRepository.saveAll(variables));
  }

  public Variable variable(@NotBlank final String variableId) {
    return this.variableRepository
        .findById(variableId)
        .orElseThrow(
            () -> new ElementNotFoundException("Variable not found with id: " + variableId));
  }

  public Variable variableForExercise(
      @NotBlank final String variableId, @NotBlank final String exerciseId) {
    return this.variableRepository
        .findByIdAndExerciseId(variableId, exerciseId)
        .orElseThrow(
            () -> new ElementNotFoundException("Variable not found with id: " + variableId));
  }

  public Variable variableForScenario(
      @NotBlank final String variableId, @NotBlank final String scenarioId) {
    return this.variableRepository
        .findByIdAndScenarioId(variableId, scenarioId)
        .orElseThrow(
            () -> new ElementNotFoundException("Variable not found with id: " + variableId));
  }

  /**
   * @throws ElementNotFoundException when the simulation lies outside the request's scope
   */
  @Transactional(readOnly = true)
  public List<Variable> variablesFromExercise(
      @NotNull final TxCtx ctx, @NotBlank final String exerciseId) {
    this.exerciseServiceProvider.getObject().existsInScope(ctx, exerciseId);
    return this.variableRepository.findAll(VariableSpecification.fromExercise(exerciseId));
  }

  /**
   * @throws ElementNotFoundException when the scenario lies outside the request's scope
   */
  @Transactional(readOnly = true)
  public List<Variable> variablesFromScenario(
      @NotNull final TxCtx ctx, @NotBlank final String scenarioId) {
    this.scenarioServiceProvider.getObject().existsInScope(ctx, scenarioId);
    return this.variableRepository.findAll(VariableSpecification.fromScenario(scenarioId));
  }

  /** For jobs and services with no request scope: the caller holds the simulation. */
  public List<Variable> variablesOfSimulation(@NotNull final Exercise simulation) {
    return this.variableRepository.findAll(VariableSpecification.fromExercise(simulation.getId()));
  }

  /** For jobs and services with no request scope: the caller holds the scenario. */
  public List<Variable> variablesOfScenario(@NotNull final Scenario scenario) {
    return this.variableRepository.findAll(VariableSpecification.fromScenario(scenario.getId()));
  }

  public Variable updateVariable(@NotNull final Variable variable) {
    variable.setUpdatedAt(now());
    return this.variableRepository.save(variable);
  }

  public void deleteVariable(@NotBlank final String variableId) {
    this.variableRepository.deleteById(variableId);
  }

  public void copyVariableFromScenarioForSimulation(
      @NotBlank final String scenarioId, @NotBlank final String exerciseId) {
    this.variableRepository.copyVariableFromScenarioForSimulation(scenarioId, exerciseId);
  }
}
