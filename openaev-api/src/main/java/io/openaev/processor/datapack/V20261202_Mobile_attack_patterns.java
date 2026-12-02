package io.openaev.processor.datapack;

import io.openaev.context.TxCtx;
import io.openaev.database.model.AttackPattern;
import io.openaev.database.model.KillChainPhase;
import io.openaev.database.model.Tenant;
import io.openaev.rest.attack_pattern.form.AttackPatternCreateInput;
import io.openaev.rest.attack_pattern.service.AttackPatternService;
import io.openaev.rest.attack_pattern.service.AttackPatternUpsertService;
import io.openaev.rest.kill_chain_phase.service.KillChainPhaseService;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.DataPackService;
import io.openaev.service.PreviewFeatureService;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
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

  private final AttackPatternService attackPatternService;
  private final AttackPatternUpsertService attackPatternUpsertService;
  private final KillChainPhaseService killChainPhaseService;
  private final PreviewFeatureService previewFeatureService;

  public V20261202_Mobile_attack_patterns(
      DataPackService dataPackService,
      AttackPatternService attackPatternService,
      AttackPatternUpsertService attackPatternUpsertService,
      KillChainPhaseService killChainPhaseService,
      PreviewFeatureService previewFeatureService) {
    super(dataPackService);
    this.attackPatternService = attackPatternService;
    this.attackPatternUpsertService = attackPatternUpsertService;
    this.killChainPhaseService = killChainPhaseService;
    this.previewFeatureService = previewFeatureService;
  }

  @Override
  protected boolean doProcess(Tenant tenant) {
    if (!previewFeatureService.isFeatureEnabled(PreviewFeature.ANDROID_AGENT)) {
      // Not registered, so the pack retries at the next boot once the flag is enabled.
      return false;
    }
    try {
      createMissing(tenant);
      return true;
    } catch (Exception e) {
      log.error("Failed to seed mobile ATT&CK patterns for tenant {}", tenant.getId(), e);
      return false;
    }
  }

  /**
   * Creates the patterns this tenant lacks. An existing one, e.g. imported by the MITRE connector,
   * is left as it is: the upsert would overwrite it with the short description seeded here.
   */
  private void createMissing(Tenant tenant) {
    // The datapack transaction is scoped to this tenant, so the lookup is tenant-local: each tenant
    // gets its own copy, idempotently.
    Set<String> existing =
        attackPatternService
            .getAttackPatternsByExternalIds(
                MOBILE_PATTERNS.stream().map(Seed::externalId).collect(Collectors.toSet()))
            .stream()
            .map(AttackPattern::getExternalId)
            .collect(Collectors.toSet());
    List<AttackPatternCreateInput> missing =
        MOBILE_PATTERNS.stream()
            .filter(seed -> !existing.contains(seed.externalId()))
            .map(seed -> toInput(tenant, seed))
            .toList();
    if (!missing.isEmpty()) {
      attackPatternUpsertService.upsert(TxCtx.forTenant(tenant.getId()), missing, false);
      log.info("Seeded {} ATT&CK Mobile patterns for tenant {}", missing.size(), tenant.getId());
    }
  }

  private AttackPatternCreateInput toInput(Tenant tenant, Seed seed) {
    AttackPatternCreateInput input = new AttackPatternCreateInput();
    input.setStixId(
        "attack-pattern--" + UUID.nameUUIDFromBytes(("mobile-" + seed.externalId()).getBytes()));
    input.setName(seed.name());
    input.setDescription(seed.description());
    input.setExternalId(seed.externalId());
    input.setPlatforms(new String[] {"Android"});
    input.setKillChainPhasesIds(List.of(ensureTactic(tenant, seed.tactic()).getId()));
    return input;
  }

  /** Find the MITRE tactic for this tenant by its external id, creating it when missing. */
  private KillChainPhase ensureTactic(Tenant tenant, String shortName) {
    return killChainPhaseService.resolveOrCreateForImport(
        tenant.getId(), newTactic(tenant, shortName));
  }

  private KillChainPhase newTactic(Tenant tenant, String shortName) {
    Tactic tactic = TACTICS.get(shortName);
    KillChainPhase phase = new KillChainPhase();
    phase.setStixId("x-mitre-tactic--" + UUID.nameUUIDFromBytes(("mitre-" + shortName).getBytes()));
    phase.setKillChainName(MITRE);
    phase.setShortName(shortName);
    phase.setName(tactic.name());
    phase.setExternalId(tactic.externalId());
    phase.setOrder(tactic.order());
    phase.setTenant(tenant);
    return phase;
  }
}
