package io.openaev.processor.datapack;

import io.openaev.database.model.AttackPattern;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.AttackPatternRepository;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.DataPackService;
import io.openaev.service.PreviewFeatureService;
import java.util.List;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Seeds the ATT&CK Mobile techniques the Android agent maps to, so its payloads can be tagged. The
 * full mobile-attack matrix normally comes from the MITRE connector; here we only add the handful
 * we use. Gated by ANDROID_AGENT: when the flag is off, {@link #doProcess} returns false so the
 * pack is not registered and runs again at the next boot — it seeds the first time the flag is on.
 */
@Component
@Slf4j
public class V20261202_Mobile_attack_patterns extends DataPack {

  private record Seed(String externalId, String name, String description) {}

  private static final List<Seed> MOBILE_PATTERNS =
      List.of(
          new Seed(
              "T1418", "Software Discovery", "Enumerate the applications installed on a device."),
          new Seed(
              "T1422",
              "System Network Configuration Discovery",
              "Obtain network configuration (interfaces, addresses) of a device."),
          new Seed(
              "T1426",
              "System Information Discovery",
              "Collect device, OS and identifier information."),
          new Seed(
              "T1633",
              "Virtualization/Sandbox Evasion",
              "Detect an analysis environment (emulator, rooted or debuggable device) before acting."),
          new Seed(
              "T1417",
              "Input Capture",
              "Capture user input, e.g. through an accessibility service, to obtain credentials."),
          new Seed(
              "T1517",
              "Access Notifications",
              "Collect data from notifications through an enabled notification listener."),
          new Seed(
              "T1636",
              "Protected User Data",
              "Access protected user data such as contacts and SMS messages."));

  private final AttackPatternRepository attackPatternRepository;
  private final PreviewFeatureService previewFeatureService;

  public V20261202_Mobile_attack_patterns(
      DataPackService dataPackService,
      AttackPatternRepository attackPatternRepository,
      PreviewFeatureService previewFeatureService) {
    super(dataPackService);
    this.attackPatternRepository = attackPatternRepository;
    this.previewFeatureService = previewFeatureService;
  }

  @Override
  protected boolean doProcess(Tenant tenant) {
    if (!previewFeatureService.isFeatureEnabled(PreviewFeature.ANDROID_AGENT)) {
      // Not registered, so the pack retries at the next boot once the flag is enabled.
      return false;
    }
    try {
      MOBILE_PATTERNS.forEach(seed -> createIfMissing(tenant, seed));
      return true;
    } catch (Exception e) {
      log.error("Failed to seed mobile ATT&CK patterns for tenant {}", tenant.getId(), e);
      return false;
    }
  }

  private void createIfMissing(Tenant tenant, Seed seed) {
    // The datapack transaction is scoped to this tenant, so the lookup is tenant-local: each tenant
    // gets its own copy, idempotently.
    if (attackPatternRepository.findByExternalId(seed.externalId()).isPresent()) {
      return;
    }
    AttackPattern attackPattern = new AttackPattern();
    attackPattern.setStixId(
        "attack-pattern--" + UUID.nameUUIDFromBytes(("mobile-" + seed.externalId()).getBytes()));
    attackPattern.setName(seed.name());
    attackPattern.setDescription(seed.description());
    attackPattern.setExternalId(seed.externalId());
    attackPattern.setPlatforms(new String[] {"Android"});
    attackPattern.setTenant(tenant); // attack_patterns.tenant_id is NOT NULL
    attackPatternRepository.save(attackPattern);
    log.info("Seeded ATT&CK Mobile pattern {} for tenant {}", seed.externalId(), tenant.getId());
  }
}
