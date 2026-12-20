package io.openaev.database.repository;

import io.openaev.database.model.Communication;
import jakarta.validation.constraints.NotNull;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface CommunicationRepository
    extends CrudRepository<Communication, String>, JpaSpecificationExecutor<Communication> {

  @NotNull
  Optional<Communication> findById(@NotNull String id);

  List<Communication> findByInjectId(@NotNull String injectId);

  boolean existsByIdentifierAndInjectTenantId(String identifier, String tenantId);

  @Query("SELECT COUNT(c) FROM Communication c WHERE c.inject.exercise.id = :exerciseId")
  long countByExerciseId(@Param("exerciseId") String exerciseId);

  @Query(
      "SELECT c.inject.id AS injectId, COUNT(c) AS communicationsNumber,"
          + " SUM(CASE WHEN c.ack = false THEN 1 ELSE 0 END) AS communicationsNotAckNumber"
          + " FROM Communication c WHERE c.inject.id IN :injectIds GROUP BY c.inject.id")
  List<InjectCommunicationsCount> countByInjectIds(
      @Param("injectIds") Collection<String> injectIds);

  interface InjectCommunicationsCount {
    String getInjectId();

    long getCommunicationsNumber();

    long getCommunicationsNotAckNumber();
  }
}
