package io.openaev.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.rest.injector.form.InjectorCreateInput;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayName("Fingerprint of what an injector registration brings to the contract sync")
class InjectorRegistrationFingerprintTest {

  private final ObjectMapper mapper = new ObjectMapper();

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

  private String fingerprint(ObjectNode registration) throws Exception {
    InjectorCreateInput input =
        mapper.readValue(mapper.writeValueAsString(registration), InjectorCreateInput.class);
    String author =
        registration.hasNonNull("injector_author")
            ? registration.get("injector_author").asText()
            : registration.get("injector_name").asText();
    return InjectorRegistrationFingerprint.compute(mapper, input, author);
  }

  @Nested
  @DisplayName("Stays the same")
  class StaysTheSame {

    @Test
    @DisplayName("Given the same registration read many times, should give one fingerprint")
    void given_sameRegistrationReadManyTimes_should_giveOneFingerprint() {
      // -- ARRANGE --
      ObjectNode registration = registration();

      // -- ACT --
      Set<String> fingerprints = new HashSet<>();
      IntStream.range(0, 50)
          .forEach(
              i -> {
                try {
                  fingerprints.add(fingerprint(registration));
                } catch (Exception e) {
                  throw new IllegalStateException(e);
                }
              });

      // -- ASSERT --
      assertThat(fingerprints).hasSize(1);
    }

    @Test
    @DisplayName("Given the contracts in another order, should give the same fingerprint")
    void given_contractsInAnotherOrder_should_giveTheSameFingerprint() throws Exception {
      // -- ARRANGE --
      ObjectNode reversed = registration();
      ArrayNode contracts = reversed.putArray("injector_contracts");
      contracts.add(contract("contract-2", "Second"));
      contracts.add(contract("contract-1", "First"));

      // -- ACT & ASSERT --
      assertThat(fingerprint(reversed)).isEqualTo(fingerprint(registration()));
    }

    @Test
    @DisplayName(
        "Given the domains and attack patterns in another order, should give the same fingerprint")
    void given_domainsAndAttackPatternsInAnotherOrder_should_giveTheSameFingerprint()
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
      assertThat(fingerprint(reordered)).isEqualTo(fingerprint(registration()));
    }

    @Test
    @DisplayName("Given a change the sync does not read, should give the same fingerprint")
    void given_changeTheSyncDoesNotRead_should_giveTheSameFingerprint() throws Exception {
      // -- ARRANGE --
      ObjectNode changed = registration();
      changed.put("injector_author", "Bench injector");
      changed.put("injector_category", "another category");
      changed.put("injector_commit", "abc123");

      // -- ACT & ASSERT --
      assertThat(fingerprint(changed)).isEqualTo(fingerprint(registration()));
    }
  }

  @Nested
  @DisplayName("Changes")
  class Changes {

    @Test
    @DisplayName("Given an emptied label, should change the fingerprint")
    void given_emptiedLabel_should_changeTheFingerprint() throws Exception {
      // -- ARRANGE --
      ObjectNode withEmptyLabel = registration();
      ((ObjectNode) withEmptyLabel.get("injector_contracts").get(0).get("contract_labels"))
          .put("fr", "");

      // -- ACT & ASSERT --
      assertThat(fingerprint(withEmptyLabel)).isNotEqualTo(fingerprint(registration()));
    }

    @Test
    @DisplayName("Given a changed contract field, should change the fingerprint")
    void given_changedContractField_should_changeTheFingerprint() throws Exception {
      // -- ARRANGE --
      ObjectNode changed = registration();
      ((ObjectNode) changed.get("injector_contracts").get(1))
          .putObject("contract_labels")
          .put("en", "Renamed");

      // -- ACT & ASSERT --
      assertThat(fingerprint(changed)).isNotEqualTo(fingerprint(registration()));
    }

    @Test
    @DisplayName("Given a removed domain, should change the fingerprint")
    void given_removedDomain_should_changeTheFingerprint() throws Exception {
      // -- ARRANGE --
      ObjectNode changed = registration();
      ((ArrayNode) changed.get("injector_contracts").get(0).get("contract_domains")).remove(0);

      // -- ACT & ASSERT --
      assertThat(fingerprint(changed)).isNotEqualTo(fingerprint(registration()));
    }

    @Test
    @DisplayName("Given another author, should change the fingerprint")
    void given_anotherAuthor_should_changeTheFingerprint() throws Exception {
      // -- ARRANGE --
      ObjectNode changed = registration();
      changed.put("injector_author", "Another publisher");

      // -- ACT & ASSERT --
      assertThat(fingerprint(changed)).isNotEqualTo(fingerprint(registration()));
    }

    @Test
    @DisplayName("Given payloads turned on, should change the fingerprint")
    void given_payloadsTurnedOn_should_changeTheFingerprint() throws Exception {
      // -- ARRANGE --
      ObjectNode changed = registration();
      changed.put("injector_payloads", true);

      // -- ACT & ASSERT --
      assertThat(fingerprint(changed)).isNotEqualTo(fingerprint(registration()));
    }
  }
}
