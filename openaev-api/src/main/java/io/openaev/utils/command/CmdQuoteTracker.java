package io.openaev.utils.command;

/**
 * Follows what a cmd template quotes, from left to right. cmd has no single-quoted string: the
 * apostrophe is plain text for it. What the template means by a pair of apostrophes is still worth
 * knowing, because {@code echo} prints the double quotes of a reference written between them.
 *
 * <p>Apostrophes pair only outside a double-quoted string and within one command: a line break, or
 * an {@code &} or {@code |} outside double quotes and not escaped by a caret, ends it. The binder
 * joins the lines of a payload with {@code &} before it reads the template, so an apostrophe never
 * pairs with one of another command. On reaching one, the tracker reads ahead to learn whether a
 * second one closes the pair; one that closes none stays plain. The caret is cmd's escape outside
 * double quotes. A double quote inside a pair opens a double-quoted string, after which the pair
 * resumes.
 */
final class CmdQuoteTracker {

  enum State {
    OUTSIDE,
    APOSTROPHES,
    DOUBLE
  }

  private final String template;
  private int position;
  private boolean doubleQuoted;

  /** Index of the apostrophe that closes the pair being read, or -1 outside any pair. */
  private int pairEnd = -1;

  CmdQuoteTracker(String template) {
    this.template = template;
  }

  int position() {
    return position;
  }

  State advanceTo(int end) {
    while (position < end) {
      char c = template.charAt(position);
      if (doubleQuoted) {
        doubleQuoted = c != '"';
      } else if (escapes(position)) {
        position++;
      } else if (c == '"') {
        doubleQuoted = true;
      } else if (c == '\'') {
        if (pairEnd < 0) {
          pairEnd = closingApostropheOf(position);
        } else if (position == pairEnd) {
          pairEnd = -1;
        }
      }
      position++;
    }
    return state();
  }

  void skipTo(int end) {
    position = Math.max(position, end);
  }

  private State state() {
    if (doubleQuoted) {
      return State.DOUBLE;
    }
    return pairEnd >= 0 ? State.APOSTROPHES : State.OUTSIDE;
  }

  private int closingApostropheOf(int opening) {
    boolean inDouble = false;
    for (int i = opening + 1; i < template.length(); i++) {
      char c = template.charAt(i);
      if (isLineBreak(c) || (!inDouble && (c == '&' || c == '|'))) {
        return -1;
      }
      if (inDouble) {
        inDouble = c != '"';
      } else if (escapes(i)) {
        i++;
      } else if (c == '"') {
        inDouble = true;
      } else if (c == '\'') {
        return i;
      }
    }
    return -1;
  }

  /** A caret escapes the next character, unless that one ends the line. */
  private boolean escapes(int index) {
    return template.charAt(index) == '^'
        && index + 1 < template.length()
        && !isLineBreak(template.charAt(index + 1));
  }

  private static boolean isLineBreak(char c) {
    return c == '\n' || c == '\r';
  }
}
