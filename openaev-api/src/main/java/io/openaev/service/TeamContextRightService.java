package io.openaev.service;

import io.openaev.database.model.Action;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.ResourceType;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.User;
import io.openaev.rest.exception.ForbiddenException;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The right a caller needs on the simulations and scenarios a new team is linked to. */
@Service
@RequiredArgsConstructor
public class TeamContextRightService {

  private final PermissionService permissionService;

  /**
   * Requires, in {@code tenantId}, the update right on each simulation and scenario a new team is
   * linked to: the right the routes {@code ExerciseApi#replaceExerciseTeams} and {@code
   * ScenarioApi#replaceScenarioTeams} ask. Nothing is checked when both sets are empty. The sets
   * hold rows of {@code tenantId} only: the caller resolves the requested ids in that tenant, so an
   * id of another tenant is dropped before this check.
   *
   * @param tenantId the tenant the team is written to
   * @param caller the user who creates the team
   * @param exercises the simulations the team is linked to
   * @param scenarios the scenarios the team is linked to
   * @throws ForbiddenException when the caller lacks the update right on one of them
   */
  @Transactional(readOnly = true)
  public void requireUpdateRight(
      @NotBlank final String tenantId,
      @NotNull final User caller,
      @NotNull final Set<Exercise> exercises,
      @NotNull final Set<Scenario> scenarios) {
    if (exercises.isEmpty() && scenarios.isEmpty()) {
      return;
    }
    boolean allowed =
        permissionService.holdsInTenant(
            tenantId,
            caller,
            rights ->
                exercises.stream()
                        .allMatch(e -> holdsWrite(rights, e.getId(), ResourceType.SIMULATION))
                    && scenarios.stream()
                        .allMatch(s -> holdsWrite(rights, s.getId(), ResourceType.SCENARIO)));
    if (!allowed) {
      throw new ForbiddenException("Missing the update right on a simulation or a scenario");
    }
  }

  private boolean holdsWrite(User rights, String id, ResourceType type) {
    return permissionService.hasPermission(rights, Optional.empty(), id, type, Action.WRITE);
  }
}
