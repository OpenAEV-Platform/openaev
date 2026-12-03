package io.openaev.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.rest.injector.form.InjectorCreateInput;
import io.openaev.rest.injector_contract.form.InjectorContractInput;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.apache.commons.codec.digest.DigestUtils;
import org.erdtman.jcs.JsonCanonicalizer;

/**
 * Fingerprint of what an external injector registration feeds into the contract sync: its
 * contracts, its payloads flag and its contract author, plus the platform version, whose sync may
 * map contracts differently after an upgrade. The order of the contracts, of each contract's
 * domains (a set, deserialized in no fixed order) and of its attack patterns does not change it.
 */
final class InjectorRegistrationFingerprint {

  private static final String CONTRACT_ID = "contract_id";
  private static final String CONTRACT_DOMAINS = "contract_domains";
  private static final String CONTRACT_ATTACK_PATTERNS = "contract_attack_patterns_external_ids";

  private InjectorRegistrationFingerprint() {}

  static String compute(
      ObjectMapper mapper, InjectorCreateInput input, String author, String version) {
    ObjectNode tree = mapper.createObjectNode();
    tree.put("version", version);
    tree.put("author", author);
    tree.put("payloads", Boolean.TRUE.equals(input.getPayloads()));
    ArrayNode contracts = tree.putArray("contracts");
    Optional.ofNullable(input.getContracts()).orElse(List.of()).stream()
        .map(contract -> contractTree(mapper, contract))
        .sorted(Comparator.comparing(contract -> contract.path(CONTRACT_ID).asText()))
        .forEach(contracts::add);
    return sha256(tree);
  }

  // Canonical JSON (RFC 8785) that keeps empty values: the sync writes them as they come, so an
  // emptied label must change the fingerprint.
  private static String sha256(ObjectNode tree) {
    try {
      String canonical = new JsonCanonicalizer(tree.toString()).getEncodedString();
      return DigestUtils.sha256Hex(canonical.getBytes(StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static ObjectNode contractTree(ObjectMapper mapper, InjectorContractInput contract) {
    ObjectNode tree = mapper.valueToTree(contract);
    sortArray(mapper, tree, CONTRACT_DOMAINS);
    sortArray(mapper, tree, CONTRACT_ATTACK_PATTERNS);
    return tree;
  }

  // The sync reads these arrays as sets: their order means nothing.
  private static void sortArray(ObjectMapper mapper, ObjectNode tree, String field) {
    if (tree.get(field) instanceof ArrayNode array) {
      List<JsonNode> sorted = new ArrayList<>();
      array.forEach(sorted::add);
      sorted.sort(Comparator.comparing(JsonNode::toString));
      tree.set(field, mapper.createArrayNode().addAll(sorted));
    }
  }
}
