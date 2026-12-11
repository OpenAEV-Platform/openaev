package io.openaev.service.marking_definition;

import io.openaev.rest.exception.BadRequestException;
import io.openaev.utils.CsvImportUtils;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Reads the CSV of an imported marking file into {@link MarkingRow}s. Does no business validation
 * of a row: a bad row is the business of the import, only a file that cannot be read as a whole is
 * refused here, with a fixed message.
 */
public final class MarkingCsvParser {

  static final int MAX_ROWS = 1000;

  public static final String COLUMN_TYPE = "type";
  public static final String COLUMN_DEFINITION = "definition";
  public static final String COLUMN_COLOR = "color";
  public static final String COLUMN_ORDER = "order";

  private MarkingCsvParser() {}

  public static List<MarkingRow> parse(InputStream content) {
    List<String[]> lines = CsvImportUtils.readLines(content);
    if (lines.isEmpty()) {
      throw new BadRequestException("The file is empty");
    }
    Map<String, Integer> columns = indexColumns(lines.getFirst());
    if (lines.size() == 1) {
      throw new BadRequestException("The file has a header but no row to import");
    }
    if (lines.size() - 1 > MAX_ROWS) {
      throw new BadRequestException("The file has too many rows");
    }
    List<MarkingRow> rows = new ArrayList<>();
    for (String[] line : lines.subList(1, lines.size())) {
      rows.add(
          new MarkingRow(
              rows.size() + 1,
              textCell(line, columns.get(COLUMN_TYPE)),
              textCell(line, columns.get(COLUMN_DEFINITION)),
              cell(line, columns.get(COLUMN_COLOR)),
              cell(line, columns.get(COLUMN_ORDER))));
    }
    return rows;
  }

  private static Map<String, Integer> indexColumns(String[] header) {
    Map<String, Integer> columns = new HashMap<>();
    for (int index = 0; index < header.length; index++) {
      columns.putIfAbsent(header[index].trim().toLowerCase(Locale.ROOT), index);
    }
    for (String required : List.of(COLUMN_TYPE, COLUMN_DEFINITION, COLUMN_COLOR, COLUMN_ORDER)) {
      if (!columns.containsKey(required)) {
        throw new BadRequestException(
            "A required column is missing: the file must have the columns type, definition, color"
                + " and order");
      }
    }
    return columns;
  }

  // A cell the row is too short to hold reads as empty.
  private static String cell(String[] line, int index) {
    return rawCell(line, index).trim();
  }

  // The free-text columns are exported neutralised, the color and the order are digits and hex.
  private static String textCell(String[] line, int index) {
    return CsvImportUtils.textCell(rawCell(line, index));
  }

  private static String rawCell(String[] line, int index) {
    return index < line.length ? line[index] : "";
  }
}
