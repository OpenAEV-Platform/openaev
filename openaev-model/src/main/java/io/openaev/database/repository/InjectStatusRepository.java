package io.openaev.database.repository;

import io.openaev.database.model.ExecutionTraceAction;
import io.openaev.database.model.ExecutionTraceStatus;
import io.openaev.database.model.InjectStatus;
import jakarta.persistence.QueryHint;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.hibernate.jpa.HibernateHints;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface InjectStatusRepository
    extends CrudRepository<InjectStatus, String>, JpaSpecificationExecutor<InjectStatus> {

  @NotNull
  Optional<InjectStatus> findById(@NotNull String id);

  Optional<InjectStatus> findByInjectId(@NotNull String injectId);

  @Query(
      "SELECT s.inject.id AS injectId, s.trackingEndDate AS endDate FROM InjectStatus s"
          + " WHERE s.inject.id IN :injectIds AND s.trackingEndDate IS NOT NULL")
  List<InjectEndDate> findEndDatesByInjectIds(@Param("injectIds") Collection<String> injectIds);

  /** When each agent of many injects finished: the time of its first trace of the action. */
  @Query(
      "SELECT s.inject.id AS injectId, t.agent.id AS agentId, MIN(t.time) AS endDate"
          + " FROM InjectStatus s JOIN s.traces t"
          + " WHERE s.inject.id IN :injectIds AND t.agent IS NOT NULL AND t.action = :action"
          + " GROUP BY s.inject.id, t.agent.id")
  List<AgentEndDate> findAgentEndDatesByInjectIds(
      @Param("injectIds") Collection<String> injectIds,
      @Param("action") ExecutionTraceAction action);

  /** The traces of many injects that carry one of the given statuses, oldest first. */
  @Query(
      "SELECT s.inject.id AS injectId, t.agent.id AS agentId, t.message AS message,"
          + " t.identifiers AS identifiers"
          + " FROM InjectStatus s JOIN s.traces t"
          + " WHERE s.inject.id IN :injectIds AND t.status IN :statuses"
          + " ORDER BY t.time, t.id")
  List<InjectTraceMessage> findTraceMessagesByInjectIds(
      @Param("injectIds") Collection<String> injectIds,
      @Param("statuses") Collection<ExecutionTraceStatus> statuses);

  /**
   * The traces of many injects written by no agent, oldest first. A stream, read inside the
   * caller's transaction: the messages can hold a whole scan output, so they are never all held at
   * once.
   */
  @QueryHints(@QueryHint(name = HibernateHints.HINT_FETCH_SIZE, value = "100"))
  @Query(
      "SELECT s.inject.id AS injectId, t.message AS message, t.identifiers AS identifiers"
          + " FROM InjectStatus s JOIN s.traces t"
          + " WHERE s.inject.id IN :injectIds AND t.agent IS NULL"
          + " ORDER BY t.time, t.id")
  Stream<AgentlessTrace> streamAgentlessTracesByInjectIds(
      @Param("injectIds") Collection<String> injectIds);

  interface InjectEndDate {
    String getInjectId();

    Instant getEndDate();
  }

  interface AgentEndDate {
    String getInjectId();

    String getAgentId();

    Instant getEndDate();
  }

  interface InjectTraceMessage {
    String getInjectId();

    String getAgentId();

    String getMessage();

    /** The assets an agentless trace is about; none when it is about the whole inject. */
    String[] getIdentifiers();
  }

  interface AgentlessTrace {
    String getInjectId();

    String getMessage();

    String[] getIdentifiers();
  }

  /**
   * The execution status name of many injects at once, with the number of agents each was
   * dispatched to (to show the reader's status). The attack-path graph read ships every execution's
   * "did it actually run" status, so resolving it per row would be one query per visible execution.
   * Injects with no status row yet simply do not appear.
   *
   * @param injectIds the injects whose status name is wanted
   * @return one row per inject that has a status: {@code [injectId, statusName, expectedAgentCount
   *     or null]}
   */
  @Query(
      "SELECT istatus.inject.id, istatus.name, istatus.expectedAgentCount FROM InjectStatus istatus"
          + " WHERE istatus.inject.id IN :injectIds AND istatus.name IS NOT NULL")
  List<Object[]> findStatusNamesAndExpectedAgentCountsByInjectIds(
      @Param("injectIds") Collection<String> injectIds);

  /**
   * The injects, among these, dispatched to agents ({@code injector_contract_needs_executor}). An
   * inject with no contract is not.
   */
  @Query(
      "SELECT s.inject.id FROM InjectStatus s WHERE s.inject.id IN :injectIds"
          + " AND s.inject.injectorContract.needsExecutor = true")
  List<String> findThroughAgentInjectIds(@Param("injectIds") Collection<String> injectIds);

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
