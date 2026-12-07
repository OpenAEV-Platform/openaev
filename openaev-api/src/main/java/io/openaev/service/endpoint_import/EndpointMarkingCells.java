package io.openaev.service.endpoint_import;

import static io.openaev.service.marking_definition.MarkingDefinitionNormalizer.normalize;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.api.marking_definition.dto.MarkingDefinitionImportExport;
import io.openaev.service.marking_definition.MarkingRow;
import io.openaev.utils.CsvInjectionUtils;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.apache.commons.lang3.StringUtils;

/**
 * Reads the marking cell of each row of an endpoint file as the rows of a marking import, so the
 * markings go through the same checks as a marking-definitions file.
 */
final class EndpointMarkingCells {

  private EndpointMarkingCells() {}

  /**
   * @param rows one marking per distinct type, definition, colour and order, in first-seen order;
   *     its position is the data row of the first endpoint carrying it
   * @param rowIndexesByEndpoint the indexes in {@code rows} of the markings of each endpoint, by
   *     the endpoint's data row; absent when the endpoint carries none
   * @param invalidEndpoints the data rows whose marking cell is not a list of markings
   */
  record ExtractedMarkings(
      List<MarkingRow> rows,
      Map<Integer, List<Integer>> rowIndexesByEndpoint,
      Set<Integer> invalidEndpoints) {}

  private record MarkingVersion(String type, String definition, String color, String order) {}

  /**
   * @param cells the marking cell of each data row, the first data row first; {@code null} when the
   *     row is too short to hold one
   */
  static ExtractedMarkings extract(List<String> cells, ObjectMapper mapper) {
    List<MarkingRow> rows = new ArrayList<>();
    Map<MarkingVersion, Integer> indexes = new LinkedHashMap<>();
    Map<Integer, List<Integer>> byEndpoint = new LinkedHashMap<>();
    Set<Integer> invalid = new HashSet<>();
    for (int i = 0; i < cells.size(); i++) {
      int position = i + 1;
      List<MarkingDefinitionImportExport> markings;
      try {
        markings = read(cells.get(i), mapper);
      } catch (JsonProcessingException | IllegalArgumentException e) {
        invalid.add(position);
        continue;
      }
      List<Integer> endpointIndexes = new ArrayList<>();
      for (MarkingDefinitionImportExport marking : markings) {
        MarkingRow row = toRow(position, marking);
        Integer index =
            indexes.computeIfAbsent(
                versionOf(row),
                version -> {
                  rows.add(row);
                  return rows.size() - 1;
                });
        if (!endpointIndexes.contains(index)) {
          endpointIndexes.add(index);
        }
      }
      if (!endpointIndexes.isEmpty()) {
        byEndpoint.put(position, endpointIndexes);
      }
    }
    return new ExtractedMarkings(List.copyOf(rows), byEndpoint, invalid);
  }

  private static List<MarkingDefinitionImportExport> read(String cell, ObjectMapper mapper)
      throws JsonProcessingException {
    if (StringUtils.isBlank(cell)) {
      return List.of();
    }
    List<MarkingDefinitionImportExport> markings =
        mapper.readValue(cell, new TypeReference<List<MarkingDefinitionImportExport>>() {});
    if (markings == null || markings.contains(null)) {
      throw new IllegalArgumentException("Not a list of markings");
    }
    return markings;
  }

  // As the marking-definitions file is read: free text exported neutralised, every cell trimmed.
  private static MarkingRow toRow(int position, MarkingDefinitionImportExport marking) {
    return new MarkingRow(
        position,
        text(marking.getType()),
        text(marking.getDefinition()),
        StringUtils.trimToEmpty(marking.getColor()),
        StringUtils.trimToEmpty(marking.getOrder()));
  }

  private static String text(String value) {
    return value == null ? "" : CsvInjectionUtils.undoNeutralisation(value).trim();
  }

  // Compared as the batch compares them: type and definition normalized, colour ignoring case.
  private static MarkingVersion versionOf(MarkingRow row) {
    return new MarkingVersion(
        normalize(row.type()),
        normalize(row.definition()),
        row.color().toLowerCase(Locale.ROOT),
        canonicalOrder(row.order()));
  }

  // The batch reads the order as a number: "02" and "2" are the same order.
  private static String canonicalOrder(String order) {
    return order.matches("\\d+") ? new BigInteger(order).toString() : order;
  }
}
