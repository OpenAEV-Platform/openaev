package io.openaev.utils;

import com.opencsv.CSVWriter;
import com.opencsv.bean.StatefulBeanToCsvBuilder;
import com.opencsv.exceptions.CsvException;
import io.openaev.service.utils.CustomColumnPositionStrategy;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;

public final class CsvExportUtils {

  /** The mark of an empty cell: a lone minus sign, written as it is, holds nothing to run. */
  public static final String EMPTY_CELL = "-";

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
    response.setContentType("text/csv");
    // Before getWriter(): the default ISO-8859-1 garbles accents and turns other scripts into '?'
    response.setCharacterEncoding(StandardCharsets.UTF_8.name());
    response.setHeader(
        "Content-Disposition", "attachment; filename=" + filenamePrefix + date + ".csv");
    response.setStatus(HttpServletResponse.SC_OK);

    CustomColumnPositionStrategy<T> columns = new CustomColumnPositionStrategy<>();
    columns.setType(rowClass);
    try {
      StatefulBeanToCsvBuilder<T> builder =
          new StatefulBeanToCsvBuilder<T>(new FormulaNeutralisingWriter(response.getWriter()))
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
   * The default separator, quote and line end of opencsv, with every cell of the file, the header
   * included, written through the formula rule.
   */
  private static final class FormulaNeutralisingWriter extends CSVWriter {

    private FormulaNeutralisingWriter(Writer writer) {
      super(writer);
    }

    @Override
    protected void writeNext(String[] nextLine, boolean applyQuotesToAll, Appendable appendable)
        throws IOException {
      super.writeNext(
          Arrays.stream(nextLine)
              .map(cell -> EMPTY_CELL.equals(cell) ? cell : CsvInjectionUtils.neutraliseCell(cell))
              .toArray(String[]::new),
          applyQuotesToAll,
          appendable);
    }
  }
}
