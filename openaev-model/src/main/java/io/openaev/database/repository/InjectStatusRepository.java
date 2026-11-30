package io.openaev.database.repository;

import io.openaev.database.model.InjectStatus;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface InjectStatusRepository
    extends CrudRepository<InjectStatus, String>, JpaSpecificationExecutor<InjectStatus> {

  @NotNull
  Optional<InjectStatus> findById(@NotNull String id);

  Optional<InjectStatus> findByInjectId(@NotNull String injectId);

  /**
   * The execution status name of many injects at once, with the number of targets each was
   * dispatched to and whether they were agents (to show the reader's status). The attack-path graph
   * read ships every execution's "did it actually run" status, so resolving it per row would be one
   * query per visible execution. Injects with no status row yet simply do not appear.
   *
   * @param injectIds the injects whose status name is wanted
   * @return one row per inject that has a status: {@code [injectId, statusName, expectedAgentCount
   *     or null, injector_contract_needs_executor or null]}
   */
  @Query(
      "SELECT i.id, istatus.name, istatus.expectedAgentCount, c.needsExecutor"
          + " FROM InjectStatus istatus JOIN istatus.inject i LEFT JOIN i.injectorContract c"
          + " WHERE i.id IN :injectIds AND istatus.name IS NOT NULL")
  List<Object[]> findStatusNamesAndExpectedAgentCountsByInjectIds(
      @Param("injectIds") Collection<String> injectIds);

  /**
   * The injects an injector instance received (status PENDING: its process acknowledged them)
   * before the given instant and has not completed. Used when that instance reports a process start
   * later than this instant: the process that held them is gone, and nothing would ever complete
   * them.
   *
   * @param injectorId the injector instance id
   * @param tenantId the tenant of the injector instance
   * @param before the start time of the new process
   * @return the statuses of the injects lost by the previous process
   */
  @Query(
      "SELECT istatus FROM InjectStatus istatus"
          + " WHERE istatus.inject.injector.id = :injectorId"
          + " AND istatus.inject.tenant.id = :tenantId"
          + " AND istatus.name = io.openaev.database.model.ExecutionStatus.PENDING"
          + " AND istatus.trackingSentDate < :before")
  List<InjectStatus> findPendingByInjectorSentBefore(
      @Param("injectorId") String injectorId,
      @Param("tenantId") String tenantId,
      @Param("before") Instant before);

  @Modifying(clearAutomatically = true)
  @Query("delete from InjectStatus i where i.id in :ids")
  void deleteAllByIds(@Param("ids") List<String> ids);

  @Query(
      "SELECT COUNT(DISTINCT istatus.inject.id) FROM InjectStatus istatus"
          + " WHERE istatus.inject.exercise.id = :simulationId"
          + " AND istatus.trackingSentDate >= :since")
  long countLaunchedInjectsSince(
      @Param("simulationId") String simulationId, @Param("since") Instant since);
}
