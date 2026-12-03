package io.openaev.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.rest.document.DocumentService;
import io.openaev.rest.injector.form.InjectorCreateInput;
import io.openaev.service.hash.CanonicalContent;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("Fingerprint of what an injector registration brings to the contract sync")
class InjectorRegistrationFingerprintTest {

  private static final String VERSION = "3.261202.0";

  @Mock private DocumentService documentService;
  private final ObjectMapper mapper = new ObjectMapper();
  private CanonicalContent canonicalContent;

  @BeforeEach
  void setUp() {
    canonicalContent = new CanonicalContent(documentService);
  }

  private ObjectNode registration() {
    ObjectNode registration = mapper.createObjectNode();
    registration.put("injector_id", "injector-1");
    registration.put("injector_name", "Bench injector");
    registration.put("injector_type", "bench_type");
    registration.put("injector_payloads", false);
    ArrayNode contracts = registration.putArray("injector_contracts");
    contracts.add(contract("contract-1", "First"));
    contracts.add(contract("contract-2", "Second"));
    return registration;
  }

  private ObjectNode contract(String id, String label) {
    ObjectNode contract = mapper.createObjectNode();
    contract.put("contract_id", id);
    contract.putObject("contract_labels").put("en", label);
    contract.putArray("contract_attack_patterns_external_ids").add("T1059").add("T1082");
    contract.put("contract_content", "{\"fields\":[]}");
    ArrayNode domains = contract.putArray("contract_domains");
    for (String name : new String[] {"Endpoint", "Network", "Cloud", "Web App", "Email"}) {
      domains
          .addObject()
          .put("domain_id", name.toLowerCase())
          .put("domain_name", name)
          .put("domain_color", "#123456");
    }
    return contract;
  }

  private String fingerprint(ObjectNode registration, String version) throws Exception {
    InjectorCreateInput input =
        mapper.readValue(mapper.writeValueAsString(registration), InjectorCreateInput.class);
    String author =
        registration.hasNonNull("injector_author")
            ? registration.get("injector_author").asText()
            : registration.get("injector_name").asText();
    return InjectorRegistrationFingerprint.compute(
        mapper, canonicalContent, input, author, version);
  }

  @Nested
  @DisplayName("Stays the same")
  class StaysTheSame {

    @Test
    @DisplayName("Given the same registration read many times, should give one fingerprint")
    void givenSameRegistrationReadManyTimes_shouldGiveOneFingerprint() {
      // -- ARRANGE --
      ObjectNode registration = registration();

      // -- ACT --
      Set<String> fingerprints = new HashSet<>();
      IntStream.range(0, 50)
          .forEach(
              i -> {
                try {
                  fingerprints.add(fingerprint(registration, VERSION));
                } catch (Exception e) {
                  throw new IllegalStateException(e);
                }
              });

      // -- ASSERT --
      assertThat(fingerprints).hasSize(1);
    }

    @Test
    @DisplayName("Given the contracts in another order, should give the same fingerprint")
    void givenContractsInAnotherOrder_shouldGiveTheSameFingerprint() throws Exception {
      // -- ARRANGE --
      ObjectNode reversed = registration();
      ArrayNode contracts = reversed.putArray("injector_contracts");
      contracts.add(contract("contract-2", "Second"));
      contracts.add(contract("contract-1", "First"));

      // -- ACT & ASSERT --
      assertThat(fingerprint(reversed, VERSION)).isEqualTo(fingerprint(registration(), VERSION));
    }

    @Test
    @DisplayName(
        "Given the domains and attack patterns in another order, should give the same fingerprint")
    void givenDomainsAndAttackPatternsInAnotherOrder_shouldGiveTheSameFingerprint()
        throws Exception {
      // -- ARRANGE --
      ObjectNode reordered = registration();
      ObjectNode contract = (ObjectNode) reordered.get("injector_contracts").get(0);
      contract.putArray("contract_attack_patterns_external_ids").add("T1082").add("T1059");
      ArrayNode domains = (ArrayNode) contract.get("contract_domains");
      ArrayNode reversedDomains = mapper.createArrayNode();
      for (int i = domains.size() - 1; i >= 0; i--) {
        reversedDomains.add(domains.get(i));
      }
      contract.set("contract_domains", reversedDomains);

      // -- ACT & ASSERT --
      assertThat(fingerprint(reordered, VERSION)).isEqualTo(fingerprint(registration(), VERSION));
    }

    @Test
    @DisplayName("Given a change the sync does not read, should give the same fingerprint")
    void givenChangeTheSyncDoesNotRead_shouldGiveTheSameFingerprint() throws Exception {
      // -- ARRANGE --
      ObjectNode changed = registration();
      changed.put("injector_author", "Bench injector");
      changed.put("injector_category", "another category");
      changed.put("injector_commit", "abc123");

      // -- ACT & ASSERT --
      assertThat(fingerprint(changed, VERSION)).isEqualTo(fingerprint(registration(), VERSION));
    }
  }

  @Nested
  @DisplayName("Changes")
  class Changes {

    @Test
    @DisplayName("Given a changed contract field, should change the fingerprint")
    void givenChangedContractField_shouldChangeTheFingerprint() throws Exception {
      // -- ARRANGE --
      ObjectNode changed = registration();
      ((ObjectNode) changed.get("injector_contracts").get(1))
          .putObject("contract_labels")
          .put("en", "Renamed");

      // -- ACT & ASSERT --
      assertThat(fingerprint(changed, VERSION)).isNotEqualTo(fingerprint(registration(), VERSION));
    }

    @Test
    @DisplayName("Given a removed domain, should change the fingerprint")
    void givenRemovedDomain_shouldChangeTheFingerprint() throws Exception {
      // -- ARRANGE --
      ObjectNode changed = registration();
      ((ArrayNode) changed.get("injector_contracts").get(0).get("contract_domains")).remove(0);

      // -- ACT & ASSERT --
      assertThat(fingerprint(changed, VERSION)).isNotEqualTo(fingerprint(registration(), VERSION));
    }

    @Test
    @DisplayName("Given another author, should change the fingerprint")
    void givenAnotherAuthor_shouldChangeTheFingerprint() throws Exception {
      // -- ARRANGE --
      ObjectNode changed = registration();
      changed.put("injector_author", "Another publisher");

      // -- ACT & ASSERT --
      assertThat(fingerprint(changed, VERSION)).isNotEqualTo(fingerprint(registration(), VERSION));
    }

    @Test
    @DisplayName("Given payloads turned on, should change the fingerprint")
    void givenPayloadsTurnedOn_shouldChangeTheFingerprint() throws Exception {
      // -- ARRANGE --
      ObjectNode changed = registration();
      changed.put("injector_payloads", true);

      // -- ACT & ASSERT --
      assertThat(fingerprint(changed, VERSION)).isNotEqualTo(fingerprint(registration(), VERSION));
    }

    @Test
    @DisplayName("Given another platform version, should change the fingerprint")
    void givenAnotherPlatformVersion_shouldChangeTheFingerprint() throws Exception {
      // -- ACT & ASSERT --
      assertThat(fingerprint(registration(), "3.261203.0"))
          .isNotEqualTo(fingerprint(registration(), VERSION));
    }
  }
}
