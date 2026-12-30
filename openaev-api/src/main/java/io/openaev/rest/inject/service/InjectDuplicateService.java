package io.openaev.rest.inject.service;

import static io.openaev.utils.StringUtils.duplicateString;

import io.openaev.database.model.Exercise;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Scenario;
import io.openaev.database.repository.InjectDocumentRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.telemetry.metric_collectors.CredentialMetricCollector;
import io.openaev.utils.InjectUtils;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

@Service
@RequiredArgsConstructor
@Validated
public class InjectDuplicateService {

  private final InjectRepository injectRepository;
  private final InjectDocumentRepository injectDocumentRepository;
  private final CredentialMetricCollector credentialMetricCollector;

  @Transactional
  public Inject duplicateInjectForScenario(Scenario scenario, Inject inject) {
    Inject duplicatedInject = getDuplicatedInjectWithScenario(scenario, inject);
    return saveInject(inject, duplicatedInject);
  }

  /**
   * Duplicates an inject into its scenario, with the duplicate word in its title. The caller
   * resolves the scenario inside its tenant scope.
   */
  @Transactional
  public Inject duplicateInjectForScenarioWithDuplicateWordInTitle(
      final Scenario scenario, final String injectId) {
    Inject inject = injectRepository.findById(injectId).orElseThrow(ElementNotFoundException::new);
    Inject duplicatedInject = getDuplicatedInjectWithScenario(scenario, inject);
    duplicatedInject.setTitle(duplicateString(duplicatedInject.getTitle()));
    return saveInject(inject, duplicatedInject);
  }

  /**
   * Copies an inject of a simulation into the duplicate of that simulation. The copy plays the same
   * scenario inject, so it keeps the link to it; an inject duplicated inside its own simulation is
   * a new inject and gets none.
   */
  @Transactional
  public Inject duplicateInjectForExercise(Exercise exercise, Inject inject) {
    Inject duplicatedInject = getDuplicatedInjectWithExercise(exercise, inject);
    duplicatedInject.setScenarioInjectId(inject.getScenarioInjectId());
    return saveInject(inject, duplicatedInject);
  }

  /**
   * Duplicates an inject into its simulation, with the duplicate word in its title. The caller
   * resolves the simulation inside its tenant scope.
   */
  @Transactional
  public Inject duplicateInjectForExerciseWithDuplicateWordInTitle(
      final Exercise exercise, final String injectId) {
    Inject inject = injectRepository.findById(injectId).orElseThrow(ElementNotFoundException::new);
    Inject duplicatedInject = getDuplicatedInjectWithExercise(exercise, inject);
    duplicatedInject.setTitle(duplicateString(duplicatedInject.getTitle()));
    return saveInject(inject, duplicatedInject);
  }

  private Inject getDuplicatedInjectWithScenario(Scenario scenario, Inject inject) {
    Inject duplicatedInject = InjectUtils.duplicateInject(inject);
    InjectUtils.attachToScenario(duplicatedInject, scenario);
    return duplicatedInject;
  }

  private Inject getDuplicatedInjectWithExercise(Exercise exercise, Inject inject) {
    Inject duplicatedInject = InjectUtils.duplicateInject(inject);
    InjectUtils.attachToExercise(duplicatedInject, exercise);
    return duplicatedInject;
  }

  private Inject saveInject(Inject inject, Inject duplicatedInject) {
    Inject savedInject = injectRepository.save(duplicatedInject);
    addInjectDocumentsToDuplicatedInject(inject, savedInject);
    // A duplicated inject is a new inject: all its credentials count as attached
    credentialMetricCollector.addNewlyAttachedCredentialsToInjectMetric(duplicatedInject, Set.of());
    return savedInject;
  }

  private void addInjectDocumentsToDuplicatedInject(Inject injectOrigin, Inject duplicatedInject) {
    injectOrigin
        .getDocuments()
        .forEach(
            injectDocument -> {
              String documentId = injectDocument.getDocument().getId();
              injectDocumentRepository.addInjectDoc(
                  duplicatedInject.getId(), documentId, injectDocument.isAttached());
            });
  }
}
