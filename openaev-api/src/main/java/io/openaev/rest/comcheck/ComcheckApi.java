package io.openaev.rest.comcheck;

import static io.openaev.helper.StreamHelper.fromIterable;
import static io.openaev.rest.exercise.ExerciseApi.TENANT_EXERCISE_URI;
import static java.time.Instant.now;

import io.openaev.aop.AccessControl;
import io.openaev.config.RequireTenantSelector;
import io.openaev.context.TxCtx;
import io.openaev.database.audit.BaseEvent;
import io.openaev.database.model.*;
import io.openaev.database.repository.ComcheckRepository;
import io.openaev.database.repository.TeamRepository;
import io.openaev.database.specification.ComcheckSpecification;
import io.openaev.rest.comcheck.form.ComcheckInput;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.exercise.service.ExerciseService;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.service.comcheck.ComcheckAnswerService;
import io.openaev.service.comcheck.ComcheckPublicLookupService;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
public class ComcheckApi extends RestBehavior {

  /** The public route a comcheck mail links to. It carries no tenant: the status id names it. */
  public static final String COMCHECK_URI = "/api/comcheck";

  private ComcheckRepository comcheckRepository;
  private TeamRepository teamRepository;
  private ExerciseService exerciseService;
  private ComcheckPublicLookupService comcheckPublicLookupService;
  private ComcheckAnswerService comcheckAnswerService;

  @Autowired
  public void setComcheckPublicLookupService(
      ComcheckPublicLookupService comcheckPublicLookupService) {
    this.comcheckPublicLookupService = comcheckPublicLookupService;
  }

  @Autowired
  public void setComcheckAnswerService(ComcheckAnswerService comcheckAnswerService) {
    this.comcheckAnswerService = comcheckAnswerService;
  }

  @Autowired
  public void setComcheckRepository(ComcheckRepository comcheckRepository) {
    this.comcheckRepository = comcheckRepository;
  }

  @Autowired
  public void setTeamRepository(TeamRepository teamRepository) {
    this.teamRepository = teamRepository;
  }

  @Autowired
  public void setExerciseService(ExerciseService exerciseService) {
    this.exerciseService = exerciseService;
  }

  @GetMapping(COMCHECK_URI + "/{comcheckStatusId}")
  @AccessControl(skipRBAC = true)
  @Transactional(propagation = Propagation.SUPPORTS)
  public ComcheckStatus checkValidation(TxCtx ctx, @PathVariable String comcheckStatusId) {
    // The scope of this route holds no tenant: the events of the status and of its comcheck go to
    // the consumers of the tenant of their simulation. The route opens no transaction: the tenant
    // is
    // read first, in a scope of its own, and the answer then runs in one transaction of its own,
    // so the route holds one connection at a time.
    comcheckPublicLookupService
        .tenantOfStatus(comcheckStatusId)
        .ifPresent(
            tenantId -> {
              BaseEvent.attributeRequestEventsTo(tenantId, ComcheckStatus.class);
              BaseEvent.attributeRequestEventsTo(tenantId, Comcheck.class);
            });
    return comcheckAnswerService.answer(ctx, comcheckStatusId);
  }

  @DeleteMapping({
    "/api/exercises/{exerciseId}/comchecks/{comcheckId}",
    TENANT_EXERCISE_URI + "/{exerciseId}/comchecks/{comcheckId}"
  })
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SIMULATION)
  @Transactional(rollbackFor = Exception.class)
  public void deleteComcheck(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @PathVariable String exerciseId,
      @PathVariable String comcheckId) {
    exerciseService.findInScope(ctx, exerciseId).orElseThrow(ElementNotFoundException::new);
    Specification<Comcheck> ofExercise =
        ComcheckSpecification.fromExercise(exerciseId).and(ComcheckSpecification.id(comcheckId));
    comcheckRepository.delete(
        comcheckRepository.findOne(ofExercise).orElseThrow(ElementNotFoundException::new));
  }

  @PostMapping({
    "/api/exercises/{exerciseId}/comchecks",
    TENANT_EXERCISE_URI + "/{exerciseId}/comchecks"
  })
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SIMULATION)
  @Transactional(rollbackFor = Exception.class)
  public Comcheck communicationCheck(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @PathVariable String exerciseId,
      @Valid @RequestBody ComcheckInput comCheck) {
    // 01. Create the comcheck and get the ID
    Comcheck check = new Comcheck();
    check.setUpdateAttributes(comCheck);
    check.setName(comCheck.getName());
    check.setStart(now());
    Exercise exercise =
        exerciseService.findInScope(ctx, exerciseId).orElseThrow(ElementNotFoundException::new);
    check.setExercise(exercise);
    // 02. Get users
    List<String> teamIds = comCheck.getTeamIds();
    List<Team> teams =
        teamIds.isEmpty()
            ? exercise.getTeams()
            : fromIterable(
                teamRepository.findAllByIdInTenant(teamIds, exercise.getTenant().getId()));
    List<User> users = teams.stream().flatMap(team -> team.getUsers().stream()).distinct().toList();
    List<ComcheckStatus> comcheckStatuses =
        users.stream()
            .map(
                user -> {
                  ComcheckStatus comcheckStatus = new ComcheckStatus(user);
                  comcheckStatus.setComcheck(check);
                  return comcheckStatus;
                })
            .toList();
    check.setComcheckStatus(comcheckStatuses);
    return comcheckRepository.save(check);
  }
}
