package io.openaev.service.settings;

import static io.openaev.database.model.TenantSettingKeys.SECURITY_COVERAGE_REQUIRE_SOC_APPROVAL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.openaev.config.OpenAEVConfig;
import io.openaev.config.cache.LicenseCacheManager;
import io.openaev.context.TxCtx;
import io.openaev.database.audit.AuditLogContext;
import io.openaev.database.model.Setting;
import io.openaev.database.repository.SettingRepository;
import io.openaev.opencti.config.XtmConfig;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@DisplayName("TenantSettingsService: SOC approval rule of a tenant")
class TenantSettingsServiceSocApprovalTest {

  private static final String TENANT = "tenant-a";
  private static final String KEY = SECURITY_COVERAGE_REQUIRE_SOC_APPROVAL.key();

  private final SettingRepository settingRepository = mock(SettingRepository.class);
  private final LicenseCacheManager licenseCacheManager = mock(LicenseCacheManager.class);
  private final TenantSettingsService service =
      new TenantSettingsService(
          settingRepository,
          mock(OpenAEVConfig.class),
          mock(ThemeAssetUrlValidator.class),
          licenseCacheManager,
          mock(XtmConfig.class));

  private void givenLicense(boolean license) {
    when(licenseCacheManager.isEnterpriseEditionActive()).thenReturn(license);
  }

  private void givenStoredValue(String value) {
    when(settingRepository.findAllByTenantId(TENANT))
        .thenReturn(value == null ? List.of() : List.of(new Setting(KEY, value)));
  }

  @Nested
  @DisplayName("Effective value")
  class EffectiveValue {

    @ParameterizedTest(name = "license {0}, stored {1} -> {2}")
    @CsvSource({
      "true, true, true",
      "true, false, false",
      "false, true, false",
      "false, false, false"
    })
    @DisplayName("given the license and the stored value should apply only when both hold")
    void given_licenseAndStoredValue_should_applyOnlyWhenBothHold(
        boolean license, String stored, boolean expected) {
      // Arrange
      givenLicense(license);
      givenStoredValue(stored);

      // Act
      boolean required = service.isSocApprovalRequired(TxCtx.forTenant(TENANT), TENANT);

      // Assert
      assertThat(required).isEqualTo(expected);
    }

    @Test
    @DisplayName("given no stored value should not apply")
    void given_noStoredValue_should_notApply() {
      // Arrange
      givenLicense(true);
      givenStoredValue(null);

      // Act
      boolean required = service.isSocApprovalRequired(TxCtx.forTenant(TENANT), TENANT);

      // Assert
      assertThat(required).isFalse();
    }
  }

  @Nested
  @DisplayName("Update")
  class Update {

    @BeforeEach
    void setUp() {
      RequestContextHolder.setRequestAttributes(
          new ServletRequestAttributes(new MockHttpServletRequest()));
      AuditLogContext.clear();
    }

    @AfterEach
    void tearDown() {
      AuditLogContext.clear();
      RequestContextHolder.resetRequestAttributes();
    }

    @Test
    @DisplayName("given the rule turned on should record the value before and after for the audit")
    void given_ruleTurnedOn_should_recordBeforeAndAfterForTheAudit() {
      // Arrange
      givenStoredValue(null);
      Setting saved = new Setting(KEY, "true");
      saved.setId("setting-id");
      when(settingRepository.findByKeyAndTenantId(KEY, TENANT)).thenReturn(Optional.empty());
      when(settingRepository.save(any(Setting.class))).thenReturn(saved);

      // Act
      service.updateSocApprovalRequired(TENANT, true);

      // Assert
      Map<String, AuditLogContext.EntitySnapshot> snapshots = AuditLogContext.consumeAllSnapshots();
      assertThat(snapshots).containsOnlyKeys("setting-id");
      AuditLogContext.EntitySnapshot snapshot = snapshots.get("setting-id");
      assertThat(snapshot.entityType()).isEqualTo("Setting");
      assertThat(snapshot.operation()).isEqualTo("update");
      assertThat(snapshot.before()).containsExactly(Map.entry(KEY, false));
      assertThat(snapshot.after()).containsExactly(Map.entry(KEY, true));
    }
  }
}
