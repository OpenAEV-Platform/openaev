package io.openaev.utils.command;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Follows the POSIX quoting state of a template, from left to right. A command substitution opens a
 * fresh quoting context, restored when it closes.
 */
final class ShQuoteTracker {

  enum State {
    UNQUOTED,
    SINGLE,
    DOUBLE,
    COMMENT
  }

  /** An open command substitution: the state to restore and what closes it. */
  private static final class Substitution {
    private final State resume;
    private final char closer;
    private int parentheses;

    private Substitution(State resume, char closer) {
      this.resume = resume;
      this.closer = closer;
    }
  }

  private final String template;
  private final Deque<Substitution> substitutions = new ArrayDeque<>();
  private int position;
  private State state = State.UNQUOTED;

  /**
   * Whether the state read so far can be trusted. A {@code case} inside {@code $(...)} ends its
   * patterns with a {@code )} that this walk would take for the end of the substitution, so from
   * there the state is no longer known.
   */
  private boolean reliable = true;

  ShQuoteTracker(String template) {
    this.template = template;
  }

  State state() {
    return state;
  }

  int position() {
    return position;
  }

  boolean isReliable() {
    return reliable;
  }

  State advanceTo(int end) {
    while (position < end) {
      char c = template.charAt(position);
      switch (state) {
        case UNQUOTED -> {
          if (startsCaseInSubstitution()) {
            reliable = false;
          }
          if (c == '\\') {
            position++;
          } else if (c == '#' && startsWord(position) && !template.startsWith("#{", position)) {
            state = State.COMMENT;
          } else if (!openOrCloseSubstitution(c)) {
            toggle(c);
          }
        }
        case DOUBLE -> {
          if (c == '\\') {
            position++;
          } else if (!openOrCloseSubstitution(c)) {
            toggle(c);
          }
        }
        case SINGLE -> toggle(c);
        case COMMENT -> {
          if (c == '\n') {
            state = State.UNQUOTED;
          }
        }
      }
      position++;
    }
    return state;
  }

  private boolean startsCaseInSubstitution() {
    Substitution open = substitutions.peek();
    return open != null
        && open.closer == ')'
        && template.startsWith("case", position)
        && startsWord(position)
        && position + 4 < template.length()
        && " \t\r\n".indexOf(template.charAt(position + 4)) >= 0;
  }

  private boolean openOrCloseSubstitution(char c) {
    Substitution open = substitutions.peek();
    if (state == State.UNQUOTED && open != null && c == open.closer && open.parentheses == 0) {
      state = substitutions.pop().resume;
      return true;
    }
    if (c == '$' && template.startsWith("(", position + 1)) {
      substitutions.push(new Substitution(state, ')'));
      state = State.UNQUOTED;
      position++;
      return true;
    }
    if (c == '`') {
      substitutions.push(new Substitution(state, '`'));
      state = State.UNQUOTED;
      return true;
    }
    if (state == State.UNQUOTED && open != null && open.closer == ')') {
      if (c == '(') {
        open.parentheses++;
      } else if (c == ')') {
        open.parentheses--;
      }
    }
    return false;
  }

  private void toggle(char c) {
    state =
        switch (state) {
          case UNQUOTED -> c == '\'' ? State.SINGLE : c == '"' ? State.DOUBLE : state;
          case SINGLE -> c == '\'' ? State.UNQUOTED : state;
          case DOUBLE -> c == '"' ? State.UNQUOTED : state;
          case COMMENT -> state;
        };
  }

  void skipTo(int end) {
    position = Math.max(position, end);
  }

  /** Whether an apostrophe at or after {@code from} ends the single-quoted string being read. */
  boolean closesSingleQuoteFrom(int from) {
    return template.indexOf('\'', from) >= 0;
  }

  private boolean startsWord(int index) {
    return index == 0
        || (" \t\n;&|()<>".indexOf(template.charAt(index - 1)) >= 0 && !isEscaped(index - 1));
  }

  /** A backslash escapes the character after it, unless that backslash is itself escaped. */
  private boolean isEscaped(int index) {
    int backslashes = 0;
    for (int i = index - 1; i >= 0 && template.charAt(i) == '\\'; i--) {
      backslashes++;
    }
    return backslashes % 2 == 1;
  }
}
