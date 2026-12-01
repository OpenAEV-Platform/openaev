package io.openaev.database.repository;

import io.openaev.database.model.AsmFinding;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.repository.CrudRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface AsmFindingRepository
    extends CrudRepository<AsmFinding, String>, JpaSpecificationExecutor<AsmFinding> {

  Optional<AsmFinding> findById(String id);

}
