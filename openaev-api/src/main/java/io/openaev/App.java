package io.openaev;

import static io.openaev.database.model.SettingKeys.PLATFORM_INSTANCE;
import static io.openaev.database.model.SettingKeys.PLATFORM_INSTANCE_CREATION;

import io.openaev.config.OpenAEVConfig;
import io.openaev.config.cache.LicenseCacheManager;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Setting;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.SettingRepository;
import io.openaev.debug.DebugLogCorrelationListener;
import io.openaev.debug.DebugTracingContextInitializer;
import io.openaev.tools.FlywayMigrationValidator;
import io.openaev.utils.InstanceCreationDate;
import jakarta.annotation.PostConstruct;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.IntConsumer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.logging.log4j.util.Strings;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;

@SpringBootApplication
@Slf4j
@RequiredArgsConstructor
public class App {

  private final SettingRepository settingRepository;
  private final OpenAEVConfig openAEVConfig;
  private final LicenseCacheManager licenseCacheManager;
  private final TenantScopedTransaction tenantScopedTransaction;

  public static void main(String[] args) {
    FlywayMigrationValidator.validateFlywayMigrationNames();
    runOrExit(() -> application().run(args), System::exit);
  }

  /**
   * Runs the startup and exits the JVM with status 1 when it fails. Spring only logs the failure
   * and returns: threads started before it (search engine client, RabbitMQ connections) would keep
   * the process alive with no web server, and the orchestrator would never restart it.
   *
   * <p>A devtools restart ends the original main thread with a {@code SilentExitException}, which
   * is rethrown so the restarted application keeps running.
   */
  static void runOrExit(Runnable startup, IntConsumer exit) {
    try {
      startup.run();
    } catch (Throwable failure) {
      if (isDevtoolsSilentExit(failure)) {
        throw failure;
      }
      exit.accept(1);
    }
  }

  private static boolean isDevtoolsSilentExit(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause.getClass().getSimpleName().equals("SilentExitException")) {
        return true;
      }
    }
    return false;
  }

  /**
   * Builds the production application. {@link DebugTracingContextInitializer} excludes the tracing
   * auto-configuration unless debug mode is active; it is registered here for production and via
   * src/test/resources spring.factories for tests (an EnvironmentPostProcessor /
   * context.initializer.classes does not run under {@code @SpringBootTest}).
   */
  static SpringApplicationBuilder application() {
    // commons-codec 1.23.0 decodes Base64 strictly and rejects the SAML metadata certificates that
    // OpenSAML trims; shib-support 9.3.0 can strip whitespace first. Read on first decode.
    System.setProperty("net.shibboleth.shared.codec.base64.sanitizeWhitespace", "true");
    return new SpringApplicationBuilder(App.class)
        .initializers(new DebugTracingContextInitializer())
        .listeners(new DebugLogCorrelationListener());
  }

  @PostConstruct
  public void init() {
    log.info("Startup init");
    // parameters is a dual-scope (platform-write) table: the instance-id bootstrap below reads and
    // writes a platform row (tenant_id IS NULL) with no HTTP request or tenant data around it, so
    // it
    // carries its own explicit scope and platform-write marking.
    String platformId =
        tenantScopedTransaction.executeAsPlatformWrite(
            TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID), this::initInstanceId);
    licenseCacheManager.refreshAndNotify();
    log.info("Startup of the platform - Platform Instance ID: {}", platformId);
  }

  /** The instance-id bootstrap: reads, and on first boot or override creates, the platform row. */
  private String initInstanceId() {
    // Get the platform instance id
    Optional<Setting> instanceId =
        this.settingRepository.findByKeyAndTenantIsNull(PLATFORM_INSTANCE.key());
    Optional<Setting> instanceCreationDate =
        this.settingRepository.findByKeyAndTenantIsNull(PLATFORM_INSTANCE_CREATION.key());

    String platformId;

    // If we don't have a platform instance id or if it's been specified as another value than the
    // one in the database
    if (instanceId.isEmpty()
        || (!Strings.isBlank(openAEVConfig.getInstanceId())
            && !instanceId.get().getValue().equals(openAEVConfig.getInstanceId()))) {
      log.info("Updating platform instance id");
      // We update the platform instance id using a random UUID if the value does not exist in the
      // database
      platformId = UUID.randomUUID().toString();
      Setting instanceIdSetting =
          instanceId.orElse(new Setting(PLATFORM_INSTANCE.key(), platformId));

      // If it's been specified as a specific id, we validate that it's a proper UUID and use it
      if (!Strings.isBlank(openAEVConfig.getInstanceId())) {
        platformId = openAEVConfig.getInstanceId();
        instanceIdSetting.setValue(UUID.fromString(openAEVConfig.getInstanceId()).toString());
      }

      settingRepository.save(instanceIdSetting);
    } else {
      platformId = instanceId.get().getValue();
    }
    keepInstanceCreationDate(instanceCreationDate, instanceId.isEmpty());
    return platformId;
  }

  /**
   * Keeps the earliest known creation date of this instance. It bounds a {@code ci} XTM license, so
   * it is written once, with the first instance id, and never moved afterwards: not when the
   * configured instance id changes, not when the value is missing, unreadable or in the future
   * (each of which refuses a {@code ci} license until the value is corrected). A readable value
   * that is not canonical (the legacy {@link java.sql.Timestamp} form, another offset than {@code
   * Z}) is rewritten as the same instant in ISO-8601 UTC.
   */
  private void keepInstanceCreationDate(Optional<Setting> stored, boolean newInstance) {
    String value = stored.map(Setting::getValue).orElse(null);
    if (value == null || value.isBlank()) {
      if (newInstance) {
        Setting setting = stored.orElseGet(() -> new Setting(PLATFORM_INSTANCE_CREATION.key(), ""));
        setting.setValue(InstanceCreationDate.format(Instant.now()));
        settingRepository.save(setting);
      } else {
        log.error(
            "The creation date of this instance is missing and is not set again: a ci XTM license is"
                + " refused.");
      }
      return;
    }
    Optional<Instant> creationDate = InstanceCreationDate.parse(value);
    if (creationDate.isEmpty()) {
      log.error(
          "The creation date of this instance cannot be read (expected {}): a ci XTM license is"
              + " refused until it is corrected.",
          InstanceCreationDate.READABLE_FORMS);
      return;
    }
    if (creationDate.get().isAfter(Instant.now())) {
      log.error(
          "The creation date of this instance ({}) is in the future: a ci XTM license is refused"
              + " until it is corrected.",
          creationDate.get());
    }
    if (!InstanceCreationDate.isCanonical(value)) {
      Setting setting = stored.get();
      setting.setValue(InstanceCreationDate.format(creationDate.get()));
      settingRepository.save(setting);
    }
  }
}
