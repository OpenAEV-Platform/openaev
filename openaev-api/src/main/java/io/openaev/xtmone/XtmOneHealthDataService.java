package io.openaev.xtmone;

import static io.openaev.database.model.Filters.isEmptyFilterGroup;

import io.openaev.database.model.Asset;
import io.openaev.database.model.AssetGroup;
import io.openaev.database.repository.AssetGroupRepository;
import io.openaev.opencti.config.OpenCTIConfig;
import io.openaev.opencti.config.XtmConfig;
import io.openaev.opencti.service.OpenCTILinkMonitor;
import io.openaev.service.AssetGroupService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * The data health of one tenant, read by XTM One's Platform Health checks (OpenAEV issue #10040,
 * XTM One {@code dev-docs/platform-health.md}): completeness, duplicate assets and the OpenCTI
 * link's last call.
 *
 * <p>Counts and ids only: no asset name, hostname, IP or content leaves the platform. Every query
 * names its tenant explicitly; the caller is the tenant-scoped health endpoint, inside the
 * transaction its {@code TxCtx} opened. The SQL is handed to {@code createNativeQuery} here, so the
 * repository-annotation guards of {@code TenantActiveTableAccessArchTest} do not see it: each
 * statement pins {@code tenant_id = :tenantId} on its driving table, and its joins are on
 * single-column primary keys only (none of {@code shared-tenant-keys.txt}).
 */
@Service
@RequiredArgsConstructor
public class XtmOneHealthDataService {

  /** Ids sent per sample, so a large tenant never inflates the response. */
  static final int SAMPLE_SIZE = 5;

  private static final String SCENARIOS_WITHOUT_INJECT =
      "SELECT s.scenario_id FROM scenarios s WHERE s.tenant_id = :tenantId AND NOT EXISTS"
          + " (SELECT 1 FROM injects i WHERE i.inject_scenario = s.scenario_id)"
          + " ORDER BY s.scenario_id";

  private static final String SIMULATIONS_WITHOUT_TARGET =
      "SELECT e.exercise_id FROM exercises e WHERE e.tenant_id = :tenantId AND NOT EXISTS"
          + " (SELECT 1 FROM injects i WHERE i.inject_exercise = e.exercise_id AND ("
          + " i.inject_all_teams"
          + " OR EXISTS (SELECT 1 FROM injects_teams it WHERE it.inject_id = i.inject_id)"
          + " OR EXISTS (SELECT 1 FROM injects_assets ia WHERE ia.inject_id = i.inject_id)"
          + " OR EXISTS (SELECT 1 FROM injects_asset_groups iag WHERE iag.inject_id = i.inject_id)))"
          + " ORDER BY e.exercise_id";

  private static final String INJECTS_WITHOUT_EXPECTATION =
      "SELECT i.inject_id FROM injects i WHERE i.tenant_id = :tenantId AND ("
          + " COALESCE(CASE WHEN jsonb_typeof(CAST(i.inject_content AS jsonb)->'expectations')"
          + " = 'array' THEN jsonb_array_length(CAST(i.inject_content AS jsonb)->'expectations')"
          + " END, 0) = 0)"
          + " ORDER BY i.inject_id";

  private static final String COUNT_SCENARIOS =
      "SELECT count(*) FROM scenarios WHERE tenant_id = :tenantId";
  private static final String COUNT_SIMULATIONS =
      "SELECT count(*) FROM exercises WHERE tenant_id = :tenantId";
  private static final String COUNT_INJECTS =
      "SELECT count(*) FROM injects WHERE tenant_id = :tenantId";

  private static final String ASSET_IDS =
      "SELECT a.asset_id FROM assets a WHERE a.tenant_id = :tenantId ORDER BY a.asset_id";

  private static final String STATIC_GROUP_MEMBERS =
      "SELECT DISTINCT aga.asset_id FROM asset_groups_assets aga"
          + " JOIN asset_groups ag ON ag.asset_group_id = aga.asset_group_id"
          + " WHERE ag.tenant_id = :tenantId";

  private static final String DUPLICATES_BY_HOSTNAME =
      "SELECT string_agg(a.asset_id, ',' ORDER BY a.asset_id) FROM assets a"
          + " WHERE a.tenant_id = :tenantId AND a.asset_hostname IS NOT NULL"
          + " AND btrim(a.asset_hostname) <> ''"
          + " GROUP BY lower(btrim(a.asset_hostname)) HAVING count(*) > 1"
          + " ORDER BY count(*) DESC, min(a.asset_id)";

  private static final String DUPLICATES_BY_IP =
      "SELECT string_agg(DISTINCT a.asset_id, ',' ORDER BY a.asset_id) FROM assets a"
          + " CROSS JOIN LATERAL unnest(a.asset_ips) AS ip"
          + " WHERE a.tenant_id = :tenantId AND ip IS NOT NULL AND btrim(ip) <> ''"
          + " GROUP BY lower(btrim(ip)) HAVING count(DISTINCT a.asset_id) > 1"
          + " ORDER BY count(DISTINCT a.asset_id) DESC, min(a.asset_id)";

  @PersistenceContext private EntityManager entityManager;

  private final AssetGroupRepository assetGroupRepository;
  private final AssetGroupService assetGroupService;
  private final XtmConfig xtmConfig;
  private final OpenCTILinkMonitor openCTILinkMonitor;

  /** The data health of {@code tenantId}: completeness, consistency and the module link. */
  public Map<String, Object> read(String tenantId) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("data_completeness", completeness(tenantId));
    out.put("data_consistency", consistency(tenantId));
    out.put("module_link", moduleLink(tenantId));
    return out;
  }

  Map<String, Object> completeness(String tenantId) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put(
        "scenarios_without_inject",
        gap(ids(SCENARIOS_WITHOUT_INJECT, tenantId), count(COUNT_SCENARIOS, tenantId)));
    out.put(
        "simulations_without_target",
        gap(ids(SIMULATIONS_WITHOUT_TARGET, tenantId), count(COUNT_SIMULATIONS, tenantId)));
    List<String> assets = ids(ASSET_IDS, tenantId);
    List<String> ungrouped = new ArrayList<>(assets);
    ungrouped.removeAll(groupedAssetIds(tenantId));
    out.put("assets_without_group", gap(ungrouped, assets.size()));
    out.put(
        "injects_without_expectation",
        gap(ids(INJECTS_WITHOUT_EXPECTATION, tenantId), count(COUNT_INJECTS, tenantId)));
    return out;
  }

  /**
   * The assets of the tenant that at least one of its groups holds: static members, and the members
   * a dynamic group's filter resolves to (a dynamic group with no static member still holds the
   * assets it matches).
   */
  Set<String> groupedAssetIds(String tenantId) {
    Set<String> grouped = new HashSet<>(ids(STATIC_GROUP_MEMBERS, tenantId));
    List<AssetGroup> groups =
        assetGroupRepository.findAllByTenantIdInOrderByNameAsc(Set.of(tenantId));
    for (AssetGroup group : groups) {
      if (isEmptyFilterGroup(group.getDynamicFilter())) {
        continue;
      }
      for (Asset asset : assetGroupService.computeDynamicAssets(group).getDynamicAssets()) {
        grouped.add(asset.getId());
      }
    }
    return grouped;
  }

  Map<String, Object> consistency(String tenantId) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("duplicate_assets_by_hostname", duplicates(DUPLICATES_BY_HOSTNAME, tenantId));
    out.put("duplicate_assets_by_ip", duplicates(DUPLICATES_BY_IP, tenantId));
    return out;
  }

  Map<String, Object> moduleLink(String tenantId) {
    Map<String, Object> out = new LinkedHashMap<>();
    OpenCTIConfig config = xtmConfig.getOpencti().get(tenantId);
    boolean configured = config != null && Boolean.TRUE.equals(config.getEnable());
    out.put("opencti_configured", configured);
    Map<String, Object> last = null;
    var call = openCTILinkMonitor.lastCall(tenantId);
    if (call.isPresent()) {
      last = new LinkedHashMap<>();
      last.put("at", call.get().at().toString());
      last.put("success", call.get().success());
      last.put("error", call.get().error());
    }
    out.put("opencti_last_call", last);
    return out;
  }

  private Map<String, Object> duplicates(String sql, String tenantId) {
    List<String> rows = ids(sql, tenantId);
    Set<String> involved = new HashSet<>();
    List<List<String>> sample = new ArrayList<>();
    for (String row : rows) {
      List<String> group = List.of(row.split(","));
      involved.addAll(group);
      if (sample.size() < SAMPLE_SIZE) {
        sample.add(group.subList(0, Math.min(group.size(), SAMPLE_SIZE)));
      }
    }
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("groups", rows.size());
    out.put("assets", involved.size());
    out.put("sample", sample);
    return out;
  }

  private static Map<String, Object> gap(List<String> ids, long total) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("count", ids.size());
    out.put("total", total);
    out.put("sample", ids.subList(0, Math.min(ids.size(), SAMPLE_SIZE)));
    return out;
  }

  @SuppressWarnings("unchecked")
  private List<String> ids(String sql, String tenantId) {
    List<Object> rows =
        entityManager.createNativeQuery(sql).setParameter("tenantId", tenantId).getResultList();
    List<String> out = new ArrayList<>(rows.size());
    for (Object row : rows) {
      if (row != null) {
        out.add(row.toString());
      }
    }
    return out;
  }

  private long count(String sql, String tenantId) {
    Object value =
        entityManager.createNativeQuery(sql).setParameter("tenantId", tenantId).getSingleResult();
    return value instanceof Number number ? number.longValue() : 0L;
  }
}
