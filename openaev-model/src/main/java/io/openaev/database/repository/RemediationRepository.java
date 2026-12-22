package io.openaev.database.repository;

import io.openaev.database.model.remediation.Remediation;
import java.util.Optional;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

public interface RemediationRepository extends Repository<Remediation, String> {

  // The contract id is read through the link, as the entity has no separate id field.
  @Query(
      "SELECT r FROM Remediation r WHERE r.tenant.id = :tenantId"
          + " AND r.injectorContract.compositeId.id = :injectorContractId")
  Optional<Remediation> findByTenantIdAndInjectorContractId(
      @Param("tenantId") String tenantId, @Param("injectorContractId") String injectorContractId);

  Remediation save(Remediation remediation);

  void delete(Remediation remediation);
}
