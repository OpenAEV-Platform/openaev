package io.openaev.rest.kill_chain_phase;

import static io.openaev.rest.kill_chain_phase.KillChainPhaseUtils.MITRE_ATLAS_KILL_CHAIN_NAME;
import static io.openaev.rest.kill_chain_phase.KillChainPhaseUtils.MITRE_ATTACK_KILL_CHAIN_NAME;
import static io.openaev.rest.kill_chain_phase.KillChainPhaseUtils.orderFor;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class KillChainPhaseUtilsTest {

  private static final List<String> ATTACK_MATRIX =
      List.of(
          "reconnaissance",
          "resource-development",
          "initial-access",
          "execution",
          "persistence",
          "privilege-escalation",
          "stealth",
          "defense-impairment",
          "credential-access",
          "discovery",
          "lateral-movement",
          "collection",
          "command-and-control",
          "exfiltration",
          "impact");

  @Test
  @DisplayName("The 15 ATT&CK tactics follow the matrix")
  void given_attack_tactics_should_follow_the_matrix() {
    for (int position = 0; position < ATTACK_MATRIX.size(); position++) {
      String shortName = ATTACK_MATRIX.get(position);
      assertEquals(position, orderFor(MITRE_ATTACK_KILL_CHAIN_NAME, shortName), shortName);
    }
  }

  @Test
  @DisplayName("Defense Evasion takes the position of Stealth, its new name")
  void given_former_defense_evasion_should_take_the_position_of_stealth() {
    assertEquals(
        orderFor(MITRE_ATTACK_KILL_CHAIN_NAME, "stealth"),
        orderFor(MITRE_ATTACK_KILL_CHAIN_NAME, "defense-evasion"));
  }

  @Test
  @DisplayName("An unknown tactic goes after the known ones")
  void given_unknown_tactic_should_go_last() {
    assertEquals(
        orderFor(MITRE_ATTACK_KILL_CHAIN_NAME, "impact") + 1,
        orderFor(MITRE_ATTACK_KILL_CHAIN_NAME, "not-in-the-matrix"));
    assertEquals(
        orderFor(MITRE_ATLAS_KILL_CHAIN_NAME, "impact") + 1,
        orderFor(MITRE_ATLAS_KILL_CHAIN_NAME, "not-in-the-matrix"));
  }
}
