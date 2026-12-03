package io.openaev.database.model;

import java.time.Instant;
import java.util.Optional;

public interface Injection {
  String getId();

  Exercise getExercise();

  default Exercise getExerciseOrThrow() {
    Exercise exercise = getExercise();
    if (exercise == null) {
      throw new UnsupportedOperationException("This inject can only be sent inside a simulation");
    }
    return exercise;
  }

  Scenario getScenario();

  Optional<Instant> getDate(Instant stableNowReference);

  Inject getInject();
}
