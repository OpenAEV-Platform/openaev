package io.openaev.database.repository;

import io.openaev.database.model.ActionMitigation;
import io.openaev.database.model.CollectorMitigation;
import io.openaev.database.model.InjectMitigation;
import io.openaev.database.model.Mitigation;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface MitigationRepository extends CrudRepository<Mitigation, String> {

  // -- ACTION --

  @Query(
      "SELECT m FROM ActionMitigation m WHERE m.tenant.id = :tenantId"
          + " AND m.injectorContract.compositeId.id = :actionId ORDER BY m.createdAt")
  List<ActionMitigation> findActionMitigations(
      @Param("tenantId") String tenantId, @Param("actionId") String actionId);

  @Query(
      "SELECT m FROM ActionMitigation m WHERE m.tenant.id = :tenantId"
          + " AND m.injectorContract.compositeId.id = :actionId AND m.id = :mitigationId")
  Optional<ActionMitigation> findActionMitigation(
      @Param("tenantId") String tenantId,
      @Param("actionId") String actionId,
      @Param("mitigationId") String mitigationId);

  // -- INJECT --

  @Query(
      "SELECT m FROM InjectMitigation m WHERE m.tenant.id = :tenantId"
          + " AND m.inject.id = :injectId ORDER BY m.createdAt")
  List<InjectMitigation> findInjectMitigations(
      @Param("tenantId") String tenantId, @Param("injectId") String injectId);

  @Query(
      "SELECT m FROM InjectMitigation m WHERE m.tenant.id = :tenantId"
          + " AND m.inject.id = :injectId AND m.id = :mitigationId")
  Optional<InjectMitigation> findInjectMitigation(
      @Param("tenantId") String tenantId,
      @Param("injectId") String injectId,
      @Param("mitigationId") String mitigationId);

  // -- COLLECTOR --

  @Query(
      "SELECT DISTINCT m FROM CollectorMitigation m JOIN m.attackPatterns ap"
          + " WHERE m.tenant.id = :tenantId AND ap.id IN :attackPatternIds ORDER BY m.name")
  List<CollectorMitigation> findCollectorMitigationsByAttackPatterns(
      @Param("tenantId") String tenantId,
      @Param("attackPatternIds") Collection<String> attackPatternIds);
}
