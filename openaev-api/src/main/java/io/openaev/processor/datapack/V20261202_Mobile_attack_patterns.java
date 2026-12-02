package io.openaev.processor.datapack;

import io.openaev.database.model.AttackPattern;
import io.openaev.database.model.KillChainPhase;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.AttackPatternRepository;
import io.openaev.database.repository.KillChainPhaseRepository;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.DataPackService;
import io.openaev.service.PreviewFeatureService;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Seeds the ATT&CK Mobile techniques the Android agent maps to, each attached to its MITRE tactic
 * so the ATT&CK matrix can place it, so its payloads can be tagged. The full mobile-attack matrix
 * normally comes from the MITRE connector; here we only add the handful we use. Gated by
 * ANDROID_AGENT: when the flag is off, {@link #doProcess} returns false so the pack is not
 * registered and runs again at the next boot — it seeds the first time the flag is on.
 */
@Component
@Slf4j
public class V20261202_Mobile_attack_patterns extends DataPack {

  private static final String MITRE = "mitre-attack";

  private record Tactic(String name, String externalId, long order) {}

  // MITRE tactics the techniques below belong to (some are absent from the base seed).
  private static final Map<String, Tactic> TACTICS =
      Map.of(
          "discovery", new Tactic("Discovery", "TA0007", 7),
          "collection", new Tactic("Collection", "TA0009", 9),
          "defense-evasion", new Tactic("Defense Evasion", "TA0005", 5));

  private record Seed(String externalId, String name, String tactic, String description) {}

  private static final List<Seed> MOBILE_PATTERNS =
      List.of(
          new Seed(
              "T1418",
              "Software Discovery",
              "discovery",
              "Enumerate the applications installed on a device."),
          new Seed(
              "T1422",
              "System Network Configuration Discovery",
              "discovery",
              "Obtain network configuration (interfaces, addresses) of a device."),
          new Seed(
              "T1426",
              "System Information Discovery",
              "discovery",
              "Collect device, OS and identifier information."),
          new Seed(
              "T1633",
              "Virtualization/Sandbox Evasion",
              "defense-evasion",
              "Detect an analysis environment (emulator, rooted or debuggable device) before acting."),
          new Seed(
              "T1417",
              "Input Capture",
              "collection",
              "Capture user input, e.g. through an accessibility service, to obtain credentials."),
          new Seed(
              "T1517",
              "Access Notifications",
              "collection",
              "Collect data from notifications through an enabled notification listener."),
          new Seed(
              "T1636",
              "Protected User Data",
              "collection",
              "Access protected user data such as contacts and SMS messages."));

  private final AttackPatternRepository attackPatternRepository;
  private final KillChainPhaseRepository killChainPhaseRepository;
  private final PreviewFeatureService previewFeatureService;

  public V20261202_Mobile_attack_patterns(
      DataPackService dataPackService,
      AttackPatternRepository attackPatternRepository,
      KillChainPhaseRepository killChainPhaseRepository,
      PreviewFeatureService previewFeatureService) {
    super(dataPackService);
    this.attackPatternRepository = attackPatternRepository;
    this.killChainPhaseRepository = killChainPhaseRepository;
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
    attackPattern.setKillChainPhases(List.of(ensureTactic(tenant, seed.tactic())));
    attackPattern.setTenant(tenant); // attack_patterns.tenant_id is NOT NULL
    attackPatternRepository.save(attackPattern);
    log.info("Seeded ATT&CK Mobile pattern {} for tenant {}", seed.externalId(), tenant.getId());
  }

  /** Find the MITRE tactic for this tenant, creating it when the base seed left it out. */
  private KillChainPhase ensureTactic(Tenant tenant, String shortName) {
    return killChainPhaseRepository
        .findByKillChainNameAndShortNameAndTenantId(MITRE, shortName, tenant.getId())
        .orElseGet(() -> createTactic(tenant, shortName));
  }

  private KillChainPhase createTactic(Tenant tenant, String shortName) {
    Tactic tactic = TACTICS.get(shortName);
    KillChainPhase phase = new KillChainPhase();
    phase.setStixId("x-mitre-tactic--" + UUID.nameUUIDFromBytes(("mitre-" + shortName).getBytes()));
    phase.setKillChainName(MITRE);
    phase.setShortName(shortName);
    phase.setName(tactic.name());
    phase.setExternalId(tactic.externalId());
    phase.setOrder(tactic.order());
    phase.setTenant(tenant);
    return killChainPhaseRepository.save(phase);
  }
}
