package io.openaev.database.repository;

import io.openaev.database.model.Team;
import io.openaev.database.raw.RawTeamIndexing;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.util.Assert;

@Repository
public interface TeamRepository
    extends JpaRepository<Team, String>, JpaSpecificationExecutor<Team> {

  @NotNull
  Optional<Team> findById(@NotNull String id);

  @NotNull
  Optional<Team> findByNameAndTenantIdIn(
      @NotNull final String name, @NotNull final Collection<String> tenantIds);

  @NotNull
  List<Team> findAllByNameIgnoreCaseAndTenantIdIn(
      @NotNull final String name, @NotNull final Collection<String> tenantIds);

  @Query(
      "SELECT team FROM Team team where lower(team.name) = lower(:name) and team.contextual = false and team.tenant.id in :tenantIds")
  List<Team> findByNameIgnoreCaseAndNotContextual(
      @NotNull final String name, @NotNull final Collection<String> tenantIds);

  @Query(
      value =
          "SELECT team_id, team_name "
              + "FROM teams "
              + "WHERE team_id IN :ids ORDER BY team_name;",
      nativeQuery = true)
  List<RawTeamIndexing> rawTeamByIds(@Param("ids") List<String> ids);

  @Query(
      value =
          "SELECT teams.team_id, teams.team_name, teams.team_description, teams.team_created_at, teams.team_updated_at, teams.team_organization, "
              + "       team_contextual, "
              + "       coalesce(array_agg(DISTINCT teams_tags.tag_id) FILTER ( WHERE teams_tags.tag_id IS NOT NULL ), '{}') as team_tags, "
              + "       coalesce(array_agg(DISTINCT users_teams.user_id) FILTER ( WHERE users_teams.user_id IS NOT NULL ), '{}') as team_users "
              + "FROM teams "
              + "LEFT JOIN teams_tags ON teams_tags.team_id = teams.team_id "
              + "LEFT JOIN users_teams ON users_teams.team_id = teams.team_id "
              + "WHERE teams.tenant_id IN :tenantIds "
              + "GROUP BY teams.team_id ;",
      nativeQuery = true)
  List<RawTeamIndexing> rawTeams(@Param("tenantIds") Collection<String> tenantIds);

  @NotNull
  Page<Team> findAll(@NotNull Specification<Team> spec, @NotNull Pageable pageable);

  @Query(
      value =
          "SELECT DISTINCT i.inject_exercise, t.team_id, t.team_name "
              + "FROM teams t "
              + "INNER JOIN injects_teams it ON t.team_id = it.team_id "
              + "INNER JOIN injects i ON it.inject_id = i.inject_id "
              + "WHERE i.inject_exercise in :exerciseIds",
      nativeQuery = true)
  List<Object[]> teamsByExerciseIds(Set<String> exerciseIds);

  @Query(
      value =
          "SELECT DISTINCT it.inject_id, t.team_id, t.team_name "
              + "FROM teams t "
              + "INNER JOIN injects_teams it ON t.team_id = it.team_id "
              + "WHERE it.inject_id in :injectIds",
      nativeQuery = true)
  List<Object[]> teamsByInjectIds(Set<String> injectIds);

  @Query(
      "SELECT t FROM Inject i"
          + " JOIN i.teams t"
          + " WHERE ("
          + "   :simulationOrScenarioId is NULL AND i.exercise.id is NULL AND i.scenario.id IS NULL"
          + "   OR (i.exercise.id = :simulationOrScenarioId"
          + "   OR i.scenario.id = :simulationOrScenarioId)"
          + " ) AND (:name IS NULL OR lower(t.name) LIKE lower(concat('%', cast(coalesce(:name, '') as string), '%')))"
          + " AND i.tenant.id in :tenantIds")
  List<Team> findAllBySimulationOrScenarioIdAndName(
      String simulationOrScenarioId, String name, Collection<String> tenantIds);

  @Query(
      value =
          "SELECT DISTINCT t.team_id, t.team_name, t.team_description, t.team_created_at, t.team_updated_at, t.team_organization, t.team_contextual, t.tenant_id "
              + "FROM teams t "
              + "WHERE (EXISTS (SELECT 1 FROM injects_teams it WHERE it.team_id = t.team_id) "
              + "OR EXISTS (SELECT 1 FROM exercises_teams et WHERE et.team_id = t.team_id) "
              + "OR EXISTS (SELECT 1 FROM scenarios_teams st WHERE st.team_id = t.team_id)) "
              + "AND t.tenant_id IN :tenantIds;",
      nativeQuery = true)
  List<Team> findAllTeamsForAtomicTestingsSimulationsAndScenarios(
      @Param("tenantIds") Collection<String> tenantIds);

  @Query(
      value =
          "SELECT t.team_id, t.team_name, t.team_updated_at, t.team_created_at, t.tenant_id "
              + "FROM teams t "
              + "WHERE t.team_updated_at > :from ORDER BY t.team_updated_at LIMIT :limit;",
      nativeQuery = true)
  List<RawTeamIndexing> findForIndexing(@Param("from") Instant from, @Param("limit") int limit);

  Optional<Team> findByIdAndTenantId(@NotNull String id, @NotNull String tenantId);

  @NotNull
  List<Team> findAllByIdInAndTenantId(@NotNull Collection<String> ids, @NotNull String tenantId);

  /**
   * The teams among the given ids that belong to the given tenant. A null id list is refused with
   * an {@code IllegalArgumentException} ("Ids must not be null"), as {@code findAllById} does,
   * which the REST layer answers with a 400.
   */
  @NotNull
  default List<Team> findAllByIdInTenant(Collection<String> ids, @NotNull String tenantId) {
    Assert.notNull(ids, "Ids must not be null");
    return findAllByIdInAndTenantId(ids, tenantId);
  }

  /**
   * By-id read keyed on a request's resolved tenant scope, so the row read and the row written
   * agree whatever the route.
   */
  Optional<Team> findByIdAndTenantIdIn(@NotNull String id, @NotNull Collection<String> tenantIds);

  boolean existsByIdAndTenantId(@NotNull String id, @NotNull String tenantId);

  /**
   * Bulk delete: the database cascades to the links and the expectations of the teams. It skips the
   * listener chain, so the caller publishes the index and stream events of the teams.
   */
  @Modifying
  @Query("DELETE FROM Team t WHERE t.id IN :teamIds")
  void deleteAllByIds(@Param("teamIds") @NotNull Collection<String> teamIds);
}
