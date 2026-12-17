package io.openaev.rest.inject.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.VulnerabilityAffectedProduct;
import io.openaev.service.vulnerability.InstalledProductMatcher;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class TechnicalInjectTitleTest {

  private static InjectorContract contract(String label) {
    InjectorContract contract = new InjectorContract();
    contract.setLabels(label == null ? Map.of() : Map.of("en", label));
    return contract;
  }

  private static VulnerabilityAffectedProduct product(String vendor, String product) {
    return VulnerabilityAffectedProduct.builder().vendor(vendor).product(product).build();
  }

  @Test
  @DisplayName("A name is written between the identifier and the contract label")
  void title_withName() {
    assertEquals(
        "[CVE-2026-0001] Example flaw - Installed version check - Windows",
        InjectService.technicalInjectTitle(
            contract("Installed version check - Windows"), "CVE-2026-0001", "Example flaw"));
  }

  @Test
  @DisplayName("A vulnerability with no CISA name never prints null")
  void title_withoutName_neverNull() {
    String title =
        InjectService.technicalInjectTitle(
            contract("Installed version check - Windows"), "CVE-2026-0001", null);

    assertEquals("[CVE-2026-0001] Installed version check - Windows", title);
    assertFalse(title.contains("null"), title);
  }

  @Test
  @DisplayName("The affected products label stands in for a missing CISA name")
  void title_productsLabelFallback() {
    String label =
        InstalledProductMatcher.productsLabel(
            List.of(product("oracle", "jdk"), product("oracle", "jre"), product("oracle", "jdk")));

    assertEquals(
        "[CVE-2026-0001] oracle:jdk, oracle:jre - Installed version check - Windows",
        InjectService.technicalInjectTitle(
            contract("Installed version check - Windows"), "CVE-2026-0001", label));
  }

  @Test
  @DisplayName("Past two products the rest is counted, and no product gives an empty label")
  void productsLabel_boundedAndEmpty() {
    assertEquals(
        "a:b, c:d +2",
        InstalledProductMatcher.productsLabel(
            List.of(product("a", "b"), product("c", "d"), product("e", "f"), product("g", "h"))));
    assertEquals("", InstalledProductMatcher.productsLabel(List.of(product(null, "x"))));
    assertEquals("", InstalledProductMatcher.productsLabel(null));
  }

  @Test
  @DisplayName("A contract with no label map, a blank name or no identifier leaves no gap")
  void title_blankParts() {
    InjectorContract noLabels = new InjectorContract();
    noLabels.setLabels(null);
    assertEquals(
        "[T1059] Interpreter",
        InjectService.technicalInjectTitle(noLabels, "T1059", "Interpreter"));
    assertEquals(
        "[CVE-2026-0001] Installed version check - Windows",
        InjectService.technicalInjectTitle(
            contract("Installed version check - Windows"), "CVE-2026-0001", "  "));
    assertEquals(
        "Interpreter - Installed version check - Windows",
        InjectService.technicalInjectTitle(
            contract("Installed version check - Windows"), null, "Interpreter"));
    assertEquals(
        "Interpreter", InjectService.technicalInjectTitle(contract(" "), "  ", "Interpreter"));
  }

  @Test
  @DisplayName("A missing product, vendor or product name is left out of the label")
  void productsLabel_skipsIncompleteProducts() {
    assertEquals(
        "a:b",
        InstalledProductMatcher.productsLabel(
            Arrays.asList(null, product("a", "b"), product("", "c"), product("d", null))));
  }

  @Test
  @DisplayName("A missing contract label is left out rather than printed null")
  void title_withoutContractLabel() {
    assertEquals(
        "[T1059] Command and Scripting Interpreter",
        InjectService.technicalInjectTitle(
            contract(null), "T1059", "Command and Scripting Interpreter"));
  }
}
