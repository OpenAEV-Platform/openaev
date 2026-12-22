package io.openaev.utils.command;

import java.util.ArrayList;
import java.util.List;

/**
 * Finds the single-quoted strings of a PowerShell template, as the PowerShell parser reads it. Only
 * a string in code counts: an apostrophe inside a double-quoted string, a comment or a here-string
 * body opens nothing, and one after a backtick is plain text. The {@code $(...)} subexpression of a
 * double-quoted string is code again, restored to the string when it closes. A doubled quote inside
 * a string is one literal quote, not its end.
 */
final class PwshQuoteTracker {

  /**
   * The characters PowerShell reads as a single-quote delimiter, whichever one opened the string
   * (PowerShell language specification, section 2.3.5.2).
   */
  static final String SINGLE_QUOTES = "'\u2018\u2019\u201A\u201B";

  /** The characters PowerShell reads as a double-quote delimiter (same section). */
  private static final String DOUBLE_QUOTES = "\"\u201C\u201D\u201E";

  /** A single-quoted string that closes: the indexes of its opening and closing quote. */
  record Range(int start, int end) {}

  private static final String WORD_BOUNDARIES = " \t\r\n;|&(){},";

  private final String template;
  private final List<Range> strings = new ArrayList<>();
  private int position;

  PwshQuoteTracker(String template) {
    this.template = template;
  }

  /**
   * The strings the template opens and closes, in order; one never closed is left out. Reads the
   * template once: call it once per tracker.
   */
  List<Range> singleQuotedStrings() {
    readCode(false);
    return List.copyOf(strings);
  }

  /** Reads code up to the end of the template, or to the parenthesis closing a subexpression. */
  private void readCode(boolean subexpression) {
    int depth = 0;
    while (position < template.length()) {
      char c = template.charAt(position);
      if (c == '`') {
        position += 2;
      } else if (isSingleQuote(c)) {
        readSingleQuoted();
      } else if (isDoubleQuote(c)) {
        position++;
        readDoubleQuoted();
      } else if (template.startsWith("<#", position)) {
        skipPast("#>");
      } else if (startsLineComment(c)) {
        skipToLineBreak();
      } else if (isHereStringStart(c)) {
        skipHereString();
      } else if (subexpression && c == ')' && depth == 0) {
        position++;
        return;
      } else {
        if (subexpression && c == '(') {
          depth++;
        } else if (subexpression && c == ')') {
          depth--;
        }
        position++;
      }
    }
  }

  private void readSingleQuoted() {
    int start = position;
    position++;
    while (position < template.length()) {
      if (isSingleQuote(template.charAt(position))) {
        if (position + 1 < template.length() && isSingleQuote(template.charAt(position + 1))) {
          position += 2;
        } else {
          strings.add(new Range(start, position));
          position++;
          return;
        }
      } else {
        position++;
      }
    }
  }

  private void readDoubleQuoted() {
    while (position < template.length()) {
      char c = template.charAt(position);
      if (c == '`') {
        position += 2;
      } else if (isDoubleQuote(c)) {
        boolean doubled =
            position + 1 < template.length() && isDoubleQuote(template.charAt(position + 1));
        position += doubled ? 2 : 1;
        if (!doubled) {
          return;
        }
      } else if (c == '$' && template.startsWith("(", position + 1)) {
        position += 2;
        readCode(true);
      } else {
        position++;
      }
    }
  }

  private boolean startsLineComment(char c) {
    boolean startsWord =
        position == 0 || WORD_BOUNDARIES.indexOf(template.charAt(position - 1)) >= 0;
    return c == '#' && startsWord && !template.startsWith("#{", position);
  }

  private void skipToLineBreak() {
    while (position < template.length() && !isLineBreak(template.charAt(position))) {
      position++;
    }
  }

  private void skipPast(String end) {
    int found = template.indexOf(end, position + 2);
    position = found < 0 ? template.length() : found + end.length();
  }

  /** A here-string opens with {@code @'} or {@code @"} and nothing else on its line. */
  private boolean isHereStringStart(char c) {
    if (c != '@' || position + 1 >= template.length()) {
      return false;
    }
    char quote = template.charAt(position + 1);
    if (quote != '\'' && quote != '"') {
      return false;
    }
    int lineEnd = lineBreakFrom(position + 2);
    return lineEnd >= 0 && template.substring(position + 2, lineEnd).isBlank();
  }

  /** The body runs to a line that starts with the closing quote and {@code @}. */
  private void skipHereString() {
    char quote = template.charAt(position + 1);
    int closing = template.indexOf("\n" + quote + "@", lineBreakFrom(position + 2));
    position = closing < 0 ? template.length() : closing + 3;
  }

  private int lineBreakFrom(int from) {
    for (int i = from; i < template.length(); i++) {
      if (isLineBreak(template.charAt(i))) {
        return i;
      }
    }
    return -1;
  }

  private static boolean isSingleQuote(char c) {
    return SINGLE_QUOTES.indexOf(c) >= 0;
  }

  private static boolean isDoubleQuote(char c) {
    return DOUBLE_QUOTES.indexOf(c) >= 0;
  }

  private static boolean isLineBreak(char c) {
    return c == '\n' || c == '\r';
  }
}
