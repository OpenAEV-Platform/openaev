package io.openaev.helper;

import static java.util.Optional.ofNullable;
import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Stream.concat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.comparator.InjectExecutionComparator;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.specification.InjectSpecification;
import io.openaev.execution.ExecutableInject;
import io.openaev.execution.ExecutionContext;
import io.openaev.execution.ExecutionContextService;
import io.openaev.service.tenants.TenantUserService;
import jakarta.annotation.Resource;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.hibernate.Hibernate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import reactor.util.function.Tuple2;
import reactor.util.function.Tuples;

/**
 * Helper component for inject operations and execution context building.
 *
 * <p>Provides methods for retrieving pending injects, converting injects to executable form, and
 * building execution contexts with team and user information. This component is central to the
 * inject execution pipeline.
 *
 * @see io.openaev.execution.ExecutableInject
 * @see io.openaev.execution.ExecutionContext
 */
@Component
@RequiredArgsConstructor
public class InjectHelper {

  @Resource protected ObjectMapper mapper;

  @Value("${inject.execution.batch-size:500}")
  private int batchSize;

  private final InjectRepository injectRepository;
  private final ExecutionContextService executionContextService;
  private final TenantScopedTransaction tenantTx;
  private final TenantUserService tenantUserService;

  /**
   * Retrieves the teams targeted by an inject.
   *
   * <p>If the inject targets all teams, returns all teams from the exercise. Otherwise, returns
   * only the specifically targeted teams. Also initializes users within teams for player
   * expectation processing.
   *
   * @param inject the inject to get teams for
   * @return list of targeted teams with initialized users
   */
  private List<Team> getInjectTeams(@NotNull final Inject inject) {
    Exercise exercise = inject.getExercise();
    if (inject
        .isAllTeams()) { // In order to process expectations from players, we also need to load
      // players into teams
      exercise.getTeams().forEach(team -> Hibernate.initialize(team.getUsers()));
      return exercise.getTeams();
    } else {
      inject.getTeams().forEach(team -> Hibernate.initialize(team.getUsers()));
      return inject.getTeams();
    }
  }

  // -- INJECTION --

  private Stream<Tuple2<User, String>> getUsersFromInjection(Injection injection) {
    if (injection instanceof Inject inject) {
      List<Tuple2<User, String>> players = getPlayersFromTeam(inject).toList();
      // Only members of the inject's tenant are reached, whatever the teams hold.
      Set<String> tenantMemberIds = getMembersByIdsFromTenant(inject, players);
      return players.stream().filter(player -> tenantMemberIds.contains(player.getT1().getId()));
    }
    throw new UnsupportedOperationException("Unsupported type of Injection");
  }

  private Set<String> getMembersByIdsFromTenant(Inject inject, List<Tuple2<User, String>> players) {
    List<String> playerIds =
        players.stream().map(player -> player.getT1().getId()).distinct().toList();
    return tenantUserService.findMembers(inject.getTenant().getId(), playerIds).stream()
        .map(User::getId)
        .collect(Collectors.toSet());
  }

  private Stream<Tuple2<User, String>> getPlayersFromTeam(Inject inject) {
    List<Team> teams = getInjectTeams(inject);
    // We get all the teams for this inject
    // But those team can be used in other exercises with different players enabled
    // So we need to focus on team players only enabled in the context of the current exercise
    if (inject.isAtomicTesting()) {
      return teams.stream()
          .flatMap(team -> team.getUsers().stream().map(user -> Tuples.of(user, team.getName())));
    }
    return teams.stream()
        .flatMap(
            team ->
                team.getExerciseTeamUsers().stream()
                    .filter(
                        exerciseTeamUser ->
                            exerciseTeamUser
                                .getExercise()
                                .getId()
                                .equals(inject.getExercise().getId()))
                    .map(
                        exerciseTeamUser -> Tuples.of(exerciseTeamUser.getUser(), team.getName())));
  }

  private List<ExecutionContext> usersFromInjection(Injection injection) {
    return getUsersFromInjection(injection).collect(groupingBy(Tuple2::getT1)).entrySet().stream()
        .map(
            entry ->
                this.executionContextService.executionContext(
                    entry.getKey(),
                    injection,
                    entry.getValue().stream().flatMap(ua -> Stream.of(ua.getT2())).toList()))
        .toList();
  }

  private boolean isBeforeOrEqualsNow(Injection injection) {
    Instant now = Instant.now();
    Instant injectWhen = injection.getDate(now).orElseThrow();
    return injectWhen.equals(now) || injectWhen.isBefore(now);
  }

  /**
   * Retrieves all pending injects within a time threshold.
   *
   * <p>Finds injects that are pending execution and scheduled within the specified number of
   * minutes from now. Used for pre-loading upcoming injects.
   *
   * <p>Cross-tenant, and unscoped on its own: its caller, {@code InjectsFinalizationJob}, runs it
   * under {@code TxCtx.allTenants()}, which also scopes the sub-query on {@code workflows}.
   *
   * @param thresholdMinutes the time window in minutes to look ahead
   * @return list of pending injects scheduled within the threshold
   */
  public List<Inject> getAllPendingInjectsWithThresholdMinutes(int thresholdMinutes) {
    return this.injectRepository.findAll(
        InjectSpecification.pendingInjectWithThresholdMinutes(thresholdMinutes));
  }

  // -- EXECUTABLE INJECT --

  private ExecutableInject toExecutableInject(Inject inject) {
    // TODO This is inefficient, we need to refactor this with our own query
    Hibernate.initialize(inject.getTags());
    Hibernate.initialize(inject.getUser());
    // The contract's attack patterns are fetched eagerly, but their kill chain phases are lazy.
    // External injectors serialize the whole inject (detached, outside any session) in
    // Executor.executeExternal, so initialize them here while the session is still open to
    // avoid a LazyInitializationException on attack_pattern_kill_chain_phases.
    inject
        .getInjectorContract()
        .ifPresent(
            injectorContract ->
                injectorContract
                    .getAttackPatterns()
                    .forEach(ap -> Hibernate.initialize(ap.getKillChainPhases())));
    return new ExecutableInject(
        true,
        false,
        inject,
        getInjectTeams(inject),
        inject.getAssets(), // TODO There is also inefficient lazy loading inside this get function
        inject.getAssetGroups(),
        inject.getSecretReferences(),
        usersFromInjection(inject));
  }

  /**
   * Loads an inject and what its execution reads (teams, players, targets). Called inside the
   * inject's tenant transaction, so every relation is read in that tenant only.
   *
   * @return empty when the inject was deleted or started since the poll
   */
  public Optional<ExecutableInject> executableInject(@NotBlank final String injectId) {
    return injectRepository
        .findById(injectId)
        .filter(this::isStillToRun)
        .map(this::toExecutableInject);
  }

  // Same statuses as the poll: none for a simulation inject, QUEUING for an atomic testing
  private boolean isStillToRun(Inject inject) {
    return inject
        .getStatus()
        .map(status -> status.getName() == ExecutionStatus.QUEUING)
        .orElse(true);
  }

  /**
   * Polls the injects that are ready for execution, regular and atomic testing ones, sorted by
   * execution order.
   *
   * <p>Genuinely cross-tenant: opens through {@link TenantScopedTransaction#execute} with {@link
   * TxCtx#allTenants()} instead of a plain {@code @Transactional}, which would leave {@code
   * app.current_tenants} unset and see no rows at all. Only ids leave this read: an entity loaded
   * here would carry the relations of every tenant into the execution, so each inject is reloaded
   * in its own tenant with {@link #executableInject}.
   */
  public List<InjectToRun> getInjectsToRun() {
    return tenantTx.execute(
        TxCtx.allTenants(),
        () -> {
          // Get injects whose planned date can already be reached (coarse SQL filter); the exact
          // pause-aware date check is still applied in memory below
          List<Inject> injects =
              this.injectRepository
                  .findAll(
                      InjectSpecification.executable()
                          .and(InjectSpecification.plannedDateReachable(Instant.now())),
                      PageRequest.ofSize(batchSize))
                  .getContent();
          List<Inject> atomicTests =
              this.injectRepository
                  .findAll(InjectSpecification.forAtomicTesting(), PageRequest.ofSize(batchSize))
                  .getContent();
          return concat(dueInOrder(injects), dueInOrder(atomicTests))
              .map(this::toInjectToRun)
              .toList();
        });
  }

  private Stream<Inject> dueInOrder(List<Inject> injects) {
    return injects.stream()
        .filter(this::isBeforeOrEqualsNow)
        .sorted(new InjectExecutionComparator(Instant.now()));
  }

  private InjectToRun toInjectToRun(Inject inject) {
    Set<String> parentInjectIds =
        ofNullable(inject.getDependsOn()).orElse(List.of()).stream()
            .map(dependency -> dependency.getCompositeId().getInjectParent().getInject().getId())
            .collect(Collectors.toSet());
    return new InjectToRun(
        inject.getId(),
        inject.getTenant().getId(),
        inject.getExercise() == null ? null : inject.getExercise().getId(),
        parentInjectIds);
  }
}
