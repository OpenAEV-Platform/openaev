package io.openaev.utils;

import static com.opencsv.ICSVWriter.DEFAULT_QUOTE_CHARACTER;
import static com.opencsv.ICSVWriter.DEFAULT_SEPARATOR;

import com.opencsv.CSVWriterBuilder;
import com.opencsv.ICSVWriter;
import com.opencsv.bean.StatefulBeanToCsvBuilder;
import com.opencsv.exceptions.CsvException;
import io.openaev.service.utils.CustomColumnPositionStrategy;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.stream.Stream;

public final class CsvExportUtils {

  private CsvExportUtils() {}

  /** Writes the rows as a UTF-8 CSV attachment named after the prefix and the current date. */
  public static <T> void write(
      HttpServletResponse response, String filenamePrefix, List<T> rows, Class<T> rowClass) {
    write(response, filenamePrefix, rows, rowClass, List.of());
  }

  /**
   * Same as {@link #write(HttpServletResponse, String, List, Class)}, without the columns of the
   * given fields of the row class.
   */
  public static <T> void write(
      HttpServletResponse response,
      String filenamePrefix,
      List<T> rows,
      Class<T> rowClass,
      List<String> ignoredFields) {
    String date = DateTimeFormatter.ofPattern("yyyyMMddHHmm").format(LocalDateTime.now());
    startAttachment(response, filenamePrefix + date + ".csv");

    CustomColumnPositionStrategy<T> columns = new CustomColumnPositionStrategy<>();
    columns.setType(rowClass);
    try {
      StatefulBeanToCsvBuilder<T> builder =
          new StatefulBeanToCsvBuilder<T>(response.getWriter())
              .withQuotechar(DEFAULT_QUOTE_CHARACTER)
              .withSeparator(DEFAULT_SEPARATOR)
              .withMappingStrategy(columns);
      for (String field : ignoredFields) {
        builder.withIgnoreField(rowClass, rowClass.getDeclaredField(field));
      }
      builder.build().write(rows);
    } catch (IOException | CsvException | NoSuchFieldException e) {
      throw new RuntimeException("Error during export CSV", e);
    }
  }

  /**
   * Writes a header line and the rows, as they come, as a UTF-8 CSV attachment with exactly this
   * file name. Every cell is quoted, so line breaks inside a cell keep the row whole.
   */
  public static void writeLines(
      HttpServletResponse response, String fileName, String[] header, Stream<String[]> rows) {
    startAttachment(response, fileName);
    try {
      ICSVWriter writer =
          new CSVWriterBuilder(response.getWriter())
              .withQuoteChar(DEFAULT_QUOTE_CHARACTER)
              .withSeparator(DEFAULT_SEPARATOR)
              .build();
      writer.writeNext(header);
      rows.forEach(writer::writeNext);
      writer.flush();
    } catch (IOException e) {
      throw new RuntimeException("Error during export CSV", e);
    }
  }

  /**
   * A text cell a spreadsheet would run as a formula, made inert with a leading quote. Commands and
   * outputs come from the targets, so their first character is not trusted.
   */
  public static String neutralizeFormula(String value) {
    if (value == null || value.isEmpty()) {
      return value;
    }
    char first = value.charAt(0);
    boolean formula =
        first == '='
            || first == '+'
            || first == '-'
            || first == '@'
            || first == '\t'
            || first == '\r';
    return formula ? "'" + value : value;
  }

  private static void startAttachment(HttpServletResponse response, String fileName) {
    response.setContentType("text/csv");
    // Before getWriter(): the default ISO-8859-1 garbles accents and turns other scripts into '?'
    response.setCharacterEncoding(StandardCharsets.UTF_8.name());
    response.setHeader("Content-Disposition", "attachment; filename=" + fileName);
    response.setStatus(HttpServletResponse.SC_OK);
  }
}
