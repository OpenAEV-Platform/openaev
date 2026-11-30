package io.openaev.database.repository;

import io.openaev.database.model.ConnectorCompositeId;
import io.openaev.database.model.Executor;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface ExecutorRepository extends CrudRepository<Executor, ConnectorCompositeId> {

  @Query("SELECT e FROM Executor e WHERE e.id = :id")
  Optional<Executor> findByExecutorId(@Param("id") @NotNull String id);

  Optional<Executor> findByType(@NotNull String type);

  @Modifying
  @Query("DELETE FROM Executor e WHERE e.id = :id")
  void deleteByExecutorId(@Param("id") String id);

  /**
   * Moves the heartbeat of one executor without loading it: a single bulk update, so no entity
   * listener nor audit event fires for what is a liveness signal, not a change of the executor.
   */
  @Modifying
  @Query(
      "UPDATE Executor e SET e.updatedAt = :updatedAt WHERE e.id = :id AND e.tenantId = :tenantId")
  int touchUpdatedAt(
      @Param("id") String id,
      @Param("tenantId") String tenantId,
      @Param("updatedAt") Instant updatedAt);
}
