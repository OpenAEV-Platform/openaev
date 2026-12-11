package io.openaev.rest.exercise;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;

import io.openaev.aop.AccessControl;
import io.openaev.aop.UrlAccessControl;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.User;
import io.openaev.database.repository.UserRepository;
import io.openaev.rest.exercise.response.PublicExercise;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.security.error.AuthenticationError;
import io.openaev.service.PlayerAccessService;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class ExercisePlayerApi extends RestBehavior {

  public static final String EXERCISE_URI = "/api/player/exercises";
  private static final String TENANT_EXERCISE_URI = TENANT_PREFIX + "/player/exercises";

  private final UserRepository userRepository;
  private final PlayerAccessService playerAccessService;

  @GetMapping({EXERCISE_URI + "/{exerciseId}", TENANT_EXERCISE_URI + "/{exerciseId}"})
  @Transactional
  @AccessControl(skipRBAC = true)
  @UrlAccessControl(exerciseId = "#exerciseId", userId = "#userId")
  public PublicExercise playerExercise(
      TxCtx ctx, @PathVariable String exerciseId, @RequestParam Optional<String> userId)
      throws AuthenticationError {
    User user = impersonateUser(this.userRepository, userId);
    Exercise exercise = playerAccessService.simulation(ctx, exerciseId, user);
    return new PublicExercise(exercise);
  }
}
