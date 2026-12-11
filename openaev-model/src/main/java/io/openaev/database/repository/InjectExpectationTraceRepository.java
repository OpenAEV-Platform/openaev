package io.openaev.database.repository;

import io.openaev.database.model.InjectExpectationTrace;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface InjectExpectationTraceRepository
    extends CrudRepository<InjectExpectationTrace, String>,
        JpaSpecificationExecutor<InjectExpectationTrace> {

  // Accepts several expectation ids: used to roll an asset (endpoint) expectation's
  // alerts up from its child agent expectations, which is where the collector actually
  // attaches the traces (the asset row carries none of its own). Single-expectation
  // lookups simply pass a singleton collection.
  @Query(
      "select t from InjectExpectationTrace t where t.injectExpectation.id in :expectationIds and t.securityPlatform.id = :sourceId")
  List<InjectExpectationTrace> findByExpectationsAndSecurityPlatform(
      @Param("expectationIds") final Collection<String> expectationIds,
      @Param("sourceId") final String sourceId);

  /** One collected alert and the inject whose expectation it answered. */
  interface AlertInjectRow {
    String getAlertLink();

    String getInjectId();

    String getInjectTitle();

    String getExerciseId();
  }

  // The reverse alert lookup of the XTM counterpart contract: which injects a collected alert
  // answered, newest alert first, so the first row per link is the pivot.
  @Query(
      "select t.alertLink as alertLink, i.id as injectId, i.title as injectTitle,"
          + " e.id as exerciseId from InjectExpectationTrace t join t.injectExpectation ie"
          + " join ie.inject i left join i.exercise e where t.alertLink in :alertLinks"
          + " order by t.alertDate desc")
  List<AlertInjectRow> findAlertInjectsByAlertLinkIn(
      @Param("alertLinks") final Collection<String> alertLinks);

  @Query("select t from InjectExpectationTrace t where t.injectExpectation.id in :expectationIds")
  List<InjectExpectationTrace> findByInjectExpectationIdIn(
      @Param("expectationIds") final Collection<String> expectationIds);

  @Query(
      "select t from InjectExpectationTrace t where t.injectExpectation.id = :expectationId and t.securityPlatform.id = :sourceId and t.alertName = :alertName and t.alertLink = :alertLink")
  InjectExpectationTrace findByAlertLinkAndAlertNameAndSecurityPlatformAndInjectExpectation(
      @Param("alertLink") final String alertLink,
      @Param("alertName") final String alertName,
      @Param("sourceId") final String sourceId,
      @Param("expectationId") final String expectationId);

  @Modifying
  @Query(
      value =
          "INSERT INTO injects_expectations_traces (inject_expectation_trace_id, inject_expectation_trace_expectation, inject_expectation_trace_source_id, inject_expectation_trace_alert_link, inject_expectation_trace_alert_name, inject_expectation_trace_date, inject_expectation_trace_match_type, inject_expectation_trace_metadata, inject_expectation_trace_created_at, inject_expectation_trace_updated_at) "
              + "VALUES (:id, :expectationId, :securityPlatformId, :alertLink, :alertName, :alertDate, :matchType, CAST(:metadata AS jsonb), :createdAtDate, :updatedAtDate) "
              + "ON CONFLICT (inject_expectation_trace_expectation, inject_expectation_trace_source_id, inject_expectation_trace_alert_name, inject_expectation_trace_alert_link) DO NOTHING",
      nativeQuery = true)
  void insertIfNotExists(
      @Param("id") String id,
      @Param("expectationId") String expectationId,
      @Param("securityPlatformId") String securityPlatformId,
      @Param("alertLink") String alertLink,
      @Param("alertName") String alertName,
      @Param("alertDate") Instant alertDate,
      @Param("matchType") String matchType,
      @Param("metadata") String metadata,
      @Param("createdAtDate") Instant createdAtDate,
      @Param("updatedAtDate") Instant updatedAtDate);
}
