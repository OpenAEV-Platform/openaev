package io.openaev.utils;

import java.util.Set;

/**
 * Protects a CSV opened in a spreadsheet: a cell starting with one of {@link #FORMULA_STARTS} is
 * run as a formula. An export puts a {@code '} in front of such a value, an import takes it back
 * off.
 *
 * <p>{@link #neutralise} gives a value that already starts with quotes in front of a formula start
 * ({@code '=X}) one more, so that taking one off gives the stored value back: its round trip is
 * lossless. {@link #neutraliseCell} reads the first character only and writes such a value as it
 * is, so an import gives it back with one quote less. The line feed is a formula start too: the CSV
 * reader gives back a carriage return inside a quoted cell as one.
 */
public final class CsvInjectionUtils {

  private static final Set<Character> FORMULA_STARTS = Set.of('=', '+', '-', '@', '\t', '\r', '\n');

  private CsvInjectionUtils() {}

  public static String neutralise(String value) {
    return startsFormulaAfterQuotes(value) ? "'" + value : value;
  }

  /**
   * The cell as a CSV export writes it: a {@code '} in front when its first character starts a
   * formula. A spreadsheet reads a cell starting with a quote as text, so a value its row already
   * {@linkplain #neutralise neutralised} is written as it is.
   */
  public static String neutraliseCell(String cell) {
    return cell != null && !cell.isEmpty() && FORMULA_STARTS.contains(cell.charAt(0))
        ? "'" + cell
        : cell;
  }

  public static String undoNeutralisation(String value) {
    return value != null && value.startsWith("'") && startsFormulaAfterQuotes(value)
        ? value.substring(1)
        : value;
  }

  private static boolean startsFormulaAfterQuotes(String value) {
    if (value == null) {
      return false;
    }
    int index = 0;
    while (index < value.length() && value.charAt(index) == '\'') {
      index++;
    }
    return index < value.length() && FORMULA_STARTS.contains(value.charAt(index));
  }
}
