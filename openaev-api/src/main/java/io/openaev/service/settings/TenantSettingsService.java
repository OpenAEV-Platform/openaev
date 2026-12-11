package io.openaev.service.settings;

import static io.openaev.database.model.TenantSettingKeys.ASSET_DISCOVERY_TAG;
import static io.openaev.database.model.TenantSettingKeys.ASSET_STALE_AFTER_DAYS;
import static io.openaev.database.model.TenantSettingKeys.DEFAULT_LANG;
import static io.openaev.database.model.TenantSettingKeys.DEFAULT_THEME;
import static io.openaev.database.model.TenantSettingKeys.PLATFORM_NAME;
import static io.openaev.database.model.TenantSettingKeys.SECURITY_COVERAGE_REQUIRE_SOC_APPROVAL;
import static io.openaev.database.model.TenantSettingKeys.TENANT_HOME_DASHBOARD;
import static io.openaev.database.model.TenantSettingKeys.TENANT_SCENARIO_DASHBOARD;
import static io.openaev.database.model.TenantSettingKeys.TENANT_SIMULATION_DASHBOARD;

import io.openaev.config.OpenAEVConfig;
import io.openaev.config.cache.LicenseCacheManager;
import io.openaev.context.TxCtx;
import io.openaev.database.audit.AuditLogContext;
import io.openaev.database.model.Setting;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.TenantSettingKeys;
import io.openaev.database.model.Theme;
import io.openaev.database.repository.SettingRepository;
import io.openaev.opencrq.config.OpenCRQConfig;
import io.openaev.opencti.config.OpenCTIConfig;
import io.openaev.opencti.config.XtmConfig;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.rest.settings.form.AssetFreshnessSettingsInput;
import io.openaev.rest.settings.form.TenantSettingsUpdateInput;
import io.openaev.rest.settings.form.ThemeInput;
import io.openaev.rest.settings.response.TenantSettingsOutput;
import io.openaev.service.PreviewFeatureService;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
@RequiredArgsConstructor
@Transactional(rollbackFor = Exception.class)
public class TenantSettingsService {

  public static final String THEME_TYPE_LIGHT = "light";
  public static final String THEME_TYPE_DARK = "dark";

  private final SettingRepository settingRepository;
  private final OpenAEVConfig openAEVConfig;
  private final ThemeAssetUrlValidator themeAssetUrlValidator;
  private final PreviewFeatureService previewFeatureService;
  private final LicenseCacheManager licenseCacheManager;

  public String buildTenantUrl(String tenantId) {
    return openAEVConfig.getBaseUrl() + "/" + tenantId;
  }

  private final XtmConfig xtmConfig;

  // -- READ --

  /** Return all tenant-scoped settings for the given tenant, with platform fallback. */
  @Transactional(readOnly = true)
  public TenantSettingsOutput findSettings(@NotBlank String tenantId) {
    return readSettings(tenantId, true);
  }

  /**
   * The XTM connections come from configuration, not from a scoped table: {@code withConnections =
   * false} leaves them out for a caller whose scope does not hold the tenant.
   */
  @Transactional(readOnly = true)
  public TenantSettingsOutput findSettings(@NotBlank String tenantId, boolean withConnections) {
    return readSettings(tenantId, withConnections);
  }

  private TenantSettingsOutput readSettings(String tenantId, boolean withConnections) {
    return buildTenantSettings(loadTenantSettings(tenantId), tenantId, withConnections);
  }

  /** Find a single setting by key for the given tenant. */
  public Optional<Setting> findSetting(@NotBlank String tenantId, @NotBlank final String key) {
    return this.settingRepository.findByKeyAndTenantId(key, tenantId);
  }

  /**
   * Resolves the effective value for a tenant setting key (tenant override → platform fallback →
   * default).
   */
  @Transactional(readOnly = true)
  public String resolveSettingValue(@NotBlank String tenantId, TenantSettingKeys key) {
    Map<String, Setting> tenantSettings = loadTenantSettings(tenantId);
    return resolveValue(tenantSettings, key);
  }

  /**
   * Resolves the home dashboard ID for the given tenant. Returns empty when no dashboard is
   * configured (neither at tenant nor at platform level).
   */
  @Transactional(readOnly = true)
  public Optional<String> findHomeDashboardId(@NotBlank String tenantId) {
    Map<String, Setting> tenantSettings = loadTenantSettings(tenantId);
    String value = resolveValue(tenantSettings, TENANT_HOME_DASHBOARD);
    return (value == null || value.isBlank()) ? Optional.empty() : Optional.of(value);
  }

  // endregion

  // region -- UPDATE --
  public TenantSettingsOutput updateSettings(
      @NotBlank String tenantId, TenantSettingsUpdateInput input) {
    Tenant tenant = new Tenant(tenantId);
    upsert(tenant, PLATFORM_NAME.key(), input.platformName());
    upsert(tenant, DEFAULT_THEME.key(), input.platformTheme());
    upsert(tenant, DEFAULT_LANG.key(), input.platformLang());
    upsert(tenant, TENANT_HOME_DASHBOARD.key(), input.platformHomeDashboard());
    upsert(tenant, TENANT_SCENARIO_DASHBOARD.key(), input.platformScenarioDashboard());
    upsert(tenant, TENANT_SIMULATION_DASHBOARD.key(), input.platformSimulationDashboard());
    return findSettings(tenantId);
  }

  /** Effective asset freshness setting: the days after which an unseen asset turns stale. */
  @Transactional(readOnly = true)
  public AssetFreshnessSettingsInput findAssetFreshnessSettings(@NotBlank String tenantId) {
    return readAssetFreshnessSettings(tenantId);
  }

  public AssetFreshnessSettingsInput updateAssetFreshnessSettings(
      @NotBlank String tenantId, @NotNull AssetFreshnessSettingsInput input) {
    Tenant tenant = new Tenant(tenantId);
    upsert(tenant, ASSET_STALE_AFTER_DAYS.key(), String.valueOf(input.staleAfterDays()));
    if (input.discoveryTag() != null) {
      upsert(tenant, ASSET_DISCOVERY_TAG.key(), String.valueOf(input.discoveryTag()));
    }
    return readAssetFreshnessSettings(tenantId);
  }

  /**
   * Whether the assets a run creates get the "discovered" tag in this tenant (off by default).
   *
   * <p>{@code ctx} scopes the read: a caller such as an inject output processor runs outside any
   * tenant scope, and a tenant row of the dual-scope parameters table read with no scope comes back
   * empty instead of failing. The aspect writes the scope from this parameter.
   *
   * <p>The read runs in its own transaction: a caller already inside a transaction scoped to
   * several tenants (a run promoting a finding under an X-Tenant-Ids header naming two tenants)
   * would otherwise see the aspect refuse the narrower single-tenant scope.
   */
  @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
  public boolean isAssetDiscoveryTagEnabled(TxCtx ctx, @NotBlank String tenantId) {
    return readDiscoveryTag(loadTenantSettings(tenantId));
  }

  private boolean readDiscoveryTag(Map<String, Setting> tenantSettings) {
    String value = resolveValue(tenantSettings, ASSET_DISCOVERY_TAG);
    return value != null && Boolean.parseBoolean(value.trim());
  }

  private AssetFreshnessSettingsInput readAssetFreshnessSettings(String tenantId) {
    Map<String, Setting> tenantSettings = loadTenantSettings(tenantId);
    String value = resolveValue(tenantSettings, ASSET_STALE_AFTER_DAYS);
    int days;
    try {
      days = Integer.parseInt(value == null ? "" : value.trim());
    } catch (NumberFormatException e) {
      days = Integer.parseInt(ASSET_STALE_AFTER_DAYS.defaultValue());
    }
    return new AssetFreshnessSettingsInput(days, readDiscoveryTag(tenantSettings));
  }

  /**
   * Whether the scenarios created from an automated OpenCTI Security Coverage wait for a Launch in
   * this tenant: true only when the feature flag is on, the Enterprise Edition license is active
   * and the tenant turned the rule on.
   */
  @Transactional(readOnly = true)
  public boolean isSocApprovalRequired(TxCtx ctx, @NotBlank String tenantId) {
    return isSocApprovalEffective(readSocApprovalRequired(loadTenantSettings(tenantId)));
  }

  /**
   * Stores the rule for this tenant and records its value before and after for the audit log of the
   * request: {@code Setting} is not diff-tracked, so the audit would miss the previous value.
   *
   * @return the effective value after the change
   */
  public boolean updateSocApprovalRequired(@NotBlank String tenantId, boolean required) {
    boolean before = readSocApprovalRequired(loadTenantSettings(tenantId));
    Setting setting =
        upsert(
            new Tenant(tenantId),
            SECURITY_COVERAGE_REQUIRE_SOC_APPROVAL.key(),
            String.valueOf(required));
    AuditLogContext.storeSnapshot(
        setting.getId(),
        new AuditLogContext.EntitySnapshot(
            Setting.class.getSimpleName(),
            "update",
            Map.of(SECURITY_COVERAGE_REQUIRE_SOC_APPROVAL.key(), before),
            Map.of(SECURITY_COVERAGE_REQUIRE_SOC_APPROVAL.key(), required)));
    return isSocApprovalEffective(required);
  }

  private boolean isSocApprovalEffective(boolean stored) {
    return previewFeatureService.isFeatureEnabled(PreviewFeature.OCTI_APPROVAL_SCENARIO_PROCESS)
        && licenseCacheManager.isEnterpriseEditionActive()
        && stored;
  }

  private boolean readSocApprovalRequired(Map<String, Setting> tenantSettings) {
    String value = resolveValue(tenantSettings, SECURITY_COVERAGE_REQUIRE_SOC_APPROVAL);
    return value != null && Boolean.parseBoolean(value.trim());
  }

  public void updateCatalogAutoInstall(
      @NotBlank String tenantId, @NotNull TenantSettingKeys setting, boolean enabled) {
    upsert(new Tenant(tenantId), setting.key(), String.valueOf(enabled));
  }

  /** Update theme settings for a tenant. */
  public void updateTheme(@NotBlank String tenantId, @NotBlank String themeType, ThemeInput input) {
    validateThemeUrl(input.getLogoUrl());
    validateThemeUrl(input.getLogoUrlCollapsed());
    validateThemeUrl(input.getLogoLoginUrl());
    validateThemeUrl(input.getLoginAsideImage());

    Tenant tenant = new Tenant(tenantId);
    upsertThemeKey(
        tenant, themeType, Theme.THEME_KEYS.BACKGROUND_COLOR, input.getBackgroundColor());
    upsertThemeKey(tenant, themeType, Theme.THEME_KEYS.PAPER_COLOR, input.getPaperColor());
    upsertThemeKey(
        tenant, themeType, Theme.THEME_KEYS.NAVIGATION_COLOR, input.getNavigationColor());
    upsertThemeKey(tenant, themeType, Theme.THEME_KEYS.PRIMARY_COLOR, input.getPrimaryColor());
    upsertThemeKey(tenant, themeType, Theme.THEME_KEYS.SECONDARY_COLOR, input.getSecondaryColor());
    upsertThemeKey(tenant, themeType, Theme.THEME_KEYS.ACCENT_COLOR, input.getAccentColor());
    upsertThemeKey(tenant, themeType, Theme.THEME_KEYS.TEXT_COLOR, input.getTextColor());
    upsertThemeKey(tenant, themeType, Theme.THEME_KEYS.LOGO_URL, input.getLogoUrl());
    upsertThemeKey(
        tenant, themeType, Theme.THEME_KEYS.LOGO_URL_COLLAPSED, input.getLogoUrlCollapsed());
    upsertThemeKey(tenant, themeType, Theme.THEME_KEYS.LOGO_LOGIN_URL, input.getLogoLoginUrl());
    upsertThemeKey(
        tenant, themeType, Theme.THEME_KEYS.LOGIN_ASIDE_COLOR, input.getLoginAsideColor());
    upsertThemeKey(
        tenant,
        themeType,
        Theme.THEME_KEYS.LOGIN_ASIDE_GRADIENT_START,
        input.getLoginAsideGradientStart());
    upsertThemeKey(
        tenant,
        themeType,
        Theme.THEME_KEYS.LOGIN_ASIDE_GRADIENT_END,
        input.getLoginAsideGradientEnd());
    upsertThemeKey(
        tenant, themeType, Theme.THEME_KEYS.LOGIN_ASIDE_IMAGE, input.getLoginAsideImage());
  }

  /**
   * Rejects theme image/logo urls that are not well-formed http(s) urls pointing at a public
   * target, to prevent SSRF via tenant-controlled theme configuration.
   */
  private void validateThemeUrl(String url) {
    if (StringUtils.hasText(url)) {
      themeAssetUrlValidator.validateUrl(url);
    }
  }

  /** Clear a tenant setting value if it matches the given value. */
  public void clearSettingIfMatch(
      @NotBlank String tenantId, @NotBlank String key, @NotBlank String value) {
    settingRepository
        .findByKeyAndTenantId(key, tenantId)
        .filter(s -> value.equals(s.getValue()))
        .ifPresent(
            s -> {
              s.setValue("");
              settingRepository.save(s);
            });
  }

  /**
   * Set a tenant setting to {@code value} only when it has no value yet (absent or blank).
   *
   * @return true when the setting was written
   */
  public boolean setSettingIfBlank(
      @NotBlank String tenantId, @NotBlank String key, @NotBlank String value) {
    Optional<Setting> current = settingRepository.findByKeyAndTenantId(key, tenantId);
    if (current.isPresent() && StringUtils.hasText(current.get().getValue())) {
      return false;
    }
    upsert(new Tenant(tenantId), key, value);
    return true;
  }

  // -- Private helpers --

  private Map<String, Setting> loadTenantSettings(@NotBlank String tenantId) {
    return settingRepository.findAllByTenantId(tenantId).stream()
        .collect(Collectors.toMap(Setting::getKey, Function.identity()));
  }

  private TenantSettingsOutput buildTenantSettings(
      Map<String, Setting> tenantSettings, String tenantId, boolean withConnections) {
    OpenCTIConfig openctiConfig =
        Optional.ofNullable(xtmConfig.getOpencti())
            .filter(m -> withConnections)
            .map(m -> m.get(tenantId))
            .orElse(null);
    // The OpenCRQ connection is shown only when it is used: configured and not turned off.
    OpenCRQConfig opencrqConfig =
        Optional.ofNullable(xtmConfig.getOpencrq())
            .filter(m -> withConnections)
            .map(m -> m.get(tenantId))
            .filter(OpenCRQConfig::isUsable)
            .orElse(null);
    return new TenantSettingsOutput(
        resolveValue(tenantSettings, PLATFORM_NAME),
        resolveValue(tenantSettings, DEFAULT_THEME),
        resolveValue(tenantSettings, DEFAULT_LANG),
        resolveValue(tenantSettings, TENANT_HOME_DASHBOARD),
        resolveValue(tenantSettings, TENANT_SCENARIO_DASHBOARD),
        resolveValue(tenantSettings, TENANT_SIMULATION_DASHBOARD),
        createThemeFromSettings(tenantSettings, THEME_TYPE_DARK),
        createThemeFromSettings(tenantSettings, THEME_TYPE_LIGHT),
        Boolean.TRUE.equals(openctiConfig != null ? openctiConfig.getEnable() : null),
        openctiConfig != null ? openctiConfig.getUrl() : null,
        opencrqConfig != null,
        opencrqConfig != null ? opencrqConfig.getUrl() : null);
  }

  private String resolveValue(Map<String, Setting> tenantSettings, TenantSettingKeys key) {
    // 1. Tenant override
    Setting tenantSetting = tenantSettings.get(key.key());
    if (tenantSetting != null) {
      return tenantSetting.getValue();
    }
    // 2. Platform fallback
    if (key.hasPlatformFallback()) {
      Optional<Setting> platformSetting = settingRepository.findByKeyAndTenantIsNull(key.key());
      if (platformSetting.isPresent()) {
        return platformSetting.get().getValue();
      }
    }
    // 3. Default value
    return key.defaultValue();
  }

  private Setting upsert(Tenant tenant, String key, String value) {
    Setting setting =
        settingRepository
            .findByKeyAndTenantId(key, tenant.getId())
            .orElseGet(
                () -> {
                  Setting s = new Setting(key, value);
                  s.setTenant(tenant);
                  return s;
                });
    setting.setValue(value);
    return settingRepository.save(setting);
  }

  private void upsertThemeKey(
      Tenant tenant, String themeType, Theme.THEME_KEYS themeKey, String value) {
    String key = themeType + "." + themeKey.key();
    if (StringUtils.hasText(value)) {
      upsert(tenant, key, value);
    } else {
      settingRepository
          .findByKeyAndTenantId(key, tenant.getId())
          .ifPresent(settingRepository::delete);
    }
  }

  private ThemeInput createThemeFromSettings(Map<String, Setting> settings, String themeType) {
    ThemeInput theme = new ThemeInput();
    theme.setBackgroundColor(
        getSettingValue(settings, themeType + "." + Theme.THEME_KEYS.BACKGROUND_COLOR.key()));
    theme.setPaperColor(
        getSettingValue(settings, themeType + "." + Theme.THEME_KEYS.PAPER_COLOR.key()));
    theme.setNavigationColor(
        getSettingValue(settings, themeType + "." + Theme.THEME_KEYS.NAVIGATION_COLOR.key()));
    theme.setPrimaryColor(
        getSettingValue(settings, themeType + "." + Theme.THEME_KEYS.PRIMARY_COLOR.key()));
    theme.setSecondaryColor(
        getSettingValue(settings, themeType + "." + Theme.THEME_KEYS.SECONDARY_COLOR.key()));
    theme.setAccentColor(
        getSettingValue(settings, themeType + "." + Theme.THEME_KEYS.ACCENT_COLOR.key()));
    theme.setTextColor(
        getSettingValue(settings, themeType + "." + Theme.THEME_KEYS.TEXT_COLOR.key()));
    theme.setLogoUrl(getSettingValue(settings, themeType + "." + Theme.THEME_KEYS.LOGO_URL.key()));
    theme.setLogoUrlCollapsed(
        getSettingValue(settings, themeType + "." + Theme.THEME_KEYS.LOGO_URL_COLLAPSED.key()));
    theme.setLogoLoginUrl(
        getSettingValue(settings, themeType + "." + Theme.THEME_KEYS.LOGO_LOGIN_URL.key()));
    theme.setLoginAsideColor(
        getSettingValue(settings, themeType + "." + Theme.THEME_KEYS.LOGIN_ASIDE_COLOR.key()));
    theme.setLoginAsideGradientStart(
        getSettingValue(
            settings, themeType + "." + Theme.THEME_KEYS.LOGIN_ASIDE_GRADIENT_START.key()));
    theme.setLoginAsideGradientEnd(
        getSettingValue(
            settings, themeType + "." + Theme.THEME_KEYS.LOGIN_ASIDE_GRADIENT_END.key()));
    theme.setLoginAsideImage(
        getSettingValue(settings, themeType + "." + Theme.THEME_KEYS.LOGIN_ASIDE_IMAGE.key()));
    return theme;
  }

  private String getSettingValue(Map<String, Setting> settings, String key) {
    return Optional.ofNullable(settings.get(key)).map(Setting::getValue).orElse(null);
  }
}
