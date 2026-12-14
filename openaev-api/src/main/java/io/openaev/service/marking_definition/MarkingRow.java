package io.openaev.service.marking_definition;

import java.util.regex.Pattern;

/**
 * One data row of an imported marking file, as text. The boundary between how the file is read and
 * the validation of a row, so the validation does not depend on the file format.
 *
 * @param position 1-based position of the data row, the first row under the header being 1
 */
public record MarkingRow(int position, String type, String definition, String color, String order) {

  private static final Pattern DIGITS = Pattern.compile("[0-9]+");

  public MarkingKey key() {
    return MarkingKey.of(type, definition);
  }

  /** The order as a number: digits only, and one an int can hold; {@code null} otherwise. */
  public Integer parsedOrder() {
    if (!DIGITS.matcher(order).matches()) {
      return null;
    }
    try {
      return Integer.parseInt(order);
    } catch (NumberFormatException e) {
      return null;
    }
  }
}
