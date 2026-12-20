package io.openaev.service;

import static io.openaev.config.SessionHelper.currentUser;
import static io.openaev.database.model.SettingKeys.*;
import static io.openaev.database.model.TenantSettingKeys.DEFAULT_LANG;
import static io.openaev.database.model.TenantSettingKeys.DEFAULT_THEME;
import static io.openaev.database.model.TenantSettingKeys.PLATFORM_NAME;
import static io.openaev.helper.StreamHelper.fromIterable;
import static java.lang.Boolean.parseBoolean;
import static java.util.Optional.ofNullable;

import io.openaev.config.OpenAEVConfig;
import io.openaev.config.OpenAEVPrincipal;
import io.openaev.config.RunMode;
import io.openaev.config.cache.LicenseCacheManager;
import io.openaev.database.model.BannerMessage;
import io.openaev.database.model.Setting;
import io.openaev.database.model.SettingKeys;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.Theme;
import io.openaev.database.repository.SettingRepository;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.ee.License;
import io.openaev.ee.LicenseSource;
import io.openaev.engine.facade.EngineService;
import io.openaev.expectation.ExpectationPropertiesConfig;
import io.openaev.injectors.email.service.PlatformMailSender;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.rest.settings.form.*;
import io.openaev.rest.settings.response.OAuthProvider;
import io.openaev.rest.settings.response.PlatformSettings;
import io.openaev.rest.settings.response.PublicPlatformSettings;
import io.openaev.rest.settings.response.RuntimeSettingOutput;
import io.openaev.rest.stream.ai.AiConfig;
import io.openaev.service.settings.RuntimeSetting;
import io.openaev.service.settings.RuntimeSettingsService;
import io.openaev.service.settings.ThemeAssetUrlValidator;
import io.openaev.utils.InstanceCreationDate;
import io.openaev.xtmhub.XtmHubConnectivityService;
import io.openaev.xtmhub.config.XtmHubConfig;
import io.openaev.xtmone.XtmOneConfig;
import io.openaev.xtmone.XtmOneIdentity;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import jakarta.annotation.Resource;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.security.oauth2.client.autoconfigure.OAuth2ClientProperties;
import org.springframework.boot.security.saml2.autoconfigure.Saml2RelyingPartyProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Service
@Slf4j
@RequiredArgsConstructor
public class PlatformSettingsService {

  public static final String THEME_TYPE_LIGHT = "light";
  public static final String THEME_TYPE_DARK = "dark";

  private final ApplicationContext context;

  /** Prefix of the platform rows that hold the reports of the sources of a banner. */
  private static final String BANNER_SOURCE_PREFIX = "platform_banner_source.";

  // Names of openaev.enabled-dev-features already reported as unknown (a retired flag such as
  // EXPLORATION_GRAPH): one short WARN per name for the process, never one per settings read.
  private static final Set<String> REPORTED_UNKNOWN_DEV_FEATURES = ConcurrentHashMap.newKeySet();

  /** A source reports every minute: a report older than this is a source that is gone. */
  static final Duration BANNER_SOURCE_TTL = Duration.ofMinutes(5);

  private final Environment env;
  private final SettingRepository settingRepository;
  private final XtmHubConfig xtmHubConfig;
  private final AiConfig aiConfig;
  private final EnterpriseEditionService enterpriseEditionService;
  private final EngineService engineService;
  private final XtmHubConnectivityService xtmHubConnectivityService;
  private final XtmOneConfig xtmOneConfig;
  private final XtmOneIdentity xtmOneIdentity;
  private final OpenTelemetry openTelemetry;
  private final ThemeAssetUrlValidator themeAssetUrlValidator;
  private final RuntimeSettingsService runtimeSettingsService;

  @Value("${server.servlet.session.timeout:1440m}")
  private java.time.Duration sessionTimeout;

  @Resource private OpenAEVConfig openAEVConfig;
  @Resource private PlatformMailSender platformMailSender;
  @Resource private ExpectationPropertiesConfig expectationPropertiesConfig;
  @Resource private RabbitmqService rabbitmqService;
  @Autowired private LicenseCacheManager licenseCacheManager;

  // -- PROVIDERS --
  private List<OAuthProvider> buildOpenIdProviders() {
    if (!this.openAEVConfig.isAuthOpenidEnable()) {
      return new ArrayList<>();
    }
    try {
      OAuth2ClientProperties properties = this.context.getBean(OAuth2ClientProperties.class);
      Map<String, OAuth2ClientProperties.Registration> providers = properties.getRegistration();
      return providers.entrySet().stream()
          .map(
              entry -> {
                String uri = "/oauth2/authorization/" + entry.getKey();
                String clientName =
                    env.getProperty("openaev.provider." + entry.getKey() + ".login");
                // In case of missing name configuration, generate a generic name
                if (clientName == null) {
                  clientName = "Login with " + entry.getKey();
                }
                return new OAuthProvider(entry.getKey(), uri, clientName);
              })
          .toList();
    } catch (Exception e) {
      // No provider defined in the configuration
      return new ArrayList<>();
    }
  }

  private List<OAuthProvider> buildSaml2Providers() {
    if (!this.openAEVConfig.isAuthSaml2Enable()) {
      return new ArrayList<>();
    }
    try {
      Saml2RelyingPartyProperties properties =
          this.context.getBean(Saml2RelyingPartyProperties.class);
      Map<String, Saml2RelyingPartyProperties.Registration> providers =
          properties.getRegistration();
      return providers.entrySet().stream()
          .map(
              entry -> {
                String uri = "/saml2/authenticate/" + entry.getKey();
                String clientName =
                    env.getProperty("openaev.provider." + entry.getKey() + ".login");
                // In case of missing name configuration, generate a generic name
                if (clientName == null) {
                  clientName = "Login with " + entry.getKey();
                }
                return new OAuthProvider(entry.getKey(), uri, clientName);
              })
          .toList();
    } catch (Exception e) {
      // No provider defined in the configuration
      return new ArrayList<>();
    }
  }

  // -- MAP UTILS --
  private Map<String, Setting> mapOfSettings(@NotNull List<Setting> settings) {
    return settings.stream().collect(Collectors.toMap(Setting::getKey, Function.identity()));
  }

  private String getValueFromMapOfSettings(
      @NotNull Map<String, Setting> dbSettings, @NotBlank final String key) {
    return Optional.ofNullable(dbSettings.get(key)).map(Setting::getValue).orElse(null);
  }

  private Setting resolveFromMap(Map<String, Setting> dbSettings, String themeKey, String value) {
    Optional<Setting> optionalSetting = ofNullable(dbSettings.get(themeKey));
    return resolve(optionalSetting, themeKey, value);
  }

  private Setting resolve(Optional<Setting> optionalSetting, String themeKey, String value) {
    if (optionalSetting.isPresent()) {
      Setting updateSetting = optionalSetting.get();
      updateSetting.setValue(value);
      return updateSetting;
    }
    return new Setting(themeKey, value);
  }

  private RunMode resolveRunMode() {
    return ofNullable(openAEVConfig.getRunMode()).orElse(RunMode.NORMAL);
  }

  private boolean shouldDisplayBanner(
      BannerMessage.BANNER_KEYS bannerKey, Map<String, Setting> dbSettings, RunMode runMode) {
    if (bannerKey == BannerMessage.BANNER_KEYS.SAFE_MODE_ENABLED) {
      // Safe mode banner is driven by run-mode configuration, not by persisted banner settings.
      return runMode == RunMode.SAFE;
    }
    return getValueFromMapOfSettings(dbSettings, PLATFORM_BANNER + "." + bannerKey.key()) != null;
  }

  // -- FIND SETTINGS --

  /** Populate the public (non-sensitive) fields on any {@link PublicPlatformSettings} instance. */
  private void populatePublicSettings(
      PublicPlatformSettings settings, Map<String, Setting> dbSettings) {
    RunMode runMode = resolveRunMode();

    // Auth providers
    settings.setPlatformOpenIdProviders(buildOpenIdProviders());
    settings.setPlatformSaml2Providers(buildSaml2Providers());
    settings.setAuthOpenidEnable(openAEVConfig.isAuthOpenidEnable());
    settings.setAuthSaml2Enable(openAEVConfig.isAuthSaml2Enable());
    settings.setAuthLocalEnable(openAEVConfig.isAuthLocalEnable());

    // Theme & language
    settings.setPlatformTheme(
        ofNullable(dbSettings.get(DEFAULT_THEME.key()))
            .map(Setting::getValue)
            .orElse(DEFAULT_THEME.defaultValue()));
    settings.setPlatformLang(
        ofNullable(dbSettings.get(DEFAULT_LANG.key()))
            .map(Setting::getValue)
            .orElse(DEFAULT_LANG.defaultValue()));
    settings.setThemeLight(createThemeInput(dbSettings, THEME_TYPE_LIGHT));
    settings.setThemeDark(createThemeInput(dbSettings, THEME_TYPE_DARK));

    // Policies
    PolicyInput policies = new PolicyInput();
    policies.setLoginMessage(getValueFromMapOfSettings(dbSettings, PLATFORM_LOGIN_MESSAGE.key()));
    policies.setConsentMessage(
        getValueFromMapOfSettings(dbSettings, PLATFORM_CONSENT_MESSAGE.key()));
    policies.setConsentConfirmText(
        getValueFromMapOfSettings(dbSettings, PLATFORM_CONSENT_CONFIRM_TEXT.key()));
    settings.setPolicies(policies);

    // Feature flags
    if (!StringUtils.hasText(openAEVConfig.getEnabledDevFeatures())) {
      settings.setEnabledDevFeatures(new ArrayList<>());
    } else {
      settings.setEnabledDevFeatures(
          Arrays.stream(openAEVConfig.getEnabledDevFeatures().split(","))
              .filter(StringUtils::hasText)
              .map(
                  featureStr -> {
                    try {
                      return PreviewFeature.fromStringIgnoreCase(featureStr.strip());
                    } catch (IllegalArgumentException e) {
                      if (REPORTED_UNKNOWN_DEV_FEATURES.add(featureStr.strip())) {
                        log.warn(
                            "Ignoring unknown feature flag in openaev.enabled-dev-features: {}",
                            featureStr.strip());
                      }
                      return null;
                    }
                  })
              .filter(Objects::nonNull)
              .distinct()
              .toList());
    }

    // Platform banners
    Map<String, List<String>> platformBannerByLevel = new HashMap<>();
    for (BannerMessage.BANNER_KEYS bannerKey : BannerMessage.BANNER_KEYS.values()) {
      if (shouldDisplayBanner(bannerKey, dbSettings, runMode)) {
        platformBannerByLevel
            .computeIfAbsent(bannerKey.level().name(), key -> new ArrayList<>())
            .add(bannerKey.message());
      }
    }
    settings.setPlatformBannerByLevel(platformBannerByLevel);

    // Whitemark
    settings.setPlatformWhitemark(
        ofNullable(dbSettings.get(PLATFORM_WHITEMARK.key()))
            .map(Setting::getValue)
            .orElse(PLATFORM_WHITEMARK.defaultValue()));
    // Run mode is config-driven operational state (normal/safe), not a computed health signal.
    settings.setPlatformRunMode(runMode);
  }

  /** Return only non-sensitive settings suitable for unauthenticated (public) access. */
  public PublicPlatformSettings findPublicSettings() {
    Map<String, Setting> dbSettings = mapOfSettings(this.settingRepository.findAllByTenantIsNull());
    PublicPlatformSettings settings = new PublicPlatformSettings();
    populatePublicSettings(settings, dbSettings);
    return settings;
  }

  /** Return the full platform settings. Must only be called from authenticated endpoints. */
  public PlatformSettings findSettings() {
    Map<String, Setting> dbSettings = mapOfSettings(this.settingRepository.findAllByTenantIsNull());
    PlatformSettings platformSettings = new PlatformSettings();

    // Populate public fields (shared with findPublicSettings)
    populatePublicSettings(platformSettings, dbSettings);

    // Authenticated-only fields
    platformSettings.setPlatformLicense(licenseCacheManager.getEnterpriseEditionInfo());
    platformSettings.setDefaultMailer(platformMailSender.getEmail());
    platformSettings.setDefaultReplyTo(platformMailSender.getReplyTo());
    platformSettings.setDefaultMailerName(platformMailSender.getName());
    platformSettings.setSmtpServiceAvailable(
        ofNullable(dbSettings.get(SMTP_SERVICE_AVAILABLE.key()))
            .map(Setting::getValue)
            .orElse(SMTP_SERVICE_AVAILABLE.defaultValue()));
    platformSettings.setImapServiceAvailable(
        ofNullable(dbSettings.get(IMAP_SERVICE_AVAILABLE.key()))
            .map(Setting::getValue)
            .orElse(IMAP_SERVICE_AVAILABLE.defaultValue()));
    platformSettings.setSmtpServiceError(
        ofNullable(dbSettings.get(SMTP_SERVICE_ERROR.key()))
            .map(Setting::getValue)
            .orElse(SMTP_SERVICE_ERROR.defaultValue()));
    platformSettings.setImapServiceError(
        ofNullable(dbSettings.get(IMAP_SERVICE_ERROR.key()))
            .map(Setting::getValue)
            .orElse(IMAP_SERVICE_ERROR.defaultValue()));

    // Authenticated user settings
    platformSettings.setMapTileServerLight(openAEVConfig.getMapTileServerLight());
    platformSettings.setMapTileServerDark(openAEVConfig.getMapTileServerDark());
    platformSettings.setPlatformId(
        ofNullable(dbSettings.get(PLATFORM_INSTANCE.key()))
            .map(Setting::getValue)
            .orElse(PLATFORM_INSTANCE.defaultValue()));
    platformSettings.setDefaultTenantId(Tenant.DEFAULT_TENANT_UUID);
    platformSettings.setPlatformName(
        ofNullable(dbSettings.get(PLATFORM_NAME.key()))
            .map(Setting::getValue)
            .orElse(PLATFORM_NAME.defaultValue()));
    platformSettings.setPlatformBaseUrl(openAEVConfig.getBaseUrl());
    platformSettings.setPlatformAgentUrl(openAEVConfig.getBaseUrlForAgent());
    platformSettings.setPlatformVersion(openAEVConfig.getVersion());
    platformSettings.setPlatformCommit(
        StringUtils.hasText(openAEVConfig.getCommit()) ? openAEVConfig.getCommit() : null);
    platformSettings.setXtmOneConfigured(xtmOneConfig.isConfigured());
    platformSettings.setExternalFindingsIngest(true);
    // Where the browser opens XTM One: its published identity, not an internal address.
    platformSettings.setXtmOneUrl(xtmOneIdentity.browserUrl());

    platformSettings.setAiHasToken(StringUtils.hasText(aiConfig.getToken()));
    platformSettings.setAiType(aiConfig.getType());
    platformSettings.setAiModel(aiConfig.getModel());
    // Chatbot AI CGU status: empty = "pending" (never validated), otherwise stored as-is
    String cguStatusValue =
        getValueFromMapOfSettings(dbSettings, FILIGRAN_CHATBOT_AI_CGU_STATUS.key());
    if (cguStatusValue != null && !cguStatusValue.isEmpty()) {
      platformSettings.setChatbotAiCguStatus(cguStatusValue);
    } else {
      platformSettings.setChatbotAiCguStatus("pending");
    }
    platformSettings.setExecutorTaniumEnable(false);
    platformSettings.setTelemetryManagerEnable(openTelemetry instanceof OpenTelemetrySdk);

    // Admin-only settings
    OpenAEVPrincipal user = currentUser();
    if (user != null && user.isAdmin()) {
      platformSettings.setPostgreVersion(settingRepository.getServerVersion());
      platformSettings.setJavaVersion(Runtime.version().toString());
      platformSettings.setRabbitMQVersion(rabbitmqService.getVersion());
      platformSettings.setAnalyticsEngineType(engineService.getEngineType().getKey());
      platformSettings.setAnalyticsEngineVersion(engineService.getEngineVersion());
    }

    // EXPECTATION
    platformSettings.setDetectionExpirationTime(
        expectationPropertiesConfig.getDetectionExpirationTime());
    platformSettings.setPreventionExpirationTime(
        expectationPropertiesConfig.getPreventionExpirationTime());
    platformSettings.setLoggingExpirationTime(
        expectationPropertiesConfig.getLoggingExpirationTime());
    platformSettings.setVulnerabilityExpirationTime(
        expectationPropertiesConfig.getVulnerabilityExpirationTime());
    platformSettings.setChallengeExpirationTime(
        expectationPropertiesConfig.getChallengeExpirationTime());
    platformSettings.setArticleExpirationTime(
        expectationPropertiesConfig.getArticleExpirationTime());
    platformSettings.setManualExpirationTime(expectationPropertiesConfig.getManualExpirationTime());
    platformSettings.setExpectationDefaultScoreValue(
        expectationPropertiesConfig.getDefaultExpectationScoreValue());

    // XTM Hub
    platformSettings.setXtmHubEnable(xtmHubConfig.getEnable());
    platformSettings.setXtmHubUrl(xtmHubConfig.getUrl());
    platformSettings.setXtmHubReachable(xtmHubConnectivityService.isReachable());
    platformSettings.setXtmHubShouldSendConnectivityEmail(
        ofNullable(dbSettings.get(XTM_HUB_SHOULD_SEND_CONNECTIVITY_EMAIL.key()))
            .map(Setting::getValue)
            .orElse(XTM_HUB_SHOULD_SEND_CONNECTIVITY_EMAIL.defaultValue()));

    // XTM Composer: what it reported, only once one is registered
    if (StringUtils.hasText(getValueFromMapOfSettings(dbSettings, XTM_COMPOSER_ID.key()))) {
      platformSettings.setXtmComposerVersion(
          ofNullable(getValueFromMapOfSettings(dbSettings, XTM_COMPOSER_VERSION.key()))
              .filter(StringUtils::hasText)
              .orElse(XTM_COMPOSER_VERSION.defaultValue()));
      platformSettings.setXtmComposerImage(
          ofNullable(getValueFromMapOfSettings(dbSettings, XTM_COMPOSER_IMAGE.key()))
              .orElse(XTM_COMPOSER_IMAGE.defaultValue()));
      platformSettings.setXtmComposerLastConnectivityCheck(
          getValueFromMapOfSettings(dbSettings, XTM_COMPOSER_LAST_CONNECTIVITY_CHECK.key()));
    }

    // SESSION MANAGEMENT
    platformSettings.setPlatformSessionTimeout(sessionTimeout.toMillis());
    platformSettings.setPlatformSessionIdleTimeout(
        openAEVConfig.getSessionIdleTimeout().toMillis());
    platformSettings.setPlatformSessionMaxConcurrent(
        ofNullable(dbSettings.get(PLATFORM_SESSION_MAX_CONCURRENT.key()))
            .map(Setting::getValue)
            .map(Integer::parseInt)
            .orElse(Integer.parseInt(PLATFORM_SESSION_MAX_CONCURRENT.defaultValue())));

    // RUNTIME SETTINGS: env var > value set in the UI > configured default
    platformSettings.setRuntimeSettings(
        runtimeSettingsService.resolveAll().stream()
            .map(
                resolved ->
                    new RuntimeSettingOutput(
                        resolved.setting().key(),
                        resolved.value(),
                        resolved.source().label(),
                        resolved.envVar(),
                        resolved.locked(),
                        resolved.setting().type().name().toLowerCase(java.util.Locale.ROOT),
                        resolved.setting().type() == RuntimeSetting.Type.INTEGER
                            ? resolved.setting().min()
                            : null,
                        resolved.setting().type() == RuntimeSetting.Type.INTEGER
                            ? resolved.setting().max()
                            : null,
                        resolved.setting().enterpriseOnly()))
            .toList());
    return platformSettings;
  }

  /**
   * Get platform version
   *
   * @return platform version
   */
  public String getPlatformVersion() {
    return openAEVConfig.getVersion();
  }

  /**
   * Get this instance's creation date, written once at first startup (see {@link
   * InstanceCreationDate}). It bounds the validity of a {@code ci} XTM license, which must not
   * outlive the pipeline that created the instance.
   *
   * @return the creation date, or empty when it is missing or unreadable
   */
  public Optional<Instant> findInstanceCreationDate() {
    return this.settingRepository
        .findByKeyAndTenantIsNull(PLATFORM_INSTANCE_CREATION.key())
        .map(Setting::getValue)
        .flatMap(InstanceCreationDate::parse);
  }

  public Map<String, Setting> findSettingsByKeys(List<String> keys) {
    return mapOfSettings(this.settingRepository.findAllByKeyInAndTenantIsNull(keys));
  }

  private ThemeInput createThemeInput(Map<String, Setting> dbSettings, String themeType) {
    ThemeInput themeInput = new ThemeInput();
    themeInput.setBackgroundColor(
        getValueFromMapOfSettings(
            dbSettings, themeType + "." + Theme.THEME_KEYS.BACKGROUND_COLOR.key()));
    themeInput.setPaperColor(
        getValueFromMapOfSettings(
            dbSettings, themeType + "." + Theme.THEME_KEYS.PAPER_COLOR.key()));
    themeInput.setNavigationColor(
        getValueFromMapOfSettings(
            dbSettings, themeType + "." + Theme.THEME_KEYS.NAVIGATION_COLOR.key()));
    themeInput.setPrimaryColor(
        getValueFromMapOfSettings(
            dbSettings, themeType + "." + Theme.THEME_KEYS.PRIMARY_COLOR.key()));
    themeInput.setSecondaryColor(
        getValueFromMapOfSettings(
            dbSettings, themeType + "." + Theme.THEME_KEYS.SECONDARY_COLOR.key()));
    themeInput.setAccentColor(
        getValueFromMapOfSettings(
            dbSettings, themeType + "." + Theme.THEME_KEYS.ACCENT_COLOR.key()));
    themeInput.setTextColor(
        getValueFromMapOfSettings(dbSettings, themeType + "." + Theme.THEME_KEYS.TEXT_COLOR.key()));
    themeInput.setLogoUrl(
        getValueFromMapOfSettings(dbSettings, themeType + "." + Theme.THEME_KEYS.LOGO_URL.key()));
    themeInput.setLogoLoginUrl(
        getValueFromMapOfSettings(
            dbSettings, themeType + "." + Theme.THEME_KEYS.LOGO_LOGIN_URL.key()));
    themeInput.setLogoUrlCollapsed(
        getValueFromMapOfSettings(
            dbSettings, themeType + "." + Theme.THEME_KEYS.LOGO_URL_COLLAPSED.key()));
    themeInput.setLoginAsideColor(
        getValueFromMapOfSettings(
            dbSettings, themeType + "." + Theme.THEME_KEYS.LOGIN_ASIDE_COLOR.key()));
    themeInput.setLoginAsideGradientStart(
        getValueFromMapOfSettings(
            dbSettings, themeType + "." + Theme.THEME_KEYS.LOGIN_ASIDE_GRADIENT_START.key()));
    themeInput.setLoginAsideGradientEnd(
        getValueFromMapOfSettings(
            dbSettings, themeType + "." + Theme.THEME_KEYS.LOGIN_ASIDE_GRADIENT_END.key()));
    themeInput.setLoginAsideImage(
        getValueFromMapOfSettings(
            dbSettings, themeType + "." + Theme.THEME_KEYS.LOGIN_ASIDE_IMAGE.key()));
    return themeInput;
  }

  // -- UPDATE SETTINGS --
  public Optional<Setting> setting(String key) {
    return this.settingRepository.findByKeyAndTenantIsNull(key);
  }

  public PlatformSettings updateSettingsEnterpriseEdition(
      SettingsEnterpriseEditionUpdateInput input) throws Exception {
    Map<String, Setting> dbSettings = mapOfSettings(this.settingRepository.findAllByTenantIsNull());
    List<Setting> settingsToSave = new ArrayList<>();
    String certPem = input.getEnterpriseEdition();
    // Enterprise Edition granted by the Filigran license of XTM One is not revocable here: XTM One
    // owns it. Installing an own license stays possible (it then takes precedence).
    if ((certPem == null || certPem.isBlank())
        && licenseCacheManager.getEnterpriseEditionInfo().getSource() == LicenseSource.xtm_one) {
      throw new BadRequestException(
          "The Enterprise Edition is granted by the Filigran license of XTM One and cannot be"
              + " disabled in this platform");
    }
    if (certPem != null && !certPem.isEmpty()) {
      License license = enterpriseEditionService.verifyCertificate(certPem);
      if (!license.isLicenseValidated()) {
        throw new BadRequestException("Invalid certificate");
      }
    }
    settingsToSave.add(resolveFromMap(dbSettings, PLATFORM_ENTERPRISE_LICENSE.key(), certPem));
    settingRepository.saveAll(settingsToSave);
    licenseCacheManager.refreshAndNotify();
    return findSettings();
  }

  public PlatformSettings updateSettingsPlatformWhitemark(
      SettingsPlatformWhitemarkUpdateInput input) {
    Map<String, Setting> dbSettings = mapOfSettings(this.settingRepository.findAllByTenantIsNull());
    List<Setting> settingsToSave = new ArrayList<>();
    settingsToSave.add(
        resolveFromMap(dbSettings, PLATFORM_WHITEMARK.key(), input.getPlatformWhitemark()));
    settingRepository.saveAll(settingsToSave);
    return findSettings();
  }

  public PlatformSettings updateSettingsSessions(SettingsSessionsUpdateInput input) {
    Map<String, Setting> dbSettings = mapOfSettings(this.settingRepository.findAllByTenantIsNull());
    List<Setting> settingsToSave = new ArrayList<>();
    settingsToSave.add(
        resolveFromMap(
            dbSettings,
            PLATFORM_SESSION_MAX_CONCURRENT.key(),
            String.valueOf(input.getPlatformSessionMaxConcurrent())));
    settingRepository.saveAll(settingsToSave);
    return findSettings();
  }

  public PlatformSettings updateSettingsRuntime(SettingsRuntimeUpdateInput input) {
    runtimeSettingsService.update(input.getSettings());
    return findSettings();
  }

  public PlatformSettings updateChatbotAiCguStatus(SettingsChatbotAiCguUpdateInput input) {
    Map<String, Setting> dbSettings = mapOfSettings(this.settingRepository.findAllByTenantIsNull());
    List<Setting> settingsToSave = new ArrayList<>();
    settingsToSave.add(
        resolveFromMap(dbSettings, FILIGRAN_CHATBOT_AI_CGU_STATUS.key(), input.getStatus()));
    settingRepository.saveAll(settingsToSave);
    return findSettings();
  }

  public PlatformSettings updateSettingsPolicies(PolicyInput input) {
    Map<String, Setting> dbSettings = mapOfSettings(this.settingRepository.findAllByTenantIsNull());
    List<Setting> settingsToSave = new ArrayList<>();
    settingsToSave.add(
        resolveFromMap(dbSettings, PLATFORM_LOGIN_MESSAGE.key(), input.getLoginMessage()));
    settingsToSave.add(
        resolveFromMap(dbSettings, PLATFORM_CONSENT_MESSAGE.key(), input.getConsentMessage()));
    settingsToSave.add(
        resolveFromMap(
            dbSettings, PLATFORM_CONSENT_CONFIRM_TEXT.key(), input.getConsentConfirmText()));
    settingRepository.saveAll(settingsToSave);
    return findSettings();
  }

  public PlatformSettings updateThemeLight(ThemeInput input) {
    return updateTheme(input, THEME_TYPE_LIGHT);
  }

  public PlatformSettings updateThemeDark(ThemeInput input) {
    return updateTheme(input, THEME_TYPE_DARK);
  }

  private PlatformSettings updateTheme(ThemeInput input, String themeType) {
    validateThemeUrl(input.getLogoUrl());
    validateThemeUrl(input.getLogoUrlCollapsed());
    validateThemeUrl(input.getLogoLoginUrl());
    validateThemeUrl(input.getLoginAsideImage());

    Map<String, Setting> dbSettings = mapOfSettings(this.settingRepository.findAllByTenantIsNull());
    List<Setting> settingsToSave = new ArrayList<>();

    settingsToSave.add(
        resolveFromMap(
            dbSettings,
            themeType + "." + Theme.THEME_KEYS.BACKGROUND_COLOR.key(),
            input.getBackgroundColor()));
    settingsToSave.add(
        resolveFromMap(
            dbSettings,
            themeType + "." + Theme.THEME_KEYS.PAPER_COLOR.key(),
            input.getPaperColor()));
    settingsToSave.add(
        resolveFromMap(
            dbSettings,
            themeType + "." + Theme.THEME_KEYS.NAVIGATION_COLOR.key(),
            input.getNavigationColor()));
    settingsToSave.add(
        resolveFromMap(
            dbSettings,
            themeType + "." + Theme.THEME_KEYS.PRIMARY_COLOR.key(),
            input.getPrimaryColor()));
    settingsToSave.add(
        resolveFromMap(
            dbSettings,
            themeType + "." + Theme.THEME_KEYS.SECONDARY_COLOR.key(),
            input.getSecondaryColor()));
    settingsToSave.add(
        resolveFromMap(
            dbSettings,
            themeType + "." + Theme.THEME_KEYS.ACCENT_COLOR.key(),
            input.getAccentColor()));
    settingsToSave.add(
        resolveFromMap(
            dbSettings, themeType + "." + Theme.THEME_KEYS.TEXT_COLOR.key(), input.getTextColor()));
    settingsToSave.add(
        resolveFromMap(
            dbSettings, themeType + "." + Theme.THEME_KEYS.LOGO_URL.key(), input.getLogoUrl()));
    settingsToSave.add(
        resolveFromMap(
            dbSettings,
            themeType + "." + Theme.THEME_KEYS.LOGO_URL_COLLAPSED.key(),
            input.getLogoUrlCollapsed()));
    settingsToSave.add(
        resolveFromMap(
            dbSettings,
            themeType + "." + Theme.THEME_KEYS.LOGO_LOGIN_URL.key(),
            input.getLogoLoginUrl()));
    settingsToSave.add(
        resolveFromMap(
            dbSettings,
            themeType + "." + Theme.THEME_KEYS.LOGIN_ASIDE_COLOR.key(),
            input.getLoginAsideColor()));
    settingsToSave.add(
        resolveFromMap(
            dbSettings,
            themeType + "." + Theme.THEME_KEYS.LOGIN_ASIDE_GRADIENT_START.key(),
            input.getLoginAsideGradientStart()));
    settingsToSave.add(
        resolveFromMap(
            dbSettings,
            themeType + "." + Theme.THEME_KEYS.LOGIN_ASIDE_GRADIENT_END.key(),
            input.getLoginAsideGradientEnd()));
    settingsToSave.add(
        resolveFromMap(
            dbSettings,
            themeType + "." + Theme.THEME_KEYS.LOGIN_ASIDE_IMAGE.key(),
            input.getLoginAsideImage()));

    List<Setting> update = new ArrayList<>();
    List<String> delete = new ArrayList<>();
    settingsToSave.forEach(
        setting -> {
          if (StringUtils.hasText(setting.getValue())) {
            update.add(setting);
          } else if (StringUtils.hasText(setting.getId())) {
            delete.add(setting.getId());
          }
        });

    settingRepository.deleteAllById(delete);
    settingRepository.saveAll(update);
    return findSettings();
  }

  /**
   * Rejects theme image/logo urls that are not well-formed http(s) urls pointing at a public
   * target, to prevent SSRF via platform-level theme configuration.
   */
  private void validateThemeUrl(String url) {
    if (StringUtils.hasText(url)) {
      themeAssetUrlValidator.validateUrl(url);
    }
  }

  /**
   * Saves a map of settings
   *
   * @param settingsMap map of settings to save
   * @return map of settings saved
   */
  public Map<String, Setting> saveSettings(Map<String, String> settingsMap) {
    Map<String, Setting> dbSettings =
        this.findSettingsByKeys(new ArrayList<>(settingsMap.keySet()));

    List<Setting> settingsToSave = new ArrayList<>();
    settingsMap.forEach(
        (key, value) -> {
          settingsToSave.add(resolveFromMap(dbSettings, key, value));
        });

    return mapOfSettings(fromIterable(this.settingRepository.saveAll(settingsToSave)));
  }

  public void updateXTMHubEmailNotification(boolean shouldSendConnectivityEmail) {
    Optional<Setting> current =
        this.settingRepository.findByKeyAndTenantIsNull(
            XTM_HUB_SHOULD_SEND_CONNECTIVITY_EMAIL.key());
    boolean currentValue = current.map(s -> Boolean.parseBoolean(s.getValue())).orElse(true);
    if (currentValue != shouldSendConnectivityEmail) {
      Setting setting =
          resolve(
              current,
              XTM_HUB_SHOULD_SEND_CONNECTIVITY_EMAIL.key(),
              String.valueOf(shouldSendConnectivityEmail));
      settingRepository.save(setting);
    }
  }

  // -- PLATFORM MESSAGE --

  public void cleanMessage(@NotBlank final BannerMessage.BANNER_KEYS banner) {
    settingRepository.deleteByKeyIn(List.of(PLATFORM_BANNER + "." + banner.key()));
  }

  public void errorMessage(@NotBlank final BannerMessage.BANNER_KEYS banner) {
    settingRepository.insertPlatformSettingIfAbsent(
        UUID.randomUUID().toString(), PLATFORM_BANNER + "." + banner.key(), banner.level().name());
  }

  /**
   * Records whether {@code source} (an executor of a tenant, for example) raises {@code banner},
   * then writes the banner from the reports of every source. The reports are platform rows of
   * {@code parameters}, one per source that raises the banner and renewed each time it reports, so
   * any node computes the same banner from the same rows: it shows while at least one source
   * reported within {@link #BANNER_SOURCE_TTL}, and clears otherwise. A report not renewed within
   * that time (a node that died, an executor removed without stopping) is deleted here. Callers are
   * serialised on the banner by a transaction-level lock. Runs in a platform-write transaction.
   */
  public void reportMessageSource(
      @NotBlank final BannerMessage.BANNER_KEYS banner, @NotBlank String source, boolean raised) {
    String bannerKey = PLATFORM_BANNER + "." + banner.key();
    settingRepository.lockUntilEndOfTransaction(bannerKey);
    String sourceKey = BANNER_SOURCE_PREFIX + banner.key() + "." + source;
    if (raised) {
      Setting report =
          settingRepository
              .findByKeyAndTenantIsNull(sourceKey)
              .orElseGet(() -> new Setting(sourceKey, ""));
      report.setValue(String.valueOf(System.currentTimeMillis()));
      settingRepository.save(report);
    } else {
      settingRepository.deleteByKeyIn(List.of(sourceKey));
    }
    syncMessage(banner);
  }

  private void syncMessage(final BannerMessage.BANNER_KEYS banner) {
    long oldestLive = System.currentTimeMillis() - BANNER_SOURCE_TTL.toMillis();
    List<Setting> reports =
        settingRepository.findAllByKeyStartingWithAndTenantIsNull(
            BANNER_SOURCE_PREFIX + banner.key() + ".");
    List<String> expired =
        reports.stream()
            .filter(report -> !isLive(report, oldestLive))
            .map(Setting::getKey)
            .toList();
    if (!expired.isEmpty()) {
      settingRepository.deleteByKeyIn(expired);
    }
    if (reports.size() > expired.size()) {
      errorMessage(banner);
    } else {
      cleanMessage(banner);
    }
  }

  private static boolean isLive(Setting report, long oldestLive) {
    try {
      return Long.parseLong(report.getValue()) >= oldestLive;
    } catch (NumberFormatException e) {
      return false;
    }
  }

  public boolean isPlatformWhiteMarked() {
    String defaultValue = SettingKeys.PLATFORM_WHITEMARK.defaultValue();
    Optional<Setting> platformWhiteMarkedSetting =
        this.setting(SettingKeys.PLATFORM_WHITEMARK.name().toLowerCase());
    return platformWhiteMarkedSetting
        .map(setting -> parseBoolean(setting.getValue()))
        .orElse(parseBoolean(defaultValue));
  }
}
