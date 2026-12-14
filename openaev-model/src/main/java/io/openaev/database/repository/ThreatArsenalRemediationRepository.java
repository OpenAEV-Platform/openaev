package io.openaev.database.repository;

import io.openaev.database.model.remediation.ThreatArsenalRemediation;
import java.util.Optional;
import org.springframework.data.repository.Repository;

public interface ThreatArsenalRemediationRepository
    extends Repository<ThreatArsenalRemediation, String> {

  Optional<ThreatArsenalRemediation> findByTenantIdAndInjectorContractId(
      String tenantId, String injectorContractId);

  ThreatArsenalRemediation save(ThreatArsenalRemediation remediation);

  void delete(ThreatArsenalRemediation remediation);
}
