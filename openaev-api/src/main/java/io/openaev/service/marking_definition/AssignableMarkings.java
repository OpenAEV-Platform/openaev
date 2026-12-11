package io.openaev.service.marking_definition;

import static io.openaev.service.marking_definition.MarkingDefinitionNormalizer.normalize;

import java.util.Set;

/** The markings a caller may place on a row of a tenant, the ones a creation would add included. */
public final class AssignableMarkings {

  private final Clearance clearance;
  private final Set<String> existingTypes;
  private final boolean receivesNewMarkings;

  AssignableMarkings(Clearance clearance, Set<String> existingTypes, boolean receivesNewMarkings) {
    this.clearance = clearance;
    this.existingTypes = Set.copyOf(existingTypes);
    this.receivesNewMarkings = receivesNewMarkings;
  }

  public boolean covers(String type, int order) {
    String normalizedType = normalize(type);
    return clearance.allows(normalizedType, order)
        || (!existingTypes.contains(normalizedType) && receivesNewMarkings);
  }
}
