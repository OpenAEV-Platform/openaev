package io.openaev.database.repository;

import io.openaev.database.model.lab.LabRun;
import io.openaev.database.model.lab.LabRunStatus;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

public interface LabRunRepository extends Repository<LabRun, String> {

  LabRun save(LabRun labRun);

  void delete(LabRun labRun);

  /** With {@link LabRunStatus#OPEN}: the runs that hold VMs, counted in the quota. */
  List<LabRun> findByTenantIdAndStatusIn(String tenantId, Collection<LabRunStatus> statuses);

  /** With {@link LabRunStatus#OPEN}: the runs that hold one of these lab endpoints. */
  @Query(
      "SELECT DISTINCT r FROM LabRun r JOIN r.assets a"
          + " WHERE r.tenant.id = :tenantId AND r.status IN :statuses AND a.id IN :assetIds")
  List<LabRun> findByTenantIdAndStatusInAndAssetIdIn(
      @Param("tenantId") String tenantId,
      @Param("statuses") Collection<LabRunStatus> statuses,
      @Param("assetIds") Collection<String> assetIds);

  /** Empty when the atomic testing runs on real assets. */
  Optional<LabRun> findByTenantIdAndInjectId(String tenantId, String injectId);
}
