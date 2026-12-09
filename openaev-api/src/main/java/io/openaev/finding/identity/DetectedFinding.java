package io.openaev.finding.identity;

import io.openaev.database.model.ContractOutputType;
import io.openaev.database.model.FindingObservation;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import lombok.Builder;

/**
 * One finding detected by an inject, whatever its source (injector, agent, phishing): the single
 * input of the finding writer.
 *
 * @param type the contract output type
 * @param value the cleartext value, as built by the output processor
 * @param field the contract output key, stored on the occurrence and not part of the identity
 * @param name the display name of the finding
 * @param location where it was detected
 * @param tagIds the tags to put on the finding
 * @param valueHash computed from the type, the value and the location: the one passed is ignored
 * @param observedAt when the source itself observed it (a passive lookup), null when the inject's
 *     run is the observation
 * @param observation active (the inject observed it) or passive (a third-party source reported it);
 *     active when null
 */
@Builder(toBuilder = true)
public record DetectedFinding(
    ContractOutputType type,
    String value,
    String field,
    String name,
    LocationIdentity location,
    Set<String> tagIds,
    String valueHash,
    Instant observedAt,
    FindingObservation observation) {

  public DetectedFinding {
    Objects.requireNonNull(type, "type");
    Objects.requireNonNull(value, "value");
    if (value.isBlank()) {
      throw new IllegalArgumentException("value must not be blank");
    }
    Objects.requireNonNull(location, "location");
    tagIds = tagIds == null ? Set.of() : Set.copyOf(tagIds);
    valueHash = FindingValueNormalizer.hash(type, value, location);
    observation = observation == null ? FindingObservation.ACTIVE : observation;
  }

  public DetectedFinding(
      ContractOutputType type,
      String value,
      String field,
      String name,
      LocationIdentity location,
      Set<String> tagIds) {
    this(type, value, field, name, location, tagIds, null, null, null);
  }

  @Override
  public String toString() {
    return "DetectedFinding[type="
        + type
        + ", field="
        + field
        + ", name="
        + name
        + ", location="
        + location
        + ", tagIds="
        + tagIds
        + ", observedAt="
        + observedAt
        + ", observation="
        + observation
        + "]";
  }
}
