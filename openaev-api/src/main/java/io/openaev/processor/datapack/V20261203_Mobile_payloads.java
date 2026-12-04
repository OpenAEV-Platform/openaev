package io.openaev.processor.datapack;

import io.openaev.context.TxCtx;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Payload;
import io.openaev.database.model.Tenant;
import io.openaev.rest.payload.form.PayloadUpsertInput;
import io.openaev.rest.payload.service.PayloadUpsertService;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.DataPackService;
import io.openaev.service.PreviewFeatureService;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Seeds the ATT&CK Mobile payload library: one Command payload per technique, its content an {@code
 * oaev://} marker the Android agent runs natively, tagged with its ATT&CK technique. Runs after
 * {@code V20261202} (the patterns it tags must already exist, same tenant run). Gated by
 * ANDROID_AGENT and idempotent (upsert by external id).
 */
@Component
@Slf4j
public class V20261203_Mobile_payloads extends DataPack {

  private record PayloadSeed(String externalId, String name, String marker, String technique) {}

  private static final List<PayloadSeed> PAYLOADS =
      List.of(
          new PayloadSeed(
              "oaev-android-t1418",
              "Android - Software Discovery (installed packages)",
              "oaev://discovery/packages",
              "T1418"),
          new PayloadSeed(
              "oaev-android-t1422",
              "Android - Network Configuration Discovery",
              "oaev://discovery/network",
              "T1422"),
          new PayloadSeed(
              "oaev-android-t1426",
              "Android - System Information Discovery",
              "oaev://discovery/device",
              "T1426"),
          new PayloadSeed(
              "oaev-android-t1633",
              "Android - Sandbox / Emulator Evasion",
              "oaev://evasion/sandbox",
              "T1633"),
          new PayloadSeed(
              "oaev-android-t1417",
              "Android - Accessibility Services Recon",
              "oaev://discovery/accessibility",
              "T1417"),
          new PayloadSeed(
              "oaev-android-t1517",
              "Android - Notification Listeners Recon",
              "oaev://discovery/notifications",
              "T1517"),
          new PayloadSeed(
              "oaev-android-contacts",
              "Android - Contacts Access (capability proof)",
              "oaev://access/contacts",
              "T1636"),
          new PayloadSeed(
              "oaev-android-first-contact",
              "Android - First Contact Exfiltration",
              "oaev://access/first-contact",
              "T1636"),
          new PayloadSeed(
              "oaev-android-sms",
              "Android - SMS Access (capability proof)",
              "oaev://access/sms",
              "T1636"),
          new PayloadSeed(
              "oaev-android-last-sms",
              "Android - Last SMS Exfiltration",
              "oaev://access/last-sms",
              "T1636"),
          new PayloadSeed(
              "oaev-android-notifaccess",
              "Android - Notification Access (capability proof)",
              "oaev://access/notifications",
              "T1517"));

  private final PayloadUpsertService payloadUpsertService;
  private final PreviewFeatureService previewFeatureService;

  public V20261203_Mobile_payloads(
      DataPackService dataPackService,
      PayloadUpsertService payloadUpsertService,
      PreviewFeatureService previewFeatureService) {
    super(dataPackService);
    this.payloadUpsertService = payloadUpsertService;
    this.previewFeatureService = previewFeatureService;
  }

  @Override
  protected boolean doProcess(Tenant tenant) {
    if (!previewFeatureService.isFeatureEnabled(PreviewFeature.ANDROID_AGENT)) {
      return false;
    }
    try {
      TxCtx ctx = TxCtx.forTenant(tenant.getId());
      PAYLOADS.forEach(seed -> payloadUpsertService.upsertPayload(ctx, toInput(seed)));
      return true;
    } catch (Exception e) {
      log.error("Failed to seed mobile payloads for tenant {}", tenant.getId(), e);
      return false;
    }
  }

  private PayloadUpsertInput toInput(PayloadSeed seed) {
    PayloadUpsertInput input = new PayloadUpsertInput();
    input.setType("Command");
    input.setName(seed.name());
    input.setSource(Payload.PAYLOAD_SOURCE.MANUAL);
    input.setStatus(Payload.PAYLOAD_STATUS.VERIFIED);
    input.setExternalId(seed.externalId());
    input.setPlatforms(new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Android});
    input.setExecutor("sh");
    input.setContent(seed.marker());
    input.setAttackPatternsExternalIds(List.of(seed.technique()));
    return input;
  }
}
