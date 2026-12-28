package io.openaev.utils.command;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads a Windows {@code cmd} template the way {@code cmd} does, so that it can be sent as the
 * single line the implant runs and still mean what its lines say.
 *
 * <p>Two things get lost when lines are joined with {@code &}:
 *
 * <ul>
 *   <li>{@code if} and {@code for} own the rest of their line, so the lines written after them
 *       would become part of their body. A line holding one is therefore wrapped in parentheses.
 *   <li>a comment runs to the end of its line, so it would swallow the lines written after it. It
 *       is left out.
 * </ul>
 *
 * <p>The structure is only acted upon when the whole template is understood. Otherwise the lines
 * are joined as they are: a parenthesis in the wrong place would stop the whole command from
 * running.
 */
public final class CmdTemplate {

  /** Text of the template from {@code start} (inclusive) to {@code end} (exclusive). */
  record Span(int start, int end) {}

  /** The template uses a form this class does not read with certainty. */
  private static final class UnreadableTemplateException extends RuntimeException {
    UnreadableTemplateException() {
      super(null, null, false, false);
    }
  }

  private static final Pattern PLACEHOLDER = Pattern.compile("#\\{[^#{}]+}");
  private static final Pattern ELSE = Pattern.compile("\\belse\\b", Pattern.CASE_INSENSITIVE);
  private static final Set<String> COMPARISONS = Set.of("equ", "neq", "lss", "leq", "gtr", "geq");
  private static final Set<String> UNARY_CONDITIONS =
      Set.of("exist", "defined", "errorlevel", "cmdextversion");

  /** Characters {@code cmd} reads as a space between words. */
  private static final String BLANKS = " \t\r,;=";

  private final String text;
  private final boolean readable;
  private int position;

  private final List<Span> comparisonOperands = new ArrayList<>();
  private final List<Span> comments = new ArrayList<>();
  private final Set<Integer> blockStarts = new HashSet<>();
  private final Set<Integer> blockEnds = new HashSet<>();
  private final Set<Integer> groupStarts = new HashSet<>();
  private final Set<Integer> groupEnds = new HashSet<>();

  /** Parentheses that are plain text, but would close the group their line is wrapped in. */
  private final Set<Integer> parenthesesToEscape = new HashSet<>();

  CmdTemplate(String text) {
    this.text = text;
    boolean understood = true;
    try {
      readLines(false);
    } catch (UnreadableTemplateException e) {
      understood = false;
    }
    this.readable = understood;
  }

  /** Joins the lines of a template into the single line {@code cmd /C} runs. */
  public static String toSingleLine(String command) {
    return new CmdTemplate(command).join();
  }

  /**
   * The operands of the {@code if} comparisons, in order of appearance. An {@code exist} path, the
   * body of an {@code if} and the arguments of a command are not operands.
   */
  List<Span> comparisonOperands() {
    return comparisonOperands;
  }

  // -- JOINING --

  private String join() {
    StringBuilder joined = new StringBuilder();
    boolean previousOpensBlock = false;
    int start = 0;
    while (start <= text.length()) {
      int newline = text.indexOf('\n', start);
      int end = newline < 0 ? text.length() : newline;
      int first = firstKept(start, end);
      if (first < end) {
        int last = lastKept(start, end);
        if (!joined.isEmpty()) {
          joined.append(previousOpensBlock || closesBlock(first) ? " " : " & ");
        }
        appendLine(joined, first, last);
        previousOpensBlock = opensBlock(last);
      }
      start = end + 1;
    }
    if (joined.isEmpty()) {
      // Nothing but comments: one is kept, since the implant needs a command.
      joined.append(text.strip().split("\n")[0].strip());
    }
    return joined.isEmpty() ? "" : joined.append(' ').toString();
  }

  private void appendLine(StringBuilder joined, int first, int last) {
    for (int i = first; i <= last; i++) {
      if (!isKept(i)) {
        continue;
      }
      if (readable && groupStarts.contains(i)) {
        joined.append('(');
      }
      if (readable && parenthesesToEscape.contains(i)) {
        joined.append('^');
      }
      joined.append(text.charAt(i));
      if (readable && groupEnds.contains(i)) {
        joined.append(')');
      }
    }
  }

  private boolean opensBlock(int index) {
    return readable ? blockStarts.contains(index) : text.charAt(index) == '(';
  }

  private boolean closesBlock(int index) {
    return readable ? blockEnds.contains(index) : text.charAt(index) == ')';
  }

  private int firstKept(int start, int end) {
    int index = start;
    while (index < end && (Character.isWhitespace(text.charAt(index)) || !isKept(index))) {
      index++;
    }
    return index;
  }

  private int lastKept(int start, int end) {
    int index = end - 1;
    while (index > start && (Character.isWhitespace(text.charAt(index)) || !isKept(index))) {
      index--;
    }
    return index;
  }

  private boolean isKept(int index) {
    return !readable
        || comments.stream().noneMatch(span -> span.start() <= index && index < span.end());
  }

  // -- READING --

  /** Reads lines up to the end of the template, or to the parenthesis closing the block. */
  private void readLines(boolean inBlock) {
    while (true) {
      while (!atEnd() && Character.isWhitespace(current())) {
        position++;
      }
      if (atEnd()) {
        if (inBlock) {
          throw new UnreadableTemplateException();
        }
        return;
      }
      if (inBlock && current() == ')') {
        return;
      }
      readLine(inBlock);
    }
  }

  private void readLine(boolean inBlock) {
    int start = position;
    int end = start;
    int separator = start;
    boolean ownsRestOfLine = false;
    Set<Integer> parenthesesBefore = Set.copyOf(parenthesesToEscape);

    while (true) {
      skipBlanks();
      if (atComment()) {
        skipToEndOfLine();
        comments.add(new Span(separator, position));
        break;
      }
      ownsRestOfLine |= readCommand(inBlock);
      end = position;
      if (atEnd() || !atOperator()) {
        break;
      }
      separator = position;
      readOperator();
    }

    // The closing parenthesis of a block already ends the last line it holds.
    if (ownsRestOfLine && !(inBlock && closesNext())) {
      int last = end - 1;
      while (Character.isWhitespace(text.charAt(last))) {
        last--;
      }
      groupStarts.add(start);
      groupEnds.add(last);
    } else {
      parenthesesToEscape.retainAll(parenthesesBefore);
    }
  }

  private void readOperator() {
    char symbol = current();
    position++;
    boolean conditional = !atEnd() && current() == symbol;
    if (conditional) {
      position++;
    }
    skipBlanks();
    boolean nothingFollows = atEnd() || current() == '\n' || current() == ')';
    // Only a single & can be left out together with the comment after it.
    if (nothingFollows || (atComment() && (conditional || symbol == '|'))) {
      throw new UnreadableTemplateException();
    }
  }

  /**
   * Reads one command, up to the operator, the line break or the parenthesis ending it.
   *
   * @return true when the command also owns everything {@code cmd} reads after it on the line
   */
  private boolean readCommand(boolean inBlock) {
    skipBlanks();
    while (!atEnd() && current() == '@') {
      position++;
      skipBlanks();
    }
    if (atEnd() || current() == '\n' || atComment()) {
      throw new UnreadableTemplateException();
    }
    if (current() == '(') {
      readBlock();
      readText(inBlock);
      return false;
    }
    if (acceptKeyword("if")) {
      readIf(inBlock);
      return true;
    }
    if (acceptKeyword("for")) {
      readFor(inBlock);
      return true;
    }
    readText(inBlock);
    return false;
  }

  private void readBlock() {
    blockStarts.add(position);
    position++;
    readLines(true);
    blockEnds.add(position);
    position++;
  }

  private void readIf(boolean inBlock) {
    skipBlanks();
    if (acceptKeyword("/i")) {
      skipBlanks();
    }
    if (acceptKeyword("not")) {
      skipBlanks();
    }
    Span left = readWord(inBlock);
    if (UNARY_CONDITIONS.contains(lowerCase(left))) {
      skipBlanks();
      readWord(inBlock);
    } else {
      readComparison(inBlock);
      skipBlanks();
      Span right = readWord(inBlock);
      comparisonOperands.add(left);
      comparisonOperands.add(right);
    }

    skipBlanks();
    if (atEnd() || current() != '(') {
      readCommand(inBlock);
      return;
    }
    readBlock();
    int afterBlock = position;
    skipBlanks();
    if (acceptKeyword("else")) {
      readCommand(inBlock);
      return;
    }
    position = afterBlock;
    readText(inBlock);
    if (ELSE.matcher(text).region(afterBlock, position).find()) {
      throw new UnreadableTemplateException();
    }
  }

  private void readComparison(boolean inBlock) {
    if (text.startsWith("==", position)) {
      position += 2;
      return;
    }
    while (!atEnd() && (current() == ' ' || current() == '\t')) {
      position++;
    }
    if (text.startsWith("==", position)) {
      position += 2;
    } else if (!COMPARISONS.contains(lowerCase(readWord(inBlock)))) {
      throw new UnreadableTemplateException();
    }
  }

  private void readFor(boolean inBlock) {
    while (true) {
      skipBlanks();
      if (acceptKeyword("in")) {
        break;
      }
      readWord(inBlock);
    }
    skipBlanks();
    if (atEnd() || current() != '(') {
      throw new UnreadableTemplateException();
    }
    while (current() != ')') {
      skipCharacter();
      if (atEnd() || current() == '\n') {
        throw new UnreadableTemplateException();
      }
    }
    position++;
    skipBlanks();
    if (!acceptKeyword("do")) {
      throw new UnreadableTemplateException();
    }
    readCommand(inBlock);
  }

  /** Reads one word of a condition: quotes and carets keep a blank inside it. */
  private Span readWord(boolean inBlock) {
    int start = position;
    while (!atEnd() && current() != '\n' && BLANKS.indexOf(current()) < 0 && !atOperator()) {
      if (current() == ')') {
        if (inBlock) {
          break;
        }
        parenthesesToEscape.add(position);
      }
      skipCharacter();
    }
    if (position == start) {
      throw new UnreadableTemplateException();
    }
    return new Span(start, position);
  }

  /** Reads the name, the arguments and the redirections of a command. */
  private void readText(boolean inBlock) {
    while (!atEnd() && current() != '\n' && !atOperator()) {
      if (current() == ')') {
        if (inBlock) {
          return;
        }
        parenthesesToEscape.add(position);
      }
      skipCharacter();
    }
  }

  /** Moves past one character, or past the quoted string or the placeholder it opens. */
  private void skipCharacter() {
    if (current() == '"') {
      int closing = text.indexOf('"', position + 1);
      if (closing < 0 || text.substring(position, closing).contains("\n")) {
        throw new UnreadableTemplateException();
      }
      position = closing + 1;
      return;
    }
    if (current() == '^') {
      if (position + 1 >= text.length() || "\r\n".indexOf(text.charAt(position + 1)) >= 0) {
        throw new UnreadableTemplateException();
      }
      position += 2;
      return;
    }
    Matcher placeholder = PLACEHOLDER.matcher(text).region(position, text.length());
    position = placeholder.lookingAt() ? placeholder.end() : position + 1;
  }

  /** {@code &} and {@code |} separate commands, except in a redirection such as {@code 2>&1}. */
  private boolean atOperator() {
    if (current() == '|') {
      return true;
    }
    return current() == '&' && (position == 0 || "<>".indexOf(text.charAt(position - 1)) < 0);
  }

  /** A label is a comment here: nothing can jump to it outside a batch file. */
  private boolean atComment() {
    return !atEnd() && (current() == ':' || isKeyword("rem"));
  }

  private boolean closesNext() {
    int index = position;
    while (index < text.length() && Character.isWhitespace(text.charAt(index))) {
      index++;
    }
    return index < text.length() && text.charAt(index) == ')';
  }

  private boolean acceptKeyword(String keyword) {
    if (!isKeyword(keyword)) {
      return false;
    }
    position += keyword.length();
    return true;
  }

  private boolean isKeyword(String keyword) {
    int end = position + keyword.length();
    return text.regionMatches(true, position, keyword, 0, keyword.length())
        && (end == text.length()
            || Character.isWhitespace(text.charAt(end))
            || ",;=/(".indexOf(text.charAt(end)) >= 0);
  }

  private String lowerCase(Span span) {
    return text.substring(span.start(), span.end()).toLowerCase(Locale.ROOT);
  }

  private void skipBlanks() {
    while (!atEnd() && BLANKS.indexOf(current()) >= 0) {
      position++;
    }
  }

  private void skipToEndOfLine() {
    while (!atEnd() && current() != '\n') {
      position++;
    }
  }

  private boolean atEnd() {
    return position >= text.length();
  }

  private char current() {
    return text.charAt(position);
  }
}
