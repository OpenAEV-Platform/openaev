package io.openaev.rest.settings.response;

import static io.openaev.helper.MailHelper.resolveFromName;
import static lombok.AccessLevel.NONE;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.ee.License;
import io.swagger.v3.oas.annotations.ExternalDocumentation;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Setter
@Getter
@NoArgsConstructor
@AllArgsConstructor
public class PlatformSettings extends PublicPlatformSettings {

  @JsonProperty("platform_id")
  @Schema(description = "id of the platform")
  private String platformId;

  @JsonProperty("default_tenant_id")
  @Schema(description = "UUID of the default tenant")
  private String defaultTenantId;

  @NotBlank
  @JsonProperty("platform_name")
  @Schema(description = "Name of the platform")
  private String platformName;

  @JsonProperty("platform_base_url")
  @Schema(description = "Base URL of the platform")
  private String platformBaseUrl;

  @JsonProperty("platform_agent_url")
  @Schema(description = "Agent URL of the platform")
  private String platformAgentUrl;

  @JsonProperty("map_tile_server_light")
  @Schema(description = "URL of the server containing the map tile with light theme")
  private String mapTileServerLight;

  @JsonProperty("map_tile_server_dark")
  @Schema(description = "URL of the server containing the map tile with dark theme")
  private String mapTileServerDark;

  @JsonProperty("telemetry_manager_enable")
  @Schema(description = "True if telemetry manager enable")
  private Boolean telemetryManagerEnable;

  @JsonProperty("platform_version")
  @Schema(description = "Current version of the platform")
  private String platformVersion;

  @JsonProperty("platform_commit")
  @Schema(description = "Git commit the platform was built from, when the build provides it")
  private String platformCommit;

  @JsonProperty("postgre_version")
  @Schema(description = "Current version of the PostgreSQL")
  private String postgreVersion;

  @JsonProperty("java_version")
  @Schema(description = "Current version of Java")
  private String javaVersion;

  @JsonProperty("rabbitmq_version")
  @Schema(description = "Current version of RabbitMQ")
  private String rabbitMQVersion;

  @JsonProperty("analytics_engine_type")
  @Schema(description = "Type of analytics engine")
  private String analyticsEngineType;

  @JsonProperty("analytics_engine_version")
  @Schema(description = "Current version of analytics engine")
  private String analyticsEngineVersion;

  @JsonProperty("platform_external_findings_ingest")
  @Schema(
      description =
          "True when the platform records the findings an external source reports"
              + " (POST /api/tenants/{tenantId}/findings/external); absent on an older version")
  private Boolean externalFindingsIngest;

  @JsonProperty("platform_xtm_one_configured")
  @Schema(description = "True if XTM One is configured (url and token set)")
  private Boolean xtmOneConfigured;

  @JsonProperty("platform_xtm_one_url")
  @Schema(
      description =
          "URL a browser opens XTM One on: the identity it publishes, else its configured URL")
  private String xtmOneUrl;

  @JsonProperty("filigran_chatbot_ai_cgu_status")
  @Schema(description = "Chatbot AI CGU acceptance status: pending, enabled, or disabled")
  private String chatbotAiCguStatus;

  @JsonProperty("platform_ai_has_token")
  @Schema(description = "True if we have an AI token")
  private Boolean aiHasToken;

  @JsonProperty("platform_ai_type")
  @Schema(
      description = "Type of AI (mistralai or openai)",
      externalDocs =
          @ExternalDocumentation(
              description = "How to configure AI service",
              url = "https://filigran.io/docs/reference/openaev/configuration/#ai"))
  private String aiType;

  @JsonProperty("platform_ai_model")
  @Schema(description = "Chosen model of AI")
  private String aiModel;

  @JsonProperty("executor_tanium_enable")
  @Schema(description = "True if the Tanium Executor is enabled")
  private Boolean executorTaniumEnable;

  // EXPECTATION
  @NotNull
  @JsonProperty("expectation_detection_expiration_time")
  @Schema(description = "Time to wait before detection time has expired")
  private long detectionExpirationTime;

  @NotNull
  @JsonProperty("expectation_prevention_expiration_time")
  @Schema(description = "Time to wait before prevention time has expired")
  private long preventionExpirationTime;

  @NotNull
  @JsonProperty("expectation_logging_expiration_time")
  @Schema(description = "Time to wait before logging time has expired")
  private long loggingExpirationTime;

  @NotNull
  @JsonProperty("expectation_vulnerability_expiration_time")
  @Schema(description = "Time to wait before vulnerability time has expired")
  private long vulnerabilityExpirationTime;

  @NotNull
  @JsonProperty("expectation_challenge_expiration_time")
  @Schema(description = "Time to wait before challenge time has expired")
  private long challengeExpirationTime;

  @NotNull
  @JsonProperty("expectation_article_expiration_time")
  @Schema(description = "Time to wait before article time has expired")
  private long articleExpirationTime;

  @NotNull
  @JsonProperty("expectation_manual_expiration_time")
  @Schema(description = "Time to wait before manual expectation time has expired")
  private long manualExpirationTime;

  @NotNull
  @JsonProperty("expectation_manual_default_score_value")
  @Schema(description = "Default score for manuel expectation")
  private int expectationDefaultScoreValue;

  // EMAIL CONFIG
  @JsonProperty("default_mailer")
  @Schema(description = "Sender mail to use by default for injects")
  private String defaultMailer;

  @Getter(NONE)
  @JsonProperty("default_mailer_name")
  @Schema(description = "Sender display name to use by default for injects")
  private String defaultMailerName;

  public String getDefaultMailerName() {
    return resolveFromName(defaultMailerName, defaultMailer);
  }

  @JsonProperty("default_reply_to")
  @Schema(description = "Reply to mail to use by default for injects")
  private String defaultReplyTo;

  // XTM Hub
  @JsonProperty("xtm_hub_enable")
  @Schema(description = "True if connection with XTM Hub is enabled")
  private Boolean xtmHubEnable;

  @JsonProperty("xtm_hub_url")
  @Schema(description = "Url of XTM Hub")
  private String xtmHubUrl;

  @JsonProperty("xtm_hub_reachable")
  @Schema(description = "True if xtmhub backend is reachable")
  private Boolean xtmHubReachable;

  @JsonProperty("xtm_hub_should_send_connectivity_email")
  @Schema(description = "XTM Hub should send connectivity email")
  private String xtmHubShouldSendConnectivityEmail;

  // XTM Composer: what it reported at its last registration or connectivity refresh, null when
  // no XTM Composer is registered
  @JsonProperty("xtm_composer_version")
  @Schema(description = "Version XTM Composer reported, 'unknown' when it reported none")
  private String xtmComposerVersion;

  @JsonProperty("xtm_composer_image")
  @Schema(description = "Container image XTM Composer reported, empty when it reported none")
  private String xtmComposerImage;

  @JsonProperty("xtm_composer_last_connectivity_check")
  @Schema(description = "Last connectivity check of XTM Composer")
  private String xtmComposerLastConnectivityCheck;

  @JsonProperty("smtp_service_available")
  @Schema(description = "SMTP Service availability")
  private String smtpServiceAvailable;

  @JsonProperty("imap_service_available")
  @Schema(description = "IMAP Service availability")
  private String imapServiceAvailable;

  @JsonProperty("smtp_service_error")
  @Schema(description = "Reason of the last SMTP connection failure, empty when it did not fail")
  private String smtpServiceError;

  @JsonProperty("imap_service_error")
  @Schema(description = "Reason of the last IMAP connection failure, empty when it did not fail")
  private String imapServiceError;

  @JsonProperty("platform_license")
  @Schema(description = "Platform licensing information")
  private License platformLicense;

  // SESSION MANAGEMENT
  @JsonProperty("platform_session_timeout")
  @Schema(
      description =
          "Rolling session timeout in milliseconds (every request extends the session by this"
              + " duration). Read-only, driven by server configuration")
  private Long platformSessionTimeout;

  @JsonProperty("platform_session_idle_timeout")
  @Schema(
      description =
          "Idle timeout in milliseconds before the UI locks the screen (0 = disabled). Read-only,"
              + " driven by server configuration")
  private Long platformSessionIdleTimeout;

  @JsonProperty("platform_session_max_concurrent")
  @Schema(description = "Maximum number of concurrent sessions per user (0 = unlimited)")
  private Integer platformSessionMaxConcurrent;

  // RUNTIME SETTINGS
  @JsonProperty("runtime_settings")
  @Schema(
      description =
          "Settings an administrator may change at runtime, each with its value in force and its"
              + " source: env (environment variable, read-only), ui or default")
  private java.util.List<RuntimeSettingOutput> runtimeSettings;
}
