package io.openaev.xtmone;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.openaev.database.model.Asset;
import io.openaev.database.model.AssetGroup;
import io.openaev.database.model.Filters;
import io.openaev.database.repository.AssetGroupRepository;
import io.openaev.opencti.config.OpenCTIConfig;
import io.openaev.opencti.config.XtmConfig;
import io.openaev.opencti.service.OpenCTILinkMonitor;
import io.openaev.service.AssetGroupService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
@DisplayName("XTM One health data service")
class XtmOneHealthDataServiceTest {

  private static final String TENANT = "tenant-acme";

  @Mock private EntityManager entityManager;
  @Mock private AssetGroupRepository assetGroupRepository;
  @Mock private AssetGroupService assetGroupService;
  @Mock private XtmConfig xtmConfig;
  @Mock private OpenCTILinkMonitor openCTILinkMonitor;

  private XtmOneHealthDataService service;

  @BeforeEach
  void setUp() {
    service =
        new XtmOneHealthDataService(
            assetGroupRepository, assetGroupService, xtmConfig, openCTILinkMonitor);
    ReflectionTestUtils.setField(service, "entityManager", entityManager);
  }

  private void nativeRows(String sqlFragment, List<Object> rows) {
    Query query = mock(Query.class);
    when(query.setParameter("tenantId", TENANT)).thenReturn(query);
    when(query.getResultList()).thenReturn(rows);
    when(entityManager.createNativeQuery(contains(sqlFragment))).thenReturn(query);
  }

  private static AssetGroup group(boolean dynamic) {
    AssetGroup group = mock(AssetGroup.class);
    Filters.FilterGroup filter = Filters.FilterGroup.defaultFilterGroup();
    if (dynamic) {
      Filters.Filter platform =
          Filters.Filter.getNewDefaultEqualFilter("endpoint_platform", List.of("x"));
      filter.setFilters(new ArrayList<>(List.of(platform)));
    }
    when(group.getDynamicFilter()).thenReturn(filter);
    return group;
  }

  private static Asset asset(String id) {
    Asset asset = mock(Asset.class);
    when(asset.getId()).thenReturn(id);
    return asset;
  }

  @Test
  @DisplayName("given static and dynamic groups should count each grouped asset once")
  void given_staticAndDynamicGroups_should_collectGroupedAssets() {
    // Arrange
    nativeRows("asset_groups_assets", Arrays.asList("a1", null));
    AssetGroup staticOnly = group(false);
    AssetGroup dynamic = group(true);
    List<Asset> matched = List.of(asset("a2"), asset("a1"));
    AssetGroup resolved = mock(AssetGroup.class);
    when(resolved.getDynamicAssets()).thenReturn(matched);
    when(assetGroupService.computeDynamicAssets(dynamic)).thenReturn(resolved);
    when(assetGroupRepository.findAllByTenantIdInOrderByNameAsc(Set.of(TENANT)))
        .thenReturn(List.of(staticOnly, dynamic));

    // Act
    Set<String> grouped = service.groupedAssetIds(TENANT);

    // Assert
    assertThat(grouped).containsExactlyInAnyOrder("a1", "a2");
    verify(assetGroupService, never()).computeDynamicAssets(staticOnly);
  }

  @Test
  @DisplayName("given duplicate rows should count groups, involved assets and cap the sample")
  void given_duplicateRows_should_summariseGroups() {
    // Arrange
    nativeRows("asset_hostname", List.of("a1,a2", "a3,a4,a5,a6,a7,a8"));
    nativeRows("asset_ips", List.of("a1,a2", "a2,a9", "b1,b2", "c1,c2", "d1,d2", "e1,e2"));

    // Act
    Map<String, Object> out = service.consistency(TENANT);

    // Assert
    @SuppressWarnings("unchecked")
    Map<String, Object> byHostname = (Map<String, Object>) out.get("duplicate_assets_by_hostname");
    assertThat(byHostname.get("groups")).isEqualTo(2);
    assertThat(byHostname.get("assets")).isEqualTo(8);
    @SuppressWarnings("unchecked")
    List<List<String>> hostnameSample = (List<List<String>>) byHostname.get("sample");
    assertThat(hostnameSample)
        .containsExactly(List.of("a1", "a2"), List.of("a3", "a4", "a5", "a6", "a7"));
    @SuppressWarnings("unchecked")
    Map<String, Object> byIp = (Map<String, Object>) out.get("duplicate_assets_by_ip");
    assertThat(byIp.get("groups")).isEqualTo(6);
    assertThat(byIp.get("assets")).isEqualTo(11);
    assertThat((List<?>) byIp.get("sample")).hasSize(XtmOneHealthDataService.SAMPLE_SIZE);
  }

  @Test
  @DisplayName("given an enabled opencti link with a failed call should report both")
  void given_enabledLinkWithFailedCall_should_reportLastCall() {
    // Arrange
    OpenCTIConfig config = new OpenCTIConfig();
    config.setEnable(true);
    when(xtmConfig.getOpencti()).thenReturn(Map.of(TENANT, config));
    Instant at = Instant.parse("2026-11-29T09:00:00Z");
    when(openCTILinkMonitor.lastCall(eq(TENANT)))
        .thenReturn(Optional.of(new OpenCTILinkMonitor.LastCall(at, false, "HTTP 401")));

    // Act
    Map<String, Object> out = service.moduleLink(TENANT);

    // Assert
    assertThat(out.get("opencti_configured")).isEqualTo(true);
    assertThat(out.get("opencti_last_call"))
        .isEqualTo(Map.of("at", at.toString(), "success", false, "error", "HTTP 401"));
  }

  @Test
  @DisplayName("given a disabled opencti link and no call should report neither")
  void given_disabledLinkWithoutCall_should_reportNothing() {
    // Arrange
    OpenCTIConfig config = new OpenCTIConfig();
    config.setEnable(false);
    when(xtmConfig.getOpencti()).thenReturn(Map.of(TENANT, config));
    when(openCTILinkMonitor.lastCall(anyString())).thenReturn(Optional.empty());

    // Act
    Map<String, Object> out = service.moduleLink(TENANT);

    // Assert
    assertThat(out.get("opencti_configured")).isEqualTo(false);
    assertThat(out.get("opencti_last_call")).isNull();
  }
}
