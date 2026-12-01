package io.openaev.database.repository;

import io.openaev.database.model.AsmSource;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.repository.CrudRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface AsmSourceRepository
    extends CrudRepository<AsmSource, String>, JpaSpecificationExecutor<AsmSource> {

  Optional<AsmSource> findById(String id);

}
