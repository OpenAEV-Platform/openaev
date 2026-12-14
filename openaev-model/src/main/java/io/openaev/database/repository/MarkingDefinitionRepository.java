package io.openaev.database.repository;

import io.openaev.database.model.MarkingDefinition;
import jakarta.validation.constraints.NotNull;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.util.Assert;

@Repository
public interface MarkingDefinitionRepository
    extends CrudRepository<MarkingDefinition, String>, JpaSpecificationExecutor<MarkingDefinition> {

  Optional<MarkingDefinition> findByTypeAndDefinitionAndTenantId(
      String type, String definition, String tenantId);

  List<MarkingDefinition> findAllByTenantId(String tenantId);

  /** The definition of a tenant that carries this STIX id, the name OpenCTI gives the marking. */
  Optional<MarkingDefinition> findByStixIdAndTenantId(String stixId, String tenantId);

  /** The marking definitions among the given ids that belong to the given tenant. */
  @NotNull
  List<MarkingDefinition> findAllByIdInAndTenantId(
      @NotNull Collection<String> ids, @NotNull String tenantId);

  /**
   * The marking definitions among the given ids that belong to the given tenant. Refuses a null id
   * list, as {@code findAllById} does.
   */
  @NotNull
  default List<MarkingDefinition> findAllByIdInTenant(
      Collection<String> ids, @NotNull String tenantId) {
    Assert.notNull(ids, "Ids must not be null");
    return findAllByIdInAndTenantId(ids, tenantId);
  }

  @Query(
      """
      SELECT (count(md) > 0)
      FROM MarkingDefinition md
      WHERE lower(md.type) = lower(:type)
        AND lower(md.definition) = lower(:definition)
        AND md.tenant.id = :tenantId
        AND (:ignoredId IS NULL OR md.id <> :ignoredId)
      """)
  boolean existsByTypeAndDefinitionAndTenantIdExcludingId(
      @Param("type") String type,
      @Param("definition") String definition,
      @Param("tenantId") String tenantId,
      @Param("ignoredId") String ignoredId);

  @Query(
      """
      SELECT (count(md) > 0)
      FROM MarkingDefinition md
      WHERE lower(md.type) = lower(:type)
        AND md.order = :order
        AND md.tenant.id = :tenantId
        AND (:ignoredId IS NULL OR md.id <> :ignoredId)
      """)
  boolean existsByTypeAndOrderAndTenantIdExcludingId(
      @Param("type") String type,
      @Param("order") int order,
      @Param("tenantId") String tenantId,
      @Param("ignoredId") String ignoredId);

  /**
   * Takes a PostgreSQL transaction-scoped advisory lock keyed on {@code key} and returns once it is
   * held. {@code MarkingDefinitionService} takes it before checking that an order of a type is free
   * and writing it, so two transactions placing a definition at one order of one type in a tenant
   * serialise and the second one finds the first one's definition. The lock auto-releases at commit
   * or rollback and holds across API nodes. Must run inside a transaction. Native because JPQL
   * cannot call {@code pg_advisory_xact_lock}; it reads and writes no row, so no session side
   * effect is lost.
   */
  @Query(value = "SELECT 1 FROM (SELECT pg_advisory_xact_lock(:key)) AS locked", nativeQuery = true)
  Integer lockTypeOrders(@Param("key") long key);
}
