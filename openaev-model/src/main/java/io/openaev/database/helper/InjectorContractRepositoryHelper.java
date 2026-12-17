package io.openaev.database.helper;

import io.openaev.database.model.InjectorContract;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.Query;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Repository;

/**
 * Repository helper for complex injector contract queries.
 *
 * <p>This helper provides custom query operations for {@link InjectorContract} entities that
 * require dynamic SQL generation or complex joins not easily expressed through Spring Data JPA
 * repository methods.
 *
 * @see InjectorContract
 */
@Repository
public class InjectorContractRepositoryHelper {

  @PersistenceContext private EntityManager entityManager;

  /**
   * Searches for injector contracts matching an attack pattern and platform-architecture
   * constraints.
   *
   * <p>This method performs a complex query that joins injector contracts with payloads and attack
   * patterns, filtering by the external attack pattern ID and ensuring platform and architecture
   * compatibility.
   *
   * <p>Results are randomly ordered to provide variety when selecting contracts for automated
   * attack simulations.
   *
   * @param attackPatternExternalId the external ID (MITRE ATT&CK ID) of the attack pattern to
   *     search for (prefix matching is used)
   * @param platformArchitecturePairs a list of platform-architecture pairs to filter the contracts,
   *     formatted as "Platform:Architecture" (e.g., "Linux:x86_64", "macOS:arm64")
   * @param limit the maximum number of results to return
   * @param tenantId the tenant to search in, resolved by the caller from a known parent (the
   *     scenario the generated injects will belong to), not from the request's ambient scope: the
   *     caller can be a member of several tenants, and a candidate contract picked outside the
   *     scenario's own tenant would violate the inject-contract composite foreign key once the
   *     inject is attributed to the scenario's tenant
   * @return a list of matching {@link InjectorContract} objects, randomly ordered
   */
  public List<InjectorContract> searchInjectorContractsByAttackPatternAndEnvironment(
      String attackPatternExternalId,
      List<String> platformArchitecturePairs,
      Integer limit,
      String tenantId) {
    StringBuilder sql =
        new StringBuilder(
            "SELECT ic.* FROM injectors_contracts ic "
                + "JOIN payloads p ON ic.injector_contract_payload = p.payload_id "
                + "JOIN payload_identities pi ON pi.payload_identity_id = p.payload_identity "
                + "JOIN injectors_contracts_attack_patterns injectorAttack ON ic.injector_contract_id = injectorAttack.injector_contract_id "
                + "AND injectorAttack.tenant_id = ic.tenant_id "
                + "JOIN attack_patterns a ON injectorAttack.attack_pattern_id = a.attack_pattern_id "
                + "WHERE ic.tenant_id = :tenantId "
                // Automatic selection only picks the latest approved, non-revoked version of an
                // installed payload, filtered before the random pick so a non-approved action never
                // takes the place of an approved one (same rule as
                // InjectorContractRepository#findInjectorContractsByVulnerabilityIdIn)
                + "AND p.payload_approval_status = 'APPROVED' "
                + "AND (pi.payload_identity_repository IS NULL "
                + "OR pi.payload_identity_latest_version IS NOT NULL) "
                + "AND NOT EXISTS (SELECT 1 FROM payload_revocations r WHERE r.payload_id = p.payload_id) "
                + "AND NOT EXISTS (SELECT 1 FROM payloads newer "
                + "WHERE newer.payload_identity = p.payload_identity AND newer.tenant_id = p.tenant_id "
                + "AND newer.payload_approval_status = 'APPROVED' "
                + "AND newer.payload_created_at > p.payload_created_at "
                + "AND NOT EXISTS (SELECT 1 FROM payload_revocations nr WHERE nr.payload_id = newer.payload_id)) "
                + "AND a.attack_pattern_external_id LIKE :attackPatternExternalId");

    // Build parameterized query to prevent SQL injection
    List<String> platforms = new ArrayList<>();
    List<String> architectures = new ArrayList<>();

    for (int i = 0; i < platformArchitecturePairs.size(); i++) {
      String pair = platformArchitecturePairs.get(i);
      String[] parts = pair.split(":");
      String platform = parts[0];
      String architecture = parts.length > 1 ? parts[1] : "";

      sql.append(" AND :platform").append(i).append(" = ANY(ic.injector_contract_platforms)");
      platforms.add(platform);

      if (!architecture.isEmpty()) {
        sql.append(" AND (p.payload_execution_arch = :arch")
            .append(i)
            .append(" OR p.payload_execution_arch = 'ALL_ARCHITECTURES')");
        architectures.add(architecture);
      }
    }

    sql.append(" ORDER BY RANDOM() LIMIT :limit");

    Query query = this.entityManager.createNativeQuery(sql.toString(), InjectorContract.class);
    query.setParameter("tenantId", tenantId);
    query.setParameter("attackPatternExternalId", attackPatternExternalId + "%");
    query.setParameter("limit", limit);

    // Set platform and architecture parameters
    int archIndex = 0;
    for (int i = 0; i < platforms.size(); i++) {
      query.setParameter("platform" + i, platforms.get(i));
      String pair = platformArchitecturePairs.get(i);
      String[] parts = pair.split(":");
      if (parts.length > 1 && !parts[1].isEmpty()) {
        query.setParameter("arch" + i, architectures.get(archIndex++));
      }
    }

    @SuppressWarnings("unchecked")
    List<InjectorContract> results = query.getResultList();
    return results;
  }
}
