package io.openaev.service;

import static io.openaev.database.criteria.GenericCriteria.countQuery;
import static io.openaev.database.specification.TeamSpecification.contextual;
import static io.openaev.rest.team.TeamQueryHelper.execution;
import static io.openaev.rest.team.TeamQueryHelper.select;
import static io.openaev.utils.pagination.PaginationUtils.buildPaginationCriteriaBuilder;
import static io.openaev.utils.pagination.SearchUtilsJpa.computeSearchJpa;
import static io.openaev.utils.pagination.SortUtilsCriteriaBuilder.toSortCriteriaBuilder;
import static java.lang.Boolean.TRUE;

import io.openaev.api.users.dto.UserMapper;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Tag;
import io.openaev.database.model.Team;
import io.openaev.database.model.User;
import io.openaev.database.raw.RawTeamIndexing;
import io.openaev.database.repository.ExerciseTeamUserRepository;
import io.openaev.database.repository.ScenarioTeamUserRepository;
import io.openaev.database.repository.TeamRepository;
import io.openaev.database.specification.SpecificationUtils;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.exception.ResourceInUseException;
import io.openaev.rest.team.form.TeamBulkProcessingInput;
import io.openaev.rest.team.output.TeamOutput;
import io.openaev.service.account.ReservedKeyValidator;
import io.openaev.service.tenants.TenantUserService;
import io.openaev.service.utils.BulkDeleteExecutor;
import io.openaev.utils.CopyObjectListUtils;
import io.openaev.utils.FilterUtilsJpa;
import io.openaev.utils.TxCtxScopeUtils;
import io.openaev.utils.pagination.SearchPaginationInput;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Tuple;
import jakarta.persistence.TypedQuery;
import jakarta.persistence.criteria.*;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.function.TriFunction;
import org.hibernate.Hibernate;
import org.hibernate.TransientObjectException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;

@Service
@RequiredArgsConstructor
public class TeamService {

  private final EntityManager entityManager;
  private final TeamRepository teamRepository;
  private final ExerciseTeamUserRepository exerciseTeamUserRepository;
  private final ScenarioTeamUserRepository scenarioTeamUserRepository;
  private final BulkDeleteExecutor bulkDeleteExecutor;
  // Lazy: TeamContextRightService needs PermissionService, which reaches this service.
  private final ObjectProvider<TeamContextRightService> teamContextRightServiceProvider;
  private final TenantUserService tenantUserService;

  /** Tenant ids a request may read teams from, taken from its resolved scope. */
  public Set<String> readScope(@NotNull final TxCtx ctx) {
    return TxCtxScopeUtils.tenantIdsFromHTTPCtx(ctx);
  }

  /**
   * Loads a team by id inside the request's tenant scope. An empty scope is fail-closed and reads
   * nothing, same outcome as a team that belongs to another tenant.
   */
  public Team teamInScope(@NotNull final TxCtx ctx, @NotNull final String teamId) {
    Set<String> tenantIds = readScope(ctx);
    if (tenantIds.isEmpty()) {
      throw new ElementNotFoundException();
    }
    return teamRepository
        .findByIdAndTenantIdIn(teamId, tenantIds)
        .orElseThrow(ElementNotFoundException::new);
  }

  /**
   * Loads a team inside the request's tenant scope, provided it belongs to the given tenant (the
   * tenant of the simulation or scenario the route addresses); a team of another tenant is answered
   * as not found, like an unknown one.
   */
  public Team teamOfTenant(
      @NotNull final TxCtx ctx, @NotNull final String teamId, @NotNull final String tenantId) {
    Team team = teamInScope(ctx, teamId);
    if (!tenantId.equals(team.getTenant().getId())) {
      throw new ElementNotFoundException();
    }
    return team;
  }

  /**
   * Loads a team in scope with the collections its raw response serializes, see {@link
   * #withResponseCollections}.
   */
  public Team teamInScopeWithCollections(@NotNull final TxCtx ctx, @NotNull final String teamId) {
    return withResponseCollections(teamInScope(ctx, teamId));
  }

  /**
   * Initializes the tags, players, simulations, scenarios, injects and communications of a team
   * that an endpoint answers as a raw entity. The entity is serialized open-in-view after the
   * commit, when a lazy load on a v2-active table reads nothing; initializing the collections in
   * the transaction gives the response the team's tags, which the team edit form saves back, and
   * the simulations and scenarios the team page counts.
   *
   * <p>Loading the players also loads the eager {@code groups} of each one, a table the scope
   * reaches: read after the commit, those reads run with no scope and find nothing. The response
   * carries only the players' ids and count; the groups load as one subselect, whose rows grow with
   * the membership of those groups, not with the team.
   *
   * <p>The team's injects are the ones of its simulations and scenarios that target it: each
   * inject's eager {@code teams} reads the isolated {@code teams} table, so loaded after the commit
   * the team is no longer among its targets and its injects, their counts and communications come
   * back empty. Reading them here loads those collections while the scope is set (one query per
   * simulation or scenario for its injects, one subselect per eager collection of an inject, and
   * the batch-fetched dependencies of the injects, which grow with their number in batches of the
   * configured batch size); the response then finds them initialized.
   */
  public Team withResponseCollections(@NotNull final Team team) {
    Hibernate.initialize(team.getTags());
    Hibernate.initialize(team.getUsers());
    Hibernate.initialize(team.getExercises());
    Hibernate.initialize(team.getScenarios());
    team.getExercisesInjects();
    team.getScenariosInjects();
    return team;
  }

  /**
   * Loads the players of a team in scope with their tags, teams and organizations, for the endpoint
   * that returns the raw users: {@code tags}, {@code teams} and {@code organizations} are all
   * v2-active, so a lazy load at serialization time fails closed to an empty array. The player edit
   * form is filled from that response, and an empty tag list erased the player's tags on save. Each
   * player is described in the tenant of the team: its organization, capabilities and flags are the
   * ones it holds there.
   */
  public List<User> teamPlayersInScope(@NotNull final TxCtx ctx, @NotNull final String teamId) {
    Team team = teamInScope(ctx, teamId);
    String teamTenantId = team.getTenant().getId();
    return team.getUsers().stream()
        .map(
            player -> {
              Hibernate.initialize(player.getTags());
              Hibernate.initialize(player.getTeams());
              player.loadOrganizations();
              return UserMapper.toResponseView(player, teamTenantId);
            })
        .toList();
  }

  /**
   * Bulk delete of teams, either from an explicit list of ids or from a search input (select all).
   * Contextual teams (owned by a simulation or scenario) are always excluded from the deletion
   * scope, like in the teams list search.
   *
   * <p>Not transactional as a whole: the deletion scope is resolved in a short transaction, then
   * teams are deleted in small independent chunks (with deadlock retry) tracked as a massive
   * operation, so per-entity stream events are suppressed in favor of aggregated progress events.
   *
   * @param input the bulk processing input
   * @return the ids of the deleted teams
   */
  public List<String> bulkDelete(TxCtx ctx, @NotNull final TeamBulkProcessingInput input)
      throws ResourceInUseException {
    if ((CollectionUtils.isEmpty(input.getTeamIdsToProcess())
            && input.getSearchPaginationInput() == null)
        || (!CollectionUtils.isEmpty(input.getTeamIdsToProcess())
            && input.getSearchPaginationInput() != null)) {
      throw new BadRequestException(
          "Either team_ids_to_process or search_pagination_input must be provided, and not both at the same time");
    }
    List<String> teamIdsToDelete =
        bulkDeleteExecutor.resolveInTransaction(
            ctx,
            () -> {
              Specification<Team> specification;
              if (input.getSearchPaginationInput() != null) {
                // Same specification chain as the list search (filter group + text search), so the
                // deletion scope matches exactly what the user sees in the list.
                specification =
                    FilterUtilsJpa.<Team>computeFilterGroupJpa(
                            input.getSearchPaginationInput().getFilterGroup())
                        .and(computeSearchJpa(input.getSearchPaginationInput().getTextSearch()));
              } else {
                specification = SpecificationUtils.hasIdIn(input.getTeamIdsToProcess());
              }
              specification = contextual(false).and(specification);
              if (!CollectionUtils.isEmpty(input.getTeamIdsToIgnore())) {
                List<String> idsToIgnore = input.getTeamIdsToIgnore();
                specification =
                    specification.and((root, query, cb) -> cb.not(root.get("id").in(idsToIgnore)));
              }
              return teamRepository.findAll(specification).stream().map(Team::getId).toList();
            });
    try {
      return bulkDeleteExecutor.deleteInChunks(
          ctx,
          "teams",
          teamIdsToDelete,
          chunk -> deleteAllDetachingInjects(teamRepository.findAllById(chunk)));
    } catch (InvalidDataAccessApiUsageException | TransientObjectException ex) {
      throw new ResourceInUseException(
          "Cannot delete these teams because at least one of them is still in use. Please remove their dependencies first.",
          ex);
    }
  }

  /**
   * Deletes a team of the request's scope and detaches it from its injects. A contextual team is
   * deleted only by a caller who holds the update right on each simulation and scenario it belongs
   * to, the rule {@link TeamContextRightService#requireUpdateRight} applies to a new team.
   *
   * @param caller the user who deletes the team
   * @throws io.openaev.rest.exception.ForbiddenException when the team is contextual and the caller
   *     lacks that right
   * @throws ResourceInUseException when a dependency of the team blocks the delete
   */
  @Transactional(rollbackFor = Exception.class)
  public void deleteTeam(
      @NotNull final TxCtx ctx, @NotNull final User caller, @NotBlank final String teamId)
      throws ResourceInUseException {
    Team team = teamInScope(ctx, teamId);
    if (TRUE.equals(team.getContextual())) {
      teamContextRightServiceProvider
          .getObject()
          .requireUpdateRight(
              team.getTenant().getId(), caller, team.getExercises(), team.getScenarios());
    }
    try {
      deleteAllDetachingInjects(List.of(team));
    } catch (InvalidDataAccessApiUsageException | TransientObjectException ex) {
      throw new ResourceInUseException(
          "Cannot delete this team because it is still in use. Please remove its dependencies first.",
          ex);
    }
  }

  // injects_teams is owning on both the Team and the Inject side, and Inject.teams is EAGER:
  // without this detach, loaded inject collections still reference the team at flush time.
  private void deleteAllDetachingInjects(@NotNull final Iterable<Team> teams) {
    teams.forEach(team -> team.getInjects().forEach(inject -> inject.getTeams().remove(team)));
    teamRepository.deleteAll(teams);
  }

  /** The teams among the given ids that belong to the given tenant. */
  public List<Team> teams(@NotBlank final String tenantId, @NotNull final List<String> teamIds) {
    return teamRepository.findAllByIdInTenant(teamIds, tenantId);
  }

  /** The member user ids of each given team; a team out of the caller's scope is absent. */
  @Transactional(readOnly = true)
  public Map<String, Set<String>> memberUserIdsByTeam(@NotNull final Collection<String> teamIds) {
    Map<String, Set<String>> members = new HashMap<>();
    if (teamIds.isEmpty()) {
      return members;
    }
    for (Team team : getTeamsByIds(List.copyOf(teamIds))) {
      Set<String> userIds = new HashSet<>();
      team.getUsers().forEach(user -> userIds.add(user.getId()));
      members.put(team.getId(), userIds);
    }
    return members;
  }

  /**
   * Fetch teams corresponding to given IDs
   *
   * @param teamIds list of team IDs to fetch
   * @return the found teams as TeamOutput
   */
  public List<TeamOutput> getTeams(@NotNull List<String> teamIds) {
    List<RawTeamIndexing> rawTeams =
        teamRepository.rawTeamByIds(teamIds).stream()
            .sorted(Comparator.comparing(RawTeamIndexing::getTeam_name))
            .toList();
    return rawTeams.stream()
        .map(rt -> TeamOutput.builder().id(rt.getTeam_id()).name(rt.getTeam_name()).build())
        .toList();
  }

  /**
   * Duplicate a contextual team
   *
   * @param teamToCopy the team to copy
   * @return the copied team, not persisted
   */
  public Team copyContextualTeam(Team teamToCopy) {
    Team newTeam = new Team();
    newTeam.setTenant(teamToCopy.getTenant());
    newTeam.setName(teamToCopy.getName());
    newTeam.setDescription(teamToCopy.getDescription());
    newTeam.setTags(CopyObjectListUtils.copy(teamToCopy.getTags(), Tag.class));
    newTeam.setOrganization(teamToCopy.getOrganization());
    // The copy references the saved users: their collections are never copied
    newTeam.setUsers(new ArrayList<>(teamToCopy.getUsers()));
    newTeam.setContextual(teamToCopy.getContextual());
    return newTeam;
  }

  /**
   * Fetch a list of teams with a paginated result
   *
   * @param searchPaginationInput pagination criteria
   * @param teamSpecification team search criteria
   * @return list of found teams
   */
  public Page<TeamOutput> teamPagination(
      @NotNull SearchPaginationInput searchPaginationInput,
      @NotNull final Specification<Team> teamSpecification) {
    TriFunction<Specification<Team>, Specification<Team>, Pageable, Page<TeamOutput>> teamsFunction;

    teamsFunction =
        (Specification<Team> specification,
            Specification<Team> specificationCount,
            Pageable pageable) ->
            this.paginate(
                teamSpecification.and(specification),
                teamSpecification.and(specificationCount),
                pageable);

    return buildPaginationCriteriaBuilder(teamsFunction, searchPaginationInput, Team.class);
  }

  /**
   * Generate the page result for a pagination search
   *
   * @param specification criteria for the team search with pagination
   * @param specificationCount criteria for the count of the whole corresponding search, without
   *     pagination
   * @param pageable JPA pageable criteria
   * @return page of matching teams plus total count of corresponding teams
   */
  private Page<TeamOutput> paginate(
      Specification<Team> specification,
      Specification<Team> specificationCount,
      Pageable pageable) {
    CriteriaBuilder cb = this.entityManager.getCriteriaBuilder();

    CriteriaQuery<Tuple> cq = cb.createTupleQuery();
    Root<Team> teamRoot = cq.from(Team.class);
    select(cb, cq, teamRoot);

    // -- Specification --
    if (specification != null) {
      Predicate predicate = specification.toPredicate(teamRoot, cq, cb);
      if (predicate != null) {
        cq.where(predicate);
      }
    }

    // -- Sorting --
    List<Order> orders = toSortCriteriaBuilder(cb, teamRoot, pageable.getSort());
    cq.orderBy(orders);

    // Type Query
    TypedQuery<Tuple> query = entityManager.createQuery(cq);

    // -- Pagination --
    query.setFirstResult((int) pageable.getOffset());
    query.setMaxResults(pageable.getPageSize());

    // -- EXECUTION --
    List<TeamOutput> teams = execution(query);

    // -- Count Query --
    Long total = countQuery(cb, this.entityManager, Team.class, specificationCount);

    return new PageImpl<>(teams, pageable, total);
  }

  /**
   * Fetch a list of teams matching some criteria
   *
   * @param specification criteria to fetch matching teams
   * @return teams found, as TeamOutput
   */
  public List<TeamOutput> find(Specification<Team> specification) {
    CriteriaQuery<Tuple> cq = getTupleCriteriaQuery(specification);
    TypedQuery<Tuple> query = entityManager.createQuery(cq);
    return execution(query);
  }

  /**
   * Generate a criteria builder from a specification
   *
   * @param specification criteria for team search
   * @return the built criteria builder
   */
  private CriteriaQuery<Tuple> getTupleCriteriaQuery(Specification<Team> specification) {
    CriteriaBuilder cb = this.entityManager.getCriteriaBuilder();

    CriteriaQuery<Tuple> cq = cb.createTupleQuery();
    Root<Team> teamRoot = cq.from(Team.class);
    select(cb, cq, teamRoot);

    if (specification != null) {
      Predicate predicate = specification.toPredicate(teamRoot, cq, cb);
      if (predicate != null) {
        cq.where(predicate);
      }
    }
    return cq;
  }

  /**
   * Fetch teams corresponding to given IDs
   *
   * @param teamIds list of team IDs to fetch
   * @return the found teams
   */
  public List<Team> getTeamsByIds(List<String> teamIds) {
    return teamRepository.findAllById(teamIds);
  }

  private List<User> playersOfTenant(Team team, List<String> userIds) {
    // Players of a team are members of the team's tenant: other ids are ignored.
    List<User> members = tenantUserService.findMembers(team.getTenant().getId(), userIds);
    // Reserved service/connector accounts are system users, never players: silently drop them so
    // team membership stays consistent with the player lists that hide them.
    return ReservedKeyValidator.excludeReservedUsers(members);
  }

  private void removeUsersFromTeamActivations(String teamId, List<String> userIds) {
    if (CollectionUtils.isEmpty(userIds)) {
      return;
    }
    exerciseTeamUserRepository.deleteByTeamIdAndUserIds(teamId, userIds);
    scenarioTeamUserRepository.deleteByTeamIdAndUserIds(teamId, userIds);
  }

  // -- UPDATE --

  /**
   * Replaces the players of a team in scope. Only members of the team's tenant are linked: any
   * other id is dropped, as an unknown one. A player who leaves the team leaves its simulation and
   * scenario audiences too.
   *
   * @return the saved team, with the collections its response serializes
   */
  @Transactional(rollbackFor = Exception.class)
  public Team updatePlayers(
      @NotNull final TxCtx ctx,
      @NotBlank final String teamId,
      @NotNull final List<String> nextUserIds) {
    Team team = teamInScope(ctx, teamId);
    List<User> nextTeamUsers = playersOfTenant(team, nextUserIds);
    List<String> nextTeamUserIds = nextTeamUsers.stream().map(User::getId).toList();
    List<String> removedUserIds =
        team.getUsers().stream()
            .map(User::getId)
            .filter(existingUserId -> !nextTeamUserIds.contains(existingUserId))
            .toList();

    removeUsersFromTeamActivations(teamId, removedUserIds);

    // The deletes above clear the persistence context, so the team loaded before them is stale:
    // saving it would merge its obsolete exerciseTeamUsers collection (cascade = ALL) and
    // re-insert the audience rows just deleted. Reload it so the entity matches the database.
    Team refreshedTeam = removedUserIds.isEmpty() ? team : teamInScope(ctx, teamId);
    refreshedTeam.setUsers(nextTeamUsers);
    return withResponseCollections(teamRepository.save(refreshedTeam));
  }

  /**
   * Appends users to the players of the team and saves it, so that the simulation and scenario
   * services write a team through its own service. Only members of the team's tenant, other than
   * the reserved accounts, are linked: any other id is dropped, as an unknown one.
   *
   * @param team the team, loaded by the caller in its tenant
   * @return the users added
   */
  @Transactional(rollbackFor = Exception.class)
  public List<User> addPlayers(@NotNull final Team team, @NotNull final List<String> userIds) {
    List<User> players = playersOfTenant(team, userIds);
    team.getUsers().addAll(players);
    teamRepository.save(team);
    return players;
  }

  /**
   * Removes the given users from the players of the team and saves it, so that the simulation and
   * scenario services write a team through its own service. The simulation and scenario audiences
   * of the team are not changed here: the caller removes the users from them.
   *
   * @param team the team, loaded by the caller in its tenant
   * @param players the users to remove; a user who is not a player of the team is ignored
   */
  @Transactional(rollbackFor = Exception.class)
  public void removePlayers(@NotNull final Team team, @NotNull final List<User> players) {
    team.getUsers().removeAll(players);
    teamRepository.save(team);
  }
}
