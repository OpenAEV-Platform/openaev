package io.openaev.database.repository;

import io.openaev.database.model.CollectorMitigation;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.repository.CrudRepository;
import org.springframework.stereotype.Repository;

/**
 * The mitigations collectors import. Typed on {@link CollectorMitigation}, so its queries never see
 * the action and inject mitigations of the same table.
 */
@Repository
public interface CollectorMitigationRepository
    extends CrudRepository<CollectorMitigation, String>,
        JpaSpecificationExecutor<CollectorMitigation> {

  @NotNull
  Optional<CollectorMitigation> findById(@NotNull String id);

  Optional<CollectorMitigation> findByExternalId(@NotNull String externalId);

  List<CollectorMitigation> findAllByExternalIdInIgnoreCase(List<String> externalIds);

  Optional<CollectorMitigation> findByStixId(@NotNull String stixId);
}
