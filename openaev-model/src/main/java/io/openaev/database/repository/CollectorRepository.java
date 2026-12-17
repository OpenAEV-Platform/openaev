package io.openaev.database.repository;

import io.openaev.database.model.Collector;
import io.openaev.database.model.ConnectorCompositeId;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface CollectorRepository
    extends CrudRepository<Collector, ConnectorCompositeId>, JpaSpecificationExecutor<Collector> {

  Optional<Collector> findByIdAndTenantId(@NotNull String id, @NotNull String tenantId);

  /** Finds a collector by its ID only. Tenant scoping is handled by the v2 SQL inspector. */
  @Query("SELECT c FROM Collector c WHERE c.id = :id")
  Optional<Collector> findByCollectorId(@Param("id") @NotNull String id);

  /**
   * Deletes a collector by its ID only. Tenant scoping is handled by the v2 SQL inspector, which
   * rewrites this DELETE the same way it rewrites SELECTs on active tables.
   */
  @Modifying
  @Query("DELETE FROM Collector c WHERE c.id = :id")
  void deleteByCollectorId(@Param("id") String id);

  /**
   * Security-platform collectors of the tenant, without the collectors whose connector instance is
   * stopped or stopping. A collector with no connector instance is kept.
   *
   * <p>Native query with an explicit tenant. This is called from InjectsExecutionJob (background
   * scheduler) via buildAndSaveInjectExpectations().
   */
  @Query(
      nativeQuery = true,
      value =
          """
              SELECT c.* FROM collectors c
              LEFT JOIN connector_instances instance
                ON instance.connector_instance_id = c.collector_connector_instance
                AND instance.tenant_id = c.tenant_id
              WHERE c.tenant_id = :tenantId
              AND c.collector_security_platform IS NOT NULL
              AND (instance.connector_instance_id IS NULL
                OR (instance.connector_instance_current_status <> 'stopped'
                  AND instance.connector_instance_requested_status IS DISTINCT FROM 'stopping'))
              """)
  List<Collector> findAllActiveByTenantIdAndSecurityPlatformIsNotNull(
      @Param("tenantId") @NotNull String tenantId);

  /**
   * The connector instance a registered collector was deployed from, and its catalog connector.
   * Null when the collector is not registered in the tenant or has no connector instance.
   */
  @Query(
      nativeQuery = true,
      value =
          """
              SELECT instance.connector_instance_id AS connectorInstanceId,
                instance.connector_instance_catalog_id AS catalogConnectorId
              FROM collectors c
              JOIN connector_instances instance
                ON instance.connector_instance_id = c.collector_connector_instance
              WHERE c.collector_id = :collectorId
              AND c.tenant_id = :tenantId
              """)
  ConnectorInstanceConfigurationRepository.ConnectorIdsFromDatabase
      findConnectorInstanceIdsByCollectorIdAndTenantId(
          @Param("collectorId") @NotNull String collectorId,
          @Param("tenantId") @NotNull String tenantId);
}
