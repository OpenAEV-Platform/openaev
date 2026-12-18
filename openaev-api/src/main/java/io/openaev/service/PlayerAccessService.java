package io.openaev.service;

import static io.openaev.config.OpenAEVAnonymous.ANONYMOUS;
import static io.openaev.config.SessionHelper.currentUser;

import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.ResourceType;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.User;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.database.repository.ScenarioRepository;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.exercise.service.ExerciseService;
import io.openaev.security.error.AuthenticationError;
import io.openaev.service.scenario.ScenarioService;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Resolves the simulation or the scenario of a player route within the request's tenant scope. A
 * classically authenticated caller must be allowed to read the resource as the observer routes
 * decide it, in the tenant of the resource, or be a player of it. An anonymous caller is bound to
 * its simulation by its url access token and must also be a player of it.
 */
@Service
@RequiredArgsConstructor
public class PlayerAccessService {

  private static final String NOT_A_PLAYER = "The given player is not in this exercise";

  private final ExerciseService exerciseService;
  private final ScenarioService scenarioService;
  private final PermissionService permissionService;
  private final ExerciseRepository exerciseRepository;
  private final ScenarioRepository scenarioRepository;

  /** The simulation of the request scope, once the caller is allowed to read it as a player. */
  public Exercise simulation(TxCtx ctx, String simulationId, User user) throws AuthenticationError {
    Exercise exercise =
        exerciseService
            .findByIdInScope(ctx, simulationId)
            .orElseThrow(ElementNotFoundException::new);
    requireAccess(ctx, exercise, user);
    return exercise;
  }

  /** Checks the caller against the simulation, or else the scenario, that the id names. */
  public void requireSimulationOrScenario(TxCtx ctx, String id, User user)
      throws AuthenticationError {
    Optional<Exercise> exercise = exerciseService.findInScope(ctx, id);
    if (exercise.isPresent()) {
      requireAccess(ctx, exercise.get(), user);
      return;
    }
    requireAccess(
        ctx, scenarioService.findInScope(ctx, id).orElseThrow(ElementNotFoundException::new), user);
  }

  /** Whether the caller may read the simulation as the observer routes decide it. */
  public boolean canRead(TxCtx ctx, Exercise exercise, User user) {
    return canRead(
        ctx, exercise.getId(), ResourceType.SIMULATION, exercise.getTenant().getId(), user);
  }

  /** Whether the caller may read the scenario as the observer routes decide it. */
  public boolean canRead(TxCtx ctx, Scenario scenario, User user) {
    return canRead(
        ctx, scenario.getId(), ResourceType.SCENARIO, scenario.getTenant().getId(), user);
  }

  /** Checks the caller against the simulation. */
  public void requireAccess(TxCtx ctx, Exercise exercise, User user) throws AuthenticationError {
    String id = exercise.getId();
    requireAccess(
        ctx,
        id,
        ResourceType.SIMULATION,
        exercise.getTenant().getId(),
        () -> exerciseRepository.isPlayerOfSimulation(id, user.getId()),
        user);
  }

  /** Checks the caller against the scenario. */
  public void requireAccess(TxCtx ctx, Scenario scenario, User user) throws AuthenticationError {
    String id = scenario.getId();
    requireAccess(
        ctx,
        id,
        ResourceType.SCENARIO,
        scenario.getTenant().getId(),
        () -> scenarioRepository.isPlayerOfScenario(id, user.getId()),
        user);
  }

  /**
   * The one rule. An anonymous caller, already bound to its simulation by its url access token,
   * must be a player of it: a missing player is refused with a 401. A logged-in caller may read it
   * as the observer routes do, or be a player: any other is refused with a 403.
   */
  private void requireAccess(
      TxCtx ctx,
      String resourceId,
      ResourceType type,
      String tenantId,
      BooleanSupplier isPlayer,
      User user)
      throws AuthenticationError {
    if (isAnonymous()) {
      if (!isPlayer.getAsBoolean()) {
        throw new AuthenticationError(NOT_A_PLAYER);
      }
      return;
    }
    if (!canRead(ctx, resourceId, type, tenantId, user) && !isPlayer.getAsBoolean()) {
      throw new ResponseStatusException(HttpStatus.FORBIDDEN, NOT_A_PLAYER);
    }
  }

  /**
   * The READ decision of the observer routes, taken in the tenant of the resource, on the request's
   * own scope. The observer routes accept a logged-in caller only, so a caller on a url access
   * token reads as a player, whatever the rights of the user the token names.
   */
  private boolean canRead(
      TxCtx ctx, String resourceId, ResourceType type, String tenantId, User user) {
    return !isAnonymous()
        && permissionService.holdsInTenant(
            tenantId,
            user,
            pinned ->
                permissionService.hasPermissionInTenant(
                    ctx, pinned, resourceId, type, Action.READ));
  }

  private static boolean isAnonymous() {
    return ANONYMOUS.equals(currentUser().getId());
  }
}
