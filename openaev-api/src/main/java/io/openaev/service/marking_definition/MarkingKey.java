package io.openaev.service.marking_definition;

import static io.openaev.service.marking_definition.MarkingDefinitionNormalizer.normalize;

/** What tells two markings of a tenant apart: their type and definition, normalized. */
public record MarkingKey(String type, String definition) {

  public static MarkingKey of(String type, String definition) {
    return new MarkingKey(normalize(type), normalize(definition));
  }
}
