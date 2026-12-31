package io.openaev.utils.base;

import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Setting;
import io.openaev.database.model.SettingKeys;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.SettingRepository;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

@Getter
@Slf4j
public abstract class ExternalServiceBase {

  public boolean serviceAvailable = false;

  private ExternalServiceFailure serviceFailure;

  public abstract SettingRepository getSettingRepository();

  public abstract TenantScopedTransaction getTenantScopedTransaction();

  protected abstract ServiceSettings getServiceSettings();

  public record ServiceSettings(String name, SettingKeys availableKey, SettingKeys errorKey) {}

  protected void saveServiceAvailable() {
    saveServiceState(true, null);
  }

  protected void saveServiceOff() {
    saveServiceState(false, null);
  }

  protected void saveServiceFailure(Exception exception) {
    ExternalServiceFailure failure = ExternalServiceFailure.of(exception);
    if (failure != this.serviceFailure) {
      log.error(
          "{} connection failed: {}", getServiceSettings().name(), failure.reason(), exception);
    }
    saveServiceState(false, failure);
  }

  /**
   * Persists the service's state, platform rows of the dual-scope {@code parameters} table ({@code
   * tenant_id IS NULL}). Called from a {@code @PostConstruct}/{@code @Scheduled} health check with
   * no ambient transaction or scope, so it opens its own short, platform-write transaction rather
   * than relying on one.
   */
  private void saveServiceState(boolean available, ExternalServiceFailure failure) {
    ServiceSettings settings = getServiceSettings();
    getTenantScopedTransaction()
        .executeAsPlatformWrite(
            TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
            () -> {
              saveSetting(settings.availableKey(), String.valueOf(available));
              saveSetting(settings.errorKey(), failure == null ? "" : failure.reason());
            });
    this.serviceAvailable = available;
    this.serviceFailure = failure;
  }

  private void saveSetting(SettingKeys key, String value) {
    Setting setting =
        getSettingRepository()
            .findByKeyAndTenantIsNull(key.key())
            .orElse(new Setting(key.key(), null));
    setting.setValue(value);
    getSettingRepository().save(setting);
  }
}
