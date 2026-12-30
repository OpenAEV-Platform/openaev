package io.openaev.utils.command;

import static io.openaev.rest.inject.service.ExecutableInjectService.formatMultilineCommand;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Random;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("Command argument binder")
class CommandArgumentBinderTest {

  /** Classic shell-injection payloads that must never alter the executed command structure. */
  private static Stream<String> maliciousValues() {
    return Stream.of(
        "; whoami",
        "&& whoami",
        "| whoami",
        "`whoami`",
        "$(whoami)",
        "$IFS",
        "%OS%",
        "!PATH!",
        "a\nwhoami",
        "a\r\nwhoami",
        "> /tmp/pwned",
        "' ; whoami ; '",
        "\" ; whoami ; \"",
        // PowerShell also closes a single-quoted string on a typographic apostrophe.
        LEFT_SINGLE_QUOTE + " ; whoami ; " + LEFT_SINGLE_QUOTE,
        RIGHT_SINGLE_QUOTE + " ; whoami ; " + RIGHT_SINGLE_QUOTE,
        SINGLE_LOW_9_QUOTE + " ; whoami ; " + SINGLE_LOW_9_QUOTE,
        SINGLE_HIGH_REVERSED_9_QUOTE + " ; whoami ; " + SINGLE_HIGH_REVERSED_9_QUOTE,
        TYPOGRAPHIC_DOUBLE_QUOTES + " ; whoami ; " + TYPOGRAPHIC_DOUBLE_QUOTES,
        // A value carrying the cmd statement separator: a test locating the prologue by searching
        // for that separator would land inside the value instead of at the real boundary.
        "a & whoami",
        // Escape characters that must stay data rather than becoming escapes of their own.
        "a^b",
        "a^^b",
        "trailing caret ^",
        "trailing backslash \\",
        "a ( b ) c",
        "a\tb",
        // Line separators beyond CR and LF, built from code points because a literal one in this
        // source file would break the string it sits in. Unicode designates these as line
        // separators; java.util.Scanner splits on them, String.lines() and BufferedReader do not.
        "a" + NEL + "b",
        "a" + LINE_SEPARATOR + "b",
        "a" + PARAGRAPH_SEPARATOR + "b",
        "a" + BYTE_ORDER_MARK + "b",
        // A value shaped like a placeholder, so a substitution pass cannot mistake it for one.
        "#{target}",
        "#{other}",
        "a\u0000whoami");
  }

  /**
   * A separator between two apostrophes: the commands are separate, so the apostrophes never pair.
   */
  private static Stream<Arguments> cmdSeparatorsBetweenApostrophes() {
    return Stream.of(
        Arguments.of(
            "echo don't & type #{msg} & echo don't",
            "echo don't & type \"!OAEV_ARG_MSG!\" & echo don't"),
        Arguments.of(
            "echo don't | type #{msg} | echo don't",
            "echo don't | type \"!OAEV_ARG_MSG!\" | echo don't"),
        Arguments.of("echo 'a & b #{msg}'", "echo 'a & b \"!OAEV_ARG_MSG!\"'"));
  }

  /** A separator that is escaped or quoted separates nothing, so the apostrophes still pair. */
  private static Stream<Arguments> cmdProtectedSeparatorsBetweenApostrophes() {
    return Stream.of(
        Arguments.of("echo 'a ^& #{msg}'", "echo 'a ^& !OAEV_ARG_MSG!'"),
        Arguments.of("echo 'a \"&\" #{msg}'", "echo 'a \"&\" !OAEV_ARG_MSG!'"),
        Arguments.of("echo 'a \"|\" #{msg}'", "echo 'a \"|\" !OAEV_ARG_MSG!'"));
  }

  private static final String NEL = Character.toString(0x0085);
  private static final String LINE_SEPARATOR = Character.toString(0x2028);
  private static final String PARAGRAPH_SEPARATOR = Character.toString(0x2029);
  private static final String BYTE_ORDER_MARK = Character.toString(0xFEFF);

  /**
   * The typographic apostrophes PowerShell reads as single-quote delimiters, as it does the ASCII
   * one (PowerShell language specification, section 2.3.5.2).
   */
  private static final String LEFT_SINGLE_QUOTE = "\u2018";

  private static final String RIGHT_SINGLE_QUOTE = "\u2019";
  private static final String SINGLE_LOW_9_QUOTE = "\u201A";
  private static final String SINGLE_HIGH_REVERSED_9_QUOTE = "\u201B";

  /** Every character PowerShell reads as a single-quote delimiter. */
  private static final String POWERSHELL_SINGLE_QUOTES =
      "'"
          + LEFT_SINGLE_QUOTE
          + RIGHT_SINGLE_QUOTE
          + SINGLE_LOW_9_QUOTE
          + SINGLE_HIGH_REVERSED_9_QUOTE;

  /**
   * The typographic double quotes PowerShell reads as double-quote delimiters. They mean nothing
   * inside a single-quoted string, nor to the other engines.
   */
  private static final String TYPOGRAPHIC_DOUBLE_QUOTES = "\u201C\u201D\u201E";

  /**
   * Characters a hostile value is built from: every metacharacter, escape, quote, separator and
   * line terminator the three engines give meaning to, plus filler.
   */
  private static final char[] HOSTILE_ALPHABET =
      ("'\"\\^!%$&|<>();`#{}=*?[] \t\r\n"
              + NEL
              + LINE_SEPARATOR
              + PARAGRAPH_SEPARATOR
              + BYTE_ORDER_MARK
              + POWERSHELL_SINGLE_QUOTES
              + TYPOGRAPHIC_DOUBLE_QUOTES
              + "abcXY01")
          .toCharArray();

  /**
   * Characters a consumer may read as the end of a line. A value carrying one is not the single
   * token the template describes, whatever the shell does with it.
   */
  private static final String[] LINE_SEPARATORS = {
    "\n", "\r", NEL, LINE_SEPARATOR, PARAGRAPH_SEPARATOR
  };

  /** Asserts a value, once bound, carries no line separator into whatever the engine produced. */
  private static void assertNoLineSeparator(String subject, String context, String what) {
    for (String separator : LINE_SEPARATORS) {
      assertThat(subject)
          .as("%s must leave no line separator in %s", context, what)
          .doesNotContain(separator);
    }
  }

  /** How many generated values each property test samples. */
  private static final int GENERATED_SAMPLES = 20_000;

  /**
   * Asserts the structural invariant for an engine that declares values in a single-quoted string:
   * the rendered command is the binder's prologue followed by the template with its placeholders
   * replaced by references, and the value contributes only to the interior of its own declaration.
   *
   * <p>The prologue boundary is derived from the expected tail, never by searching for the
   * statement separator, because a value may itself contain that separator.
   *
   * @param quoteEscape how the engine escapes a single quote inside a single-quoted string
   * @return true when the value was accepted and rendered, false when the binder refused it
   */
  private static boolean assertSingleQuotedContainment(
      String executor,
      String template,
      String expectedTail,
      String assignment,
      String quoteEscape,
      String value) {
    CommandArgumentBinder binder = CommandArgumentBinder.forExecutor(executor);
    if (isRefused(binder, value)) {
      return false;
    }
    String rendered = binder.render(template);
    String context = "value " + readable(value);

    assertThat(rendered).as("%s must not alter the command", context).endsWith(expectedTail);
    assertThat(rendered.indexOf(expectedTail))
        .as("%s must not smuggle a second copy of the command", context)
        .isEqualTo(rendered.length() - expectedTail.length());

    String prologue = rendered.substring(0, rendered.length() - expectedTail.length());
    assertThat(prologue)
        .as("%s must stay inside its declaration", context)
        .startsWith(assignment + "'")
        .endsWith("'\n");

    String interior =
        prologue.substring(assignment.length() + 1, prologue.length() - "'\n".length());
    assertThat(interior.replace(quoteEscape, ""))
        .as("%s must not close its declaration early", context)
        .doesNotContain("'");
    assertNoLineSeparator(interior, context, "its declaration");
    return true;
  }

  private static boolean assertShContainment(String value) {
    return assertSingleQuotedContainment(
        "bash", "echo #{target}", "echo \"$OAEV_ARG_TARGET\"", "OAEV_ARG_TARGET=", "'\\''", value);
  }

  /**
   * The invariant is a disjunction: a value the engine cannot carry must be refused outright, and
   * any value that is accepted must be rendered fully contained. This encodes neither which values
   * are refused nor why, so the assertion stays independent of the rule under test.
   *
   * @return true when the binder refused the value, in which case the refusal must name the
   *     argument so the caller can act on it
   */
  private static boolean isRefused(CommandArgumentBinder binder, String value) {
    try {
      binder.bind("target", value);
      return false;
    } catch (CommandBindingException refused) {
      assertThat(refused)
          .as("a refusal must name the argument it is about")
          .hasMessageContaining("target");
      return true;
    }
  }

  /**
   * Asserts the structural invariant for the cmd engine, whose declaration is {@code set
   * "VAR=value"}. The quoted region opened by {@code set "} ends at the next {@code "}, so the
   * value must contribute no quote of its own. Percent and delayed expansion must be neutralised
   * for the same reason: both would let the value name something outside itself.
   */
  private static boolean assertCmdContainment(String value) {
    return assertCmdContainment(value, "echo #{target}", "echo \"!OAEV_ARG_TARGET!\"");
  }

  private static boolean assertCmdContainment(String value, String template, String expectedTail) {
    CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("cmd");
    if (isRefused(binder, value)) {
      return false;
    }
    String rendered = binder.render(template);
    String context = "value " + readable(value);

    assertThat(rendered).as("%s must not alter the command", context).endsWith(expectedTail);
    assertThat(rendered.indexOf(expectedTail))
        .as("%s must not smuggle a second copy of the command", context)
        .isEqualTo(rendered.length() - expectedTail.length());

    String opening = "set \"OAEV_ARG_TARGET=";
    String closing = "\" & ";
    String prologue = rendered.substring(0, rendered.length() - expectedTail.length());
    assertThat(prologue)
        .as("%s must stay inside its declaration", context)
        .startsWith(opening)
        .endsWith(closing);

    String interior = prologue.substring(opening.length(), prologue.length() - closing.length());
    assertThat(interior)
        .as("%s must not close its declaration early", context)
        .doesNotContain("\"");
    assertThat(interior.replace("^^!", ""))
        .as("%s must not leave delayed expansion reachable", context)
        .doesNotContain("!");
    assertThat(interior.replace("%%", ""))
        .as("%s must not leave percent expansion reachable", context)
        .doesNotContain("%");
    assertNoLineSeparator(interior, context, "its declaration");
    return true;
  }

  /** A single-quoted PowerShell string literal: its content and the index right after it. */
  private record PowerShellLiteral(String content, int end) {}

  /**
   * Reads the single-quoted string literal opening at {@code start} as PowerShell's tokenizer does:
   * any of the {@link #POWERSHELL_SINGLE_QUOTES} opens and closes it, whichever one opened it, and
   * two of them in a row stand for the second one. Unlike a search for the ASCII apostrophe, this
   * finds where PowerShell itself ends the string.
   */
  private static PowerShellLiteral readPowerShellLiteral(String source, int start) {
    assertThat(isPowerShellSingleQuote(source.charAt(start)))
        .as("a single-quoted string must open at index %d of %s", start, readable(source))
        .isTrue();
    StringBuilder content = new StringBuilder();
    int index = start + 1;
    while (index < source.length()) {
      char current = source.charAt(index);
      if (isPowerShellSingleQuote(current)) {
        boolean doubled =
            index + 1 < source.length() && isPowerShellSingleQuote(source.charAt(index + 1));
        if (!doubled) {
          return new PowerShellLiteral(content.toString(), index + 1);
        }
        content.append(source.charAt(index + 1));
        index += 2;
        continue;
      }
      content.append(current);
      index++;
    }
    throw new AssertionError("unterminated single-quoted string in " + readable(source));
  }

  private static boolean isPowerShellSingleQuote(char c) {
    return POWERSHELL_SINGLE_QUOTES.indexOf(c) >= 0;
  }

  private static long occurrences(String subject, char c) {
    return subject.chars().filter(current -> current == c).count();
  }

  /**
   * Asserts the structural invariant for PowerShell. The declaration is read with {@link
   * #readPowerShellLiteral}, so a typographic apostrophe closing the string early is caught, and
   * the literal must end exactly where the declaration line does. Every quote of the value must
   * also reach the literal as itself: doubling with the ASCII apostrophe would keep the string
   * closed but change the value.
   */
  private static boolean assertPowerShellContainment(String value) {
    return assertPowerShellContainment(
        value, "Write-Output #{target}", "Write-Output ${OAEV_ARG_TARGET}");
  }

  private static boolean assertPowerShellContainment(
      String value, String template, String expectedTail) {
    CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("psh");
    if (isRefused(binder, value)) {
      return false;
    }
    String rendered = binder.render(template);
    String context = "value " + readable(value);

    assertThat(rendered).as("%s must not alter the command", context).endsWith(expectedTail);
    assertThat(rendered.indexOf(expectedTail))
        .as("%s must not smuggle a second copy of the command", context)
        .isEqualTo(rendered.length() - expectedTail.length());

    String assignment = "$OAEV_ARG_TARGET = ";
    String prologue = rendered.substring(0, rendered.length() - expectedTail.length());
    assertThat(prologue)
        .as("%s must stay inside its declaration", context)
        .startsWith(assignment)
        .endsWith("\n");

    PowerShellLiteral literal = readPowerShellLiteral(prologue, assignment.length());
    assertThat(literal.end())
        .as("%s must not close its declaration early", context)
        .isEqualTo(prologue.length() - "\n".length());
    for (char quote : POWERSHELL_SINGLE_QUOTES.toCharArray()) {
      assertThat(occurrences(literal.content(), quote))
          .as("%s must keep every %s as itself", context, readable(String.valueOf(quote)))
          .isEqualTo(occurrences(value, quote));
    }
    assertNoLineSeparator(literal.content(), context, "its declaration");
    return true;
  }

  /** The declared value, as PowerShell reads it back from the first line of the rendering. */
  private static String powerShellDeclaredValue(String rendered) {
    String assignment = "$OAEV_ARG_A = ";
    String declaration = rendered.substring(0, rendered.indexOf('\n'));
    assertThat(declaration).startsWith(assignment);
    PowerShellLiteral literal = readPowerShellLiteral(declaration, assignment.length());
    assertThat(literal.end())
        .as("the declaration %s must be one single-quoted string", readable(declaration))
        .isEqualTo(declaration.length());
    return literal.content();
  }

  /**
   * Generates a value from {@link #HOSTILE_ALPHABET}. The seed is fixed by the caller so a failing
   * build names a value that can be reproduced exactly, rather than a different one on every run.
   */
  private static String hostileValue(Random random) {
    int length = random.nextInt(14);
    StringBuilder value = new StringBuilder(length);
    for (int i = 0; i < length; i++) {
      value.append(HOSTILE_ALPHABET[random.nextInt(HOSTILE_ALPHABET.length)]);
    }
    return value.toString();
  }

  /** Renders control and non-ASCII characters visible, so an assertion message is actionable. */
  private static String readable(String value) {
    StringBuilder out = new StringBuilder();
    value
        .chars()
        .forEach(c -> out.append(c < 0x20 || c > 0x7e ? "\\u%04x".formatted(c) : (char) c));
    return out.toString();
  }

  @Nested
  @DisplayName("POSIX shells")
  class Sh {

    @ParameterizedTest
    @MethodSource("io.openaev.utils.command.CommandArgumentBinderTest#maliciousValues")
    @DisplayName("given a metacharacter-laden value should keep it inside its own declaration")
    void given_malicious_value_should_quote_it(String value) {
      assertShContainment(value);
    }

    @Test
    @DisplayName("property: no generated value alters the command, over many random inputs")
    void property_no_generated_value_alters_the_command() {
      // A fixture list only proves the binder handles the payloads someone thought of. This
      // asserts the invariant itself, over values built from every character the engines give
      // meaning to. The seed is fixed so a failure names a reproducible value.
      Random random = new Random(20260812L);

      for (int i = 0; i < GENERATED_SAMPLES; i++) {
        assertShContainment(hostileValue(random));
      }
    }

    @Test
    @DisplayName("given a value carrying a double quote should still be accepted")
    void given_double_quote_should_be_accepted() {
      // The cmd restriction must not leak into shells that can quote a double quote.
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("bash");

      binder.bind("a", "say \"hello\"");

      assertThat(binder.render("echo #{a}")).startsWith("OAEV_ARG_A='say \"hello\"'");
    }

    @Test
    @DisplayName("given a value containing a single quote should escape it")
    void given_single_quote_should_escape_it() {
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("sh");

      binder.bind("a", "it's ok");

      assertThat(binder.render("echo #{a}")).startsWith("OAEV_ARG_A='it'\\''s ok'");
    }

    @Test
    @DisplayName("given typographic quotes should keep them as plain data")
    void given_typographic_quotes_should_keep_them_as_data() {
      // POSIX shells delimit with the ASCII apostrophe alone: nothing to escape here.
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("bash");
      String value = POWERSHELL_SINGLE_QUOTES.substring(1) + TYPOGRAPHIC_DOUBLE_QUOTES;

      binder.bind("a", value);

      assertThat(binder.render("echo #{a}")).startsWith("OAEV_ARG_A='" + value + "'\n");
    }

    @Test
    @DisplayName("given a quoted placeholder should not double quote it")
    void given_quoted_placeholder_should_not_double_quote() {
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("bash");

      binder.bind("a", "value");

      assertThat(binder.render("echo \"#{a}\"")).endsWith("echo \"$OAEV_ARG_A\"");
    }

    @Test
    @DisplayName("given placeholders inside a wider single-quoted string should let them expand")
    void given_placeholders_inside_single_quotes_should_let_them_expand() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("sh");
      binder.bind("a", "python3");
      binder.bind("b", "script.py");
      binder.bind("c", "out.py");

      // Act
      String rendered = binder.render("echo 'cmd = \"#{a} #{b}\"' >> #{c}");

      // Assert
      assertThat(rendered)
          .endsWith("echo 'cmd = \"'\"$OAEV_ARG_A\"' '\"$OAEV_ARG_B\"'\"' >> \"$OAEV_ARG_C\"");
    }

    @Test
    @DisplayName("given a single quote opening right before a placeholder should close it around")
    void given_single_quote_opening_before_placeholder_should_close_it_around() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("sh");
      binder.bind("a", "value");

      // Act
      String rendered = binder.render("echo '#{a} suffix'");

      // Assert
      assertThat(rendered).endsWith("echo ''\"$OAEV_ARG_A\"' suffix'");
    }

    @Test
    @DisplayName("given an escaped quote right before a placeholder should keep it as data")
    void given_escaped_quote_before_placeholder_should_keep_it_as_data() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("sh");
      binder.bind("a", "value");

      // Act
      String rendered = binder.render("printf '%s\\n' \\'#{a} '#{a}'");

      // Assert
      assertThat(rendered).endsWith("printf '%s\\n' \\'\"$OAEV_ARG_A\" ''\"$OAEV_ARG_A\"''");
    }

    @Test
    @DisplayName("given placeholders inside and after a command substitution should expand them")
    void given_placeholders_in_and_after_command_substitution_should_expand_them() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("sh");
      binder.bind("a", "value");

      // Act
      String rendered = binder.render("echo \"$(printf '%s' '#{a}')\" `echo 'x #{a}'` 'y #{a}'");

      // Assert
      assertThat(rendered)
          .endsWith(
              "echo \"$(printf '%s' ''\"$OAEV_ARG_A\"'')\" `echo 'x '\"$OAEV_ARG_A\"''`"
                  + " 'y '\"$OAEV_ARG_A\"''");
    }

    @Test
    @DisplayName("given apostrophes that open no string should leave the placeholder as is")
    void rfc_oaev_0020_tst_003_given_apostrophes_opening_no_string_should_leave_placeholder() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("sh");
      binder.bind("a", "value");

      // Act
      String rendered = binder.render("# don't\necho \"it's\" it\\'s #{a}");

      // Assert
      assertThat(rendered).endsWith("# don't\necho \"it's\" it\\'s \"$OAEV_ARG_A\"");
    }

    @Test
    @DisplayName(
        "given a case inside a command substitution should render later placeholders as before")
    void
        rfc_oaev_0020_tst_004_given_case_in_substitution_should_render_later_placeholders_as_before() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("sh");
      binder.bind("msg", "hello");

      // Act: the ")" of the case pattern would end the substitution if the tracker trusted it
      String rendered =
          binder.render("echo 'a #{msg}' \"$(case x in x) printf '%s' '#{msg}';; esac)\"");

      // Assert: the placeholder before the case is read as usual, the one after renders as before
      assertThat(rendered)
          .endsWith(
              "echo 'a '\"$OAEV_ARG_MSG\"'' \"$(case x in x) printf '%s' \"$OAEV_ARG_MSG\";;"
                  + " esac)\"");
    }

    @Test
    @DisplayName("given a hash right after a command substitution should not read it as a comment")
    void rfc_oaev_0020_tst_003_given_hash_after_command_substitution_should_not_be_a_comment() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("sh");
      binder.bind("msg", "hello");

      // Act: the substitution and the hash belong to the same word
      String rendered = binder.render("printf '%s\\n' $(printf x)#'#{msg}'");

      // Assert
      assertThat(rendered).endsWith("printf '%s\\n' $(printf x)#''\"$OAEV_ARG_MSG\"''");
    }

    @Test
    @DisplayName("given a comment after a line continuation should still read it as a comment")
    void rfc_oaev_0020_tst_003_given_comment_after_line_continuation_should_be_a_comment() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("sh");
      binder.bind("a", "hello");

      // Act: sh removes the backslash-newline, so the hash starts the first word
      String rendered = binder.render("\\\n# don't\nprintf '%s\\n' '#{a}'");

      // Assert: the apostrophe of the comment opens no string
      assertThat(rendered).endsWith("\\\n# don't\nprintf '%s\\n' ''\"$OAEV_ARG_A\"''");
    }

    @Test
    @DisplayName("given a case outside any command substitution should still read the quotes")
    void rfc_oaev_0020_tst_004_given_case_outside_substitution_should_still_read_the_quotes() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("sh");
      binder.bind("msg", "hello");

      // Act: outside a substitution, the ")" of a case pattern closes nothing
      String rendered = binder.render("case x in x) echo 'a #{msg}';; esac");

      // Assert
      assertThat(rendered).endsWith("case x in x) echo 'a '\"$OAEV_ARG_MSG\"'';; esac");
    }

    @Test
    @DisplayName("given a hash after an escaped space should not read it as a comment")
    void rfc_oaev_0020_tst_003_given_hash_after_escaped_space_should_not_be_a_comment() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("sh");
      binder.bind("a", "hello");

      // Act: the escaped space keeps the hash inside the word, so it starts no comment
      String rendered = binder.render("printf '%s\\n' x\\ #'#{a}'");

      // Assert: the apostrophes around the placeholder are still read as a string
      assertThat(rendered).endsWith("printf '%s\\n' x\\ #''\"$OAEV_ARG_A\"''");
    }

    @Test
    @DisplayName("given a placeholder inside a single-quoted string should close it around")
    void rfc_oaev_0020_tst_001_given_placeholder_in_single_quotes_should_expand() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("sh");
      binder.bind("msg", "hello");

      // Act
      String rendered = binder.render("echo 'blabla #{msg}'");

      // Assert
      assertThat(rendered).endsWith("echo 'blabla '\"$OAEV_ARG_MSG\"''");
    }

    @Test
    @DisplayName("given double quotes inside a single-quoted string should keep them as text")
    void rfc_oaev_0020_tst_002_given_double_quotes_in_single_quotes_should_keep_them_as_text() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("bash");
      binder.bind("msg", "hello");

      // Act
      String rendered = binder.render("echo 'x = \"#{msg}\"'");

      // Assert
      assertThat(rendered).endsWith("echo 'x = \"'\"$OAEV_ARG_MSG\"'\"'");
    }

    @Test
    @DisplayName("given apostrophes written against the placeholder should read them as quotes")
    void rfc_oaev_0020_tst_011_given_apostrophes_against_placeholder_should_keep_them() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("sh");
      binder.bind("msg", "hello");

      // Act
      String rendered = binder.render("echo '#{msg}'");

      // Assert
      assertThat(rendered).endsWith("echo ''\"$OAEV_ARG_MSG\"''");
    }

    @Test
    @DisplayName("given a single-quoted string never closed should render as before")
    void rfc_oaev_0020_tst_011_given_unclosed_single_quote_should_render_as_before() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("sh");
      binder.bind("msg", "hello");

      // Act
      String rendered = binder.render("echo 'blabla #{msg} and #{msg}");

      // Assert
      assertThat(rendered).endsWith("echo 'blabla \"$OAEV_ARG_MSG\" and \"$OAEV_ARG_MSG\"");
    }

    @Test
    @DisplayName("given an unclosed apostrophe against the placeholder should render as before")
    void rfc_oaev_0020_tst_011_given_unclosed_apostrophe_against_placeholder_should_render() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("sh");
      binder.bind("msg", "hello");

      // Act
      String rendered = binder.render("echo '#{msg} tail");

      // Assert
      assertThat(rendered).endsWith("echo '\"$OAEV_ARG_MSG\" tail");
    }
  }

  @Nested
  @DisplayName("PowerShell")
  class PowerShell {

    @ParameterizedTest
    @MethodSource("io.openaev.utils.command.CommandArgumentBinderTest#maliciousValues")
    @DisplayName("given a metacharacter-laden value should keep it inside its own declaration")
    void given_malicious_value_should_quote_it(String value) {
      assertPowerShellContainment(value);
    }

    @Test
    @DisplayName("property: no generated value alters the command, over many random inputs")
    void property_no_generated_value_alters_the_command() {
      Random random = new Random(20260812L);

      for (int i = 0; i < GENERATED_SAMPLES; i++) {
        assertPowerShellContainment(hostileValue(random));
      }
    }

    @Test
    @DisplayName("property: a value inside a single-quoted string never reaches the command line")
    void rfc_oaev_0020_tst_007_property_value_in_single_quotes_stays_in_its_declaration() {
      Random random = new Random(20261222L);

      for (int i = 0; i < GENERATED_SAMPLES; i++) {
        assertPowerShellContainment(
            hostileValue(random),
            "Write-Output 'x #{target}'",
            "Write-Output ('x ' + ${OAEV_ARG_TARGET} + '')");
      }
    }

    @Test
    @DisplayName("given placeholders inside a single-quoted string should rewrite it whole")
    void rfc_oaev_0020_tst_006_given_placeholders_in_single_quotes_should_concatenate() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("psh");
      binder.bind("msg", "hello");
      binder.bind("x", "1");
      binder.bind("y", "2");

      // Act
      String single = binder.render("Write-Output 'blabla #{msg}'");
      String several = binder.render("Write-Output 'a #{x} b #{y}'");

      // Assert
      assertThat(single).endsWith("Write-Output ('blabla ' + ${OAEV_ARG_MSG} + '')");
      assertThat(several)
          .endsWith("Write-Output ('a ' + ${OAEV_ARG_X} + ' b ' + ${OAEV_ARG_Y} + '')");
    }

    @Test
    @DisplayName("given a placeholder in a subexpression should read a fresh quoting context")
    void rfc_oaev_0020_tst_004_given_placeholder_in_subexpression_should_concatenate() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("psh");
      binder.bind("msg", "hello");

      // Act
      String rendered = binder.render("Write-Output \"v: $('a #{msg}') it's\" 'b #{msg}'");

      // Assert
      assertThat(rendered)
          .endsWith(
              "Write-Output \"v: $(('a ' + ${OAEV_ARG_MSG} + '')) it's\""
                  + " ('b ' + ${OAEV_ARG_MSG} + '')");
    }

    @Test
    @DisplayName(
        "given quotes that open or close no string should render the placeholder as before")
    void rfc_oaev_0020_tst_010_given_quotes_opening_no_string_should_render_as_before() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("psh");
      binder.bind("msg", "hello");

      // Act: a doubled quote, a double-quoted string, a line and a block comment, a here-string
      // body, and a quote after a backtick
      String rendered =
          binder.render(
              "Write-Output 'it''s #{msg}'\n"
                  + "Write-Output \"it's\" #{msg}\n"
                  + "# don't\n"
                  + "<# it's #>\n"
                  + "@'\n"
                  + "it's #{msg}\n"
                  + "'@\n"
                  + "Write-Output `'#{msg}");

      // Assert
      assertThat(rendered)
          .endsWith(
              "Write-Output ('it''s ' + ${OAEV_ARG_MSG} + '')\n"
                  + "Write-Output \"it's\" ${OAEV_ARG_MSG}\n"
                  + "# don't\n"
                  + "<# it's #>\n"
                  + "@'\n"
                  + "it's ${OAEV_ARG_MSG}\n"
                  + "'@\n"
                  + "Write-Output `'${OAEV_ARG_MSG}");
    }

    @Test
    @DisplayName("given an apostrophe written against the placeholder should read it as a quote")
    void rfc_oaev_0020_tst_011_given_apostrophes_against_placeholder_should_concatenate() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("psh");
      binder.bind("msg", "hello");

      // Act
      String rendered = binder.render("Write-Output '#{msg}'");

      // Assert
      assertThat(rendered).endsWith("Write-Output ('' + ${OAEV_ARG_MSG} + '')");
    }

    @Test
    @DisplayName(
        "given a single-quoted string never closed should render the placeholder as before")
    void rfc_oaev_0020_tst_011_given_unclosed_single_quote_should_render_as_before() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("psh");
      binder.bind("msg", "hello");

      // Act
      String rendered = binder.render("Write-Output 'blabla #{msg}");

      // Assert
      assertThat(rendered).endsWith("Write-Output 'blabla ${OAEV_ARG_MSG}");
    }

    @Test
    @DisplayName("given typographic apostrophes delimiting a string should rewrite it whole")
    void rfc_oaev_0020_tst_006_given_typographic_apostrophes_should_concatenate() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("psh");
      binder.bind("msg", "hello");

      // Act: PowerShell opens and closes a string on any of its quotes, and reads two in a row as
      // one literal quote
      String rendered =
          binder.render(
              "Write-Output "
                  + LEFT_SINGLE_QUOTE
                  + "a #{msg}"
                  + RIGHT_SINGLE_QUOTE
                  + " "
                  + LEFT_SINGLE_QUOTE
                  + "it"
                  + LEFT_SINGLE_QUOTE
                  + RIGHT_SINGLE_QUOTE
                  + "s #{msg}"
                  + RIGHT_SINGLE_QUOTE);

      // Assert: the delimiters become ASCII, the doubled pair stays as written
      assertThat(rendered)
          .endsWith(
              "Write-Output ('a ' + ${OAEV_ARG_MSG} + '')"
                  + " ('it"
                  + LEFT_SINGLE_QUOTE
                  + RIGHT_SINGLE_QUOTE
                  + "s ' + ${OAEV_ARG_MSG} + '')");
    }

    @Test
    @DisplayName("given a block comment holding another should end it at the first close")
    void rfc_oaev_0020_tst_010_given_nested_block_comment_should_end_at_the_first_close() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("psh");
      binder.bind("msg", "hello");

      // Act: PowerShell block comments do not nest, so the string after the first close is code
      String rendered = binder.render("<# a <# b #> 'x #{msg}' #>");

      // Assert
      assertThat(rendered).endsWith("<# a <# b #> ('x ' + ${OAEV_ARG_MSG} + '') #>");
    }

    @Test
    @DisplayName("given typographic double quotes delimiting a string should read them as quotes")
    void rfc_oaev_0020_tst_010_given_typographic_double_quotes_should_read_them_as_quotes() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("psh");
      binder.bind("msg", "hello");

      // Act: the apostrophe sits inside a string opened and closed by typographic double quotes,
      // where a doubled pair is one literal quote
      String rendered =
          binder.render("Write-Output \u201Cit's #{msg}\u201D\u201D\u201D 'b #{msg}'");

      // Assert: it opens nothing, so the string after it is still found
      assertThat(rendered)
          .endsWith(
              "Write-Output \u201Cit's ${OAEV_ARG_MSG}\u201D\u201D\u201D"
                  + " ('b ' + ${OAEV_ARG_MSG} + '')");
    }

    @Test
    @DisplayName("given a here-string with Windows line ends should skip its body")
    void rfc_oaev_0020_tst_010_given_here_string_with_crlf_should_skip_its_body() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("psh");
      binder.bind("msg", "hello");

      // Act
      String rendered = binder.render("@'\r\nit's #{msg}\r\n'@\r\nWrite-Output 'b #{msg}'");

      // Assert: the apostrophe of the body opens nothing, so the string after it is still found
      assertThat(rendered)
          .endsWith(
              "@'\r\nit's ${OAEV_ARG_MSG}\r\n'@\r\nWrite-Output ('b ' + ${OAEV_ARG_MSG} + '')");
    }

    @Test
    @DisplayName("given a value carrying a double quote should still be accepted")
    void given_double_quote_should_be_accepted() {
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("psh");

      binder.bind("a", "say \"hello\"");

      assertThat(binder.render("echo #{a}")).startsWith("$OAEV_ARG_A = 'say \"hello\"'");
    }

    @Test
    @DisplayName("given a value containing a single quote should double it")
    void given_single_quote_should_double_it() {
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("powershell");

      binder.bind("a", "it's ok");

      assertThat(binder.render("echo #{a}")).startsWith("$OAEV_ARG_A = 'it''s ok'");
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          LEFT_SINGLE_QUOTE,
          RIGHT_SINGLE_QUOTE,
          SINGLE_LOW_9_QUOTE,
          SINGLE_HIGH_REVERSED_9_QUOTE
        })
    @DisplayName("given a typographic apostrophe should double it with itself")
    void given_typographic_apostrophe_should_double_it(String apostrophe) {
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("powershell");

      binder.bind("a", "it" + apostrophe + "s ok");

      String rendered = binder.render("echo #{a}");
      assertThat(rendered).startsWith("$OAEV_ARG_A = 'it" + apostrophe + apostrophe + "s ok'\n");
      assertThat(powerShellDeclaredValue(rendered)).isEqualTo("it" + apostrophe + "s ok");
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          LEFT_SINGLE_QUOTE,
          RIGHT_SINGLE_QUOTE,
          SINGLE_LOW_9_QUOTE,
          SINGLE_HIGH_REVERSED_9_QUOTE
        })
    @DisplayName("given a typographic apostrophe closing the string should keep the rest as data")
    void given_typographic_apostrophe_breakout_should_stay_data(String apostrophe) {
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("pwsh");
      String value = apostrophe + "; Start-Process calc; " + apostrophe;

      binder.bind("a", value);

      String rendered = binder.render("Write-Output #{a}");
      assertThat(powerShellDeclaredValue(rendered)).isEqualTo(value);
      assertThat(rendered).endsWith("\nWrite-Output ${OAEV_ARG_A}");
    }

    @Test
    @DisplayName("given ASCII and typographic apostrophes mixed should double each with itself")
    void given_mixed_apostrophes_should_double_each_with_itself() {
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("psh");
      String value =
          "a'b"
              + LEFT_SINGLE_QUOTE
              + "c"
              + RIGHT_SINGLE_QUOTE
              + "d"
              + SINGLE_LOW_9_QUOTE
              + "e"
              + SINGLE_HIGH_REVERSED_9_QUOTE
              + "f''"
              + RIGHT_SINGLE_QUOTE
              + LEFT_SINGLE_QUOTE
              + TYPOGRAPHIC_DOUBLE_QUOTES;

      binder.bind("a", value);

      String rendered = binder.render("echo #{a}");
      assertThat(rendered)
          .startsWith(
              "$OAEV_ARG_A = 'a''b"
                  + LEFT_SINGLE_QUOTE.repeat(2)
                  + "c"
                  + RIGHT_SINGLE_QUOTE.repeat(2)
                  + "d"
                  + SINGLE_LOW_9_QUOTE.repeat(2)
                  + "e"
                  + SINGLE_HIGH_REVERSED_9_QUOTE.repeat(2)
                  + "f''''"
                  + RIGHT_SINGLE_QUOTE.repeat(2)
                  + LEFT_SINGLE_QUOTE.repeat(2)
                  + TYPOGRAPHIC_DOUBLE_QUOTES
                  + "'\n");
      assertThat(powerShellDeclaredValue(rendered)).isEqualTo(value);
    }

    @Test
    @DisplayName("given a value made only of apostrophes should still be one string")
    void given_only_apostrophes_should_still_be_one_string() {
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("psh");
      String value = POWERSHELL_SINGLE_QUOTES + POWERSHELL_SINGLE_QUOTES;

      binder.bind("a", value);

      assertThat(powerShellDeclaredValue(binder.render("echo #{a}"))).isEqualTo(value);
    }

    @Test
    @DisplayName("the test tokenizer ends a string on a lone typographic apostrophe")
    void the_test_tokenizer_ends_a_string_on_a_typographic_apostrophe() {
      // Guards the oracle itself: an apostrophe left undoubled must read as closing the string.
      String unescaped =
          "$OAEV_ARG_A = '" + RIGHT_SINGLE_QUOTE + "; calc; " + RIGHT_SINGLE_QUOTE + "'";

      PowerShellLiteral literal = readPowerShellLiteral(unescaped, "$OAEV_ARG_A = ".length());

      assertThat(literal.content()).isEmpty();
      assertThat(literal.end()).isLessThan(unescaped.length());
    }
  }

  @Nested
  @DisplayName("Windows cmd")
  class Cmd {

    @ParameterizedTest
    @MethodSource("io.openaev.utils.command.CommandArgumentBinderTest#maliciousValues")
    @DisplayName("given a metacharacter-laden value should keep it inside its own declaration")
    void given_malicious_value_should_neutralize_it(String value) {
      assertCmdContainment(value);
    }

    @ParameterizedTest
    @MethodSource("io.openaev.utils.command.CommandArgumentBinderTest#maliciousValues")
    @DisplayName("given a metacharacter-laden if operand should keep it inside its own declaration")
    void given_malicious_if_operand_should_neutralize_it(String value) {
      assertCmdContainment(
          value, "if #{target} EQU 1 (echo A)", "if !OAEV_ARG_TARGET! EQU 1 (echo A)");
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        quoteCharacter = '`',
        value = {
          // Operands: the quotes are the ones of the template
          "if #{a} EQU 1 echo #{b}         | if !A! EQU 1 echo \"!B!\"",
          "if 1 neq #{a} echo A            | if 1 neq !A! echo A",
          "if not #{a}==#{b} echo A        | if not !A!==!B! echo A",
          "IF /I NOT #{a} == x echo A      | IF /I NOT !A! == x echo A",
          "if x#{a}==x1 echo A             | if x!A!==x1 echo A",
          "if \"#{a}\"==\"1\" echo A          | if \"!A!\"==\"1\" echo A",
          "if \"x #{a}\"==\"x 1\" echo A      | if \"x !A!\"==\"x 1\" echo A",
          "if '#{a}'=='1' echo A           | if '!A!'=='1' echo A",
          "echo #{b} & if #{a}==1 echo A   | echo \"!B!\" & if !A!==1 echo A",
          "(if 1==2 (echo A) else if #{a}==1 echo #{b}) | (if 1==2 (echo A) else if !A!==1 echo"
              + " \"!B!\")",
          "for %i in (#{b}) do if %i==#{a} echo A | for %i in (\"!B!\") do if %i==!A! echo A",
          // Empty value: undefined for cmd, which would print the reference
          "if [#{empty}]==[] echo A        | if []==[] echo A",
          "if #{empty}==1 echo A           | if !EMPTY!==1 echo A",
          // Anything else keeps the quotes of the binder
          "findstr a==#{b}                 | findstr a==\"!B!\"",
          "if exist #{b} echo A            | if exist \"!B!\" echo A",
          "if a is #{a} echo A             | if a is \"!A!\" echo A",
          "echo if #{a}==1                 | echo if \"!A!\"==1"
        })
    @DisplayName("given an if should leave the quotes out of its operands only")
    void given_if_should_leave_the_quotes_out_of_its_operands_only(
        String template, String expected) {
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("cmd");
      binder.bind("a", "1");
      binder.bind("b", "x y");
      binder.bind("empty", "");

      String prologue =
          "set \"OAEV_ARG_A=1\" & set \"OAEV_ARG_B=x y\" & set \"OAEV_ARG_EMPTY=\" & ";
      assertThat(binder.render(template))
          .isEqualTo(prologue + expected.replaceAll("!(\\w+)!", "!OAEV_ARG_$1!"));
    }

    @Test
    @DisplayName("property: no generated value alters the command, over many random inputs")
    void property_no_generated_value_alters_the_command() {
      Random random = new Random(20260812L);
      int accepted = 0;

      for (int i = 0; i < GENERATED_SAMPLES; i++) {
        if (assertCmdContainment(hostileValue(random))) {
          accepted++;
        }
      }

      // The invariant above is a disjunction, so a binder that refused everything would satisfy
      // it. This pins the other side: the overwhelming majority of hostile values are still
      // rendered, and only the ones cmd cannot carry are turned away.
      assertThat(accepted)
          .as("refusing everything would trivially satisfy the containment property")
          .isGreaterThan(GENERATED_SAMPLES / 2);
    }

    @Test
    @DisplayName("property: a value between apostrophes never reaches the command line")
    void rfc_oaev_0020_tst_007_property_value_between_apostrophes_stays_in_its_declaration() {
      Random random = new Random(20261222L);
      int accepted = 0;

      for (int i = 0; i < GENERATED_SAMPLES; i++) {
        if (assertCmdContainment(
            hostileValue(random), "echo 'x #{target}'", "echo 'x !OAEV_ARG_TARGET!'")) {
          accepted++;
        }
      }

      assertThat(accepted)
          .as("refusing everything would trivially satisfy the containment property")
          .isGreaterThan(GENERATED_SAMPLES / 2);
    }

    @Test
    @DisplayName(
        "given a placeholder between apostrophes should write the reference without quotes")
    void rfc_oaev_0020_tst_005_given_placeholder_between_apostrophes_should_drop_quotes() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("cmd");
      binder.bind("msg", "hello");

      // Act
      String rendered = binder.render("echo 'blabla #{msg}'");

      // Assert
      assertThat(rendered).endsWith("echo 'blabla !OAEV_ARG_MSG!'");
    }

    @Test
    @DisplayName("given a double-quoted placeholder inside an apostrophe run should keep them")
    void rfc_oaev_0020_tst_005_given_double_quotes_inside_apostrophes_should_keep_them() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("cmd");
      binder.bind("msg", "hello");

      // Act
      String rendered = binder.render("echo 'x \"#{msg}\"' 'a \"b\" #{msg}'");

      // Assert
      assertThat(rendered).endsWith("echo 'x \"!OAEV_ARG_MSG!\"' 'a \"b\" !OAEV_ARG_MSG!'");
    }

    @Test
    @DisplayName("given unquoted and double-quoted placeholders should render them as before")
    void rfc_oaev_0020_tst_005_given_no_apostrophes_should_render_as_before() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("cmd");
      binder.bind("msg", "hello");

      // Act
      String rendered = binder.render("echo #{msg} \"it's #{msg}\"");

      // Assert
      assertThat(rendered).endsWith("echo \"!OAEV_ARG_MSG!\" \"it's \"!OAEV_ARG_MSG!\"\"");
    }

    @Test
    @DisplayName("given an apostrophe that opens no pair should render the placeholder as before")
    void rfc_oaev_0020_tst_010_given_apostrophe_opening_no_pair_should_render_as_before() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("cmd");
      binder.bind("msg", "hello");

      // Act: inside double quotes, after a caret, closing no pair, or paired only on the next line
      String rendered =
          binder.render("echo \"it's\" #{msg}\necho ^'x #{msg}'\necho 'a #{msg}\necho 'b' #{msg}");

      // Assert
      assertThat(rendered)
          .endsWith(
              "echo \"it's\" \"!OAEV_ARG_MSG!\"\n"
                  + "echo ^'x \"!OAEV_ARG_MSG!\"'\n"
                  + "echo 'a \"!OAEV_ARG_MSG!\"\n"
                  + "echo 'b' \"!OAEV_ARG_MSG!\"");
    }

    @Test
    @DisplayName("given apostrophes written against the placeholder should keep them")
    void rfc_oaev_0020_tst_011_given_apostrophes_against_placeholder_should_keep_them() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("cmd");
      binder.bind("msg", "hello");

      // Act
      String rendered = binder.render("echo '#{msg}'");

      // Assert
      assertThat(rendered).endsWith("echo '!OAEV_ARG_MSG!'");
    }

    @Test
    @DisplayName("given an apostrophe never closed should render the placeholder as before")
    void rfc_oaev_0020_tst_011_given_unclosed_apostrophe_should_render_as_before() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("cmd");
      binder.bind("msg", "hello");

      // Act
      String rendered = binder.render("echo '#{msg} tail");

      // Assert
      assertThat(rendered).endsWith("echo '\"!OAEV_ARG_MSG!\" tail");
    }

    @ParameterizedTest
    @MethodSource(
        "io.openaev.utils.command.CommandArgumentBinderTest#cmdSeparatorsBetweenApostrophes")
    @DisplayName("given a command separator between apostrophes should not pair them")
    void rfc_oaev_0020_tst_010_given_separator_between_apostrophes_should_not_pair_them(
        String template, String expectedTail) {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("cmd");
      binder.bind("msg", "hello");

      // Act
      String rendered = binder.render(template);

      // Assert
      assertThat(rendered).endsWith(expectedTail);
    }

    @ParameterizedTest
    @MethodSource(
        "io.openaev.utils.command.CommandArgumentBinderTest#cmdProtectedSeparatorsBetweenApostrophes")
    @DisplayName("given an escaped or quoted separator between apostrophes should still pair them")
    void rfc_oaev_0020_tst_005_given_protected_separator_should_still_pair_the_apostrophes(
        String template, String expectedTail) {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("cmd");
      binder.bind("msg", "hello");

      // Act
      String rendered = binder.render(template);

      // Assert
      assertThat(rendered).endsWith(expectedTail);
    }

    @Test
    @DisplayName("given a multiline payload should keep the quotes of a path with spaces")
    void rfc_oaev_0020_tst_010_given_multiline_payload_should_keep_quotes_around_a_path() {
      // Arrange: the lines are joined with & before the binder reads the template, as in
      // ExecutableInjectService, which also leaves a space after the last line
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("cmd");
      binder.bind("file", "C:\\My Files\\input.txt");
      String template = formatMultilineCommand("echo don't\ntype #{file}\necho don't");

      // Act
      String rendered = binder.render(template);

      // Assert
      assertThat(rendered)
          .isEqualTo(
              "set \"OAEV_ARG_FILE=C:\\My Files\\input.txt\" & echo don't"
                  + " & type \"!OAEV_ARG_FILE!\" & echo don't ");
    }

    @Test
    @DisplayName("given a value carrying a double quote should refuse it and name the argument")
    void given_unrepresentable_value_should_refuse_and_name_the_argument() {
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("cmd");

      assertThatThrownBy(() -> binder.bind("guest_user", "x\" & calc"))
          .isInstanceOf(CommandBindingException.class)
          .hasMessageContaining("guest_user")
          .hasMessageContaining("cmd");
    }

    @Test
    @DisplayName("given a benign value should still render, so the refusal stays narrow")
    void given_benign_value_should_still_render() {
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("cmd");

      binder.bind("a", "C:\\Program Files\\app.exe");

      assertThat(binder.render("run #{a}"))
          .isEqualTo("set \"OAEV_ARG_A=C:\\Program Files\\app.exe\" & run \"!OAEV_ARG_A!\"");
    }

    @Test
    @DisplayName("given typographic quotes should accept them as plain data")
    void given_typographic_quotes_should_accept_them_as_data() {
      // cmd delimits with the ASCII double quote alone: a typographic one is neither refused nor
      // escaped.
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("cmd");
      String value = POWERSHELL_SINGLE_QUOTES + TYPOGRAPHIC_DOUBLE_QUOTES;

      binder.bind("a", value);

      assertThat(binder.render("run #{a}"))
          .isEqualTo("set \"OAEV_ARG_A=" + value + "\" & run \"!OAEV_ARG_A!\"");
    }

    @Test
    @DisplayName("given a placeholder inside a wider quoted string should render it unquoted")
    void given_placeholder_inside_a_wider_quoted_string_should_render_it_unquoted() {
      // The class javadoc tells template authors not to quote a placeholder themselves. A
      // placeholder sitting inside a wider quoted string is not that case and is not detected, so
      // the reference lands outside the template's quotes. Pinned because it is the shape the
      // containment tests do not exercise: they all use a bare placeholder.
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("cmd");

      binder.bind("t", "a b");

      assertThat(binder.render("echo \"prefix #{t} suffix\""))
          .isEqualTo("set \"OAEV_ARG_T=a b\" & echo \"prefix \"!OAEV_ARG_T!\" suffix\"");
    }

    @Test
    @DisplayName("given percent and bang variables should escape them in the declaration")
    void given_variable_syntax_should_escape_it() {
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("cmd");

      binder.bind("a", "%OS% !PATH!");

      assertThat(binder.render("echo #{a}")).startsWith("set \"OAEV_ARG_A=%%OS%% ^^!PATH^^!\"");
    }
  }

  @Nested
  @DisplayName("Values written by the payload author")
  class Authored {

    @Test
    @DisplayName("given POSIX variables should expand them and keep the rest quoted")
    void given_sh_variables_should_expand_them_and_quote_the_rest() {
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("sh");

      binder.bindAuthored("out", "${HOME}/x & $USER");

      assertThat(binder.render("run #{out}"))
          .isEqualTo("OAEV_ARG_OUT=\"${HOME}\"'/x & '\"${USER}\"\nrun \"$OAEV_ARG_OUT\"");
    }

    @Test
    @DisplayName(
        "given a PowerShell environment variable should expand it and keep the rest quoted")
    void given_powershell_variable_should_expand_it_and_quote_the_rest() {
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("psh");

      binder.bindAuthored("out", "$env:TEMP\\My Dir\\");

      assertThat(binder.render("New-Item -Path #{out}"))
          .isEqualTo("$OAEV_ARG_OUT = $env:TEMP + '\\My Dir\\'\nNew-Item -Path ${OAEV_ARG_OUT}");
    }

    @Test
    @DisplayName("given a cmd variable should expand it with delayed expansion and escape the rest")
    void given_cmd_variable_should_expand_it_and_escape_the_rest() {
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("cmd");

      binder.bindAuthored("out", "%TEMP%\\x 50% (1)");

      assertThat(binder.render("run #{out}"))
          .isEqualTo("set \"OAEV_ARG_OUT=!TEMP!\\x 50%% (1)\" & run \"!OAEV_ARG_OUT!\"");
    }

    @Test
    @DisplayName("given an empty value should declare an empty string")
    void given_empty_value_should_declare_an_empty_string() {
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("sh");

      binder.bindAuthored("out", "");

      assertThat(binder.render("run #{out}")).startsWith("OAEV_ARG_OUT=''\n");
    }

    @Test
    @DisplayName(
        "given the same variable in a value not written by the author should keep it literal")
    void given_variable_in_bound_value_should_keep_it_literal() {
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("psh");

      binder.bindAuthored("out", "$env:TEMP");
      binder.bind("user", "$env:TEMP");

      assertThat(binder.render("run #{out} #{user}"))
          .startsWith("$OAEV_ARG_OUT = $env:TEMP\n$OAEV_ARG_USER = '$env:TEMP'\n");
    }
  }

  @Nested
  @DisplayName("Non-shell context")
  class Literal {

    @Test
    @DisplayName("given a literal binder should substitute the value without declaring a variable")
    void given_literal_binder_should_substitute_value() {
      CommandArgumentBinder binder = CommandArgumentBinder.literal();

      binder.bind("host", "example.com");

      assertThat(binder.render("#{host}")).isEqualTo("example.com");
    }

    @Test
    @DisplayName("given a multi-line value should resolve a single hostname")
    void given_multi_line_value_should_resolve_a_single_hostname() {
      // The implant resolves a hostname line by line, so a value carrying a line separator would
      // resolve several names instead of the one the template describes.
      CommandArgumentBinder binder = CommandArgumentBinder.literal();

      binder.bind("host", "example.com\nattacker.test");

      assertThat(binder.render("#{host}")).isEqualTo("example.comattacker.test").hasLineCount(1);
    }

    @Test
    @DisplayName("given a value with control characters should strip them")
    void given_control_characters_should_strip_them() {
      CommandArgumentBinder binder = CommandArgumentBinder.literal();

      binder.bind("host", "exa\u0000mple.com");

      assertThat(binder.render("#{host}")).isEqualTo("example.com");
    }

    @Test
    @DisplayName("given a quoted placeholder should keep the template quotes untouched")
    void given_quoted_placeholder_should_keep_template_quotes() {
      // Arrange: literal mode powers the read-only terminal view, which must mirror the template.
      CommandArgumentBinder binder = CommandArgumentBinder.literal();
      binder.bind("host", "localhost");
      binder.bind("port", "22");

      // Act
      String rendered = binder.render("echo \"#{host}\":'#{port}'");

      // Assert
      assertThat(rendered).isEqualTo("echo \"localhost\":'22'");
    }

    @ParameterizedTest
    @MethodSource("io.openaev.utils.command.CommandArgumentBinderTest#maliciousValues")
    @DisplayName("given any value should substitute verbatim and never declare a variable")
    void given_any_value_should_substitute_without_declaring(String value) {
      // Literal mode backs the read-only display and the DNS hostname, which never reach a shell.
      CommandArgumentBinder binder = CommandArgumentBinder.literal();

      binder.bind("target", value);
      String rendered = binder.render("host-#{target}");

      assertThat(rendered).startsWith("host-").doesNotContain("OAEV_");
      // No declaration here, so the whole rendered value must be a single line: the implant
      // resolves a DNS hostname line by line.
      assertNoLineSeparator(rendered, "value " + readable(value), "the rendered hostname");
    }

    @Test
    @DisplayName("given a literal binder should never prepend a variable declaration")
    void given_literal_binder_should_not_prepend_declaration() {
      CommandArgumentBinder binder = CommandArgumentBinder.literal();

      binder.bind("host", "a; whoami");

      assertThat(binder.render("echo #{host}")).isEqualTo("echo a; whoami").doesNotContain("OAEV_");
    }
  }

  @Nested
  @DisplayName("Behaviour pinned as it stands")
  class PinnedBehaviour {

    @Test
    @DisplayName("a null template renders as null")
    void a_null_template_renders_as_null() {
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("bash");
      binder.bind("a", "value");

      assertThat(binder.render(null)).isNull();
    }

    @Test
    @DisplayName("a null value binds as empty rather than failing")
    void a_null_value_binds_as_empty() {
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("bash");

      binder.bind("a", null);

      assertThat(binder.render("echo #{a}")).isEqualTo("OAEV_ARG_A=''\necho \"$OAEV_ARG_A\"");
    }

    @Test
    @DisplayName("a placeholder inside a wider single-quoted string is taken out of the quotes")
    void a_placeholder_inside_a_wider_quoted_string_is_substituted() {
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("bash");

      binder.bind("x", "value");

      assertThat(binder.render("echo 'prefix #{x} suffix'"))
          .endsWith("echo 'prefix '\"$OAEV_ARG_X\"' suffix'");
    }

    @Test
    @DisplayName("a template with no placeholder is returned untouched")
    void a_template_with_no_placeholder_is_returned_untouched() {
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("bash");

      assertThat(binder.render("echo hello")).isEqualTo("echo hello");
    }

    @Test
    @DisplayName("binding the same key twice keeps the first value")
    void binding_the_same_key_twice_keeps_the_first_value() {
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("bash");

      binder.bind("a", "first");
      binder.bind("a", "second");

      assertThat(binder.render("echo #{a}")).startsWith("OAEV_ARG_A='first'");
    }
  }

  @Nested
  @DisplayName("Substitution passes")
  class SubstitutionPasses {

    @Test
    @DisplayName("a value shaped like another placeholder is not expanded")
    void a_value_shaped_like_another_placeholder_is_not_expanded() {
      // Substitution must read the template once. A value inserted by one key must never be
      // re-examined for placeholders belonging to another.
      CommandArgumentBinder binder = CommandArgumentBinder.literal();

      binder.bind("a", "#{b}");
      binder.bind("b", "resolved");

      assertThat(binder.render("host-#{a}-#{b}")).isEqualTo("host-#{b}-resolved");
    }

    @Test
    @DisplayName("the outcome does not depend on the order the arguments were bound")
    void the_outcome_does_not_depend_on_bind_order() {
      CommandArgumentBinder first = CommandArgumentBinder.literal();
      first.bind("a", "#{b}");
      first.bind("b", "resolved");

      CommandArgumentBinder second = CommandArgumentBinder.literal();
      second.bind("b", "resolved");
      second.bind("a", "#{b}");

      assertThat(second.render("host-#{a}-#{b}")).isEqualTo(first.render("host-#{a}-#{b}"));
    }

    @Test
    @DisplayName("a value shaped like its own placeholder is not expanded either")
    void a_value_shaped_like_its_own_placeholder_is_not_expanded() {
      CommandArgumentBinder binder = CommandArgumentBinder.literal();

      binder.bind("a", "#{a}");

      assertThat(binder.render("host-#{a}")).isEqualTo("host-#{a}");
    }

    @Test
    @DisplayName("a key that is a prefix of another still resolves to its own value")
    void a_key_that_is_a_prefix_of_another_resolves_correctly() {
      // Matching every key in one pass means they share an alternation, where a shorter key could
      // shadow a longer one if the engine did not backtrack.
      CommandArgumentBinder binder = CommandArgumentBinder.literal();

      binder.bind("a", "SHORT");
      binder.bind("ab", "LONG");

      assertThat(binder.render("#{a}|#{ab}")).isEqualTo("SHORT|LONG");
    }

    @Test
    @DisplayName("the longer key resolves the same whichever order it was bound in")
    void the_longer_key_resolves_the_same_whichever_order() {
      CommandArgumentBinder binder = CommandArgumentBinder.literal();

      binder.bind("ab", "LONG");
      binder.bind("a", "SHORT");

      assertThat(binder.render("#{a}|#{ab}")).isEqualTo("SHORT|LONG");
    }

    @Test
    @DisplayName("a key carrying regex metacharacters is matched literally")
    void a_key_carrying_regex_metacharacters_is_matched_literally() {
      CommandArgumentBinder binder = CommandArgumentBinder.literal();

      binder.bind("a.b", "DOT");
      binder.bind("axb", "NOT_DOT");

      assertThat(binder.render("#{a.b}|#{axb}")).isEqualTo("DOT|NOT_DOT");
    }

    @Test
    @DisplayName("a key metacharacter must not match an unbound placeholder")
    void a_key_metacharacter_must_not_match_an_unbound_placeholder() {
      // If keys were pasted into the pattern unquoted, the dot in this key would match any
      // character and swallow a placeholder that was never bound.
      CommandArgumentBinder binder = CommandArgumentBinder.literal();

      binder.bind("a.b", "DOT");

      assertThat(binder.render("#{a.b}|#{axb}")).isEqualTo("DOT|#{axb}");
    }

    @Test
    @DisplayName("a key carrying an alternation character stays a single key")
    void a_key_carrying_an_alternation_character_stays_one_key() {
      CommandArgumentBinder binder = CommandArgumentBinder.literal();

      binder.bind("a|b", "PIPED");

      assertThat(binder.render("#{a|b}|#{a}")).isEqualTo("PIPED|#{a}");
    }

    @Test
    @DisplayName("an unbound placeholder is left untouched")
    void an_unbound_placeholder_is_left_untouched() {
      CommandArgumentBinder binder = CommandArgumentBinder.literal();

      binder.bind("a", "resolved");

      assertThat(binder.render("#{a}|#{never_bound}")).isEqualTo("resolved|#{never_bound}");
    }

    @Test
    @DisplayName("binding modes were never exposed, the value goes to the declaration")
    void binding_modes_keep_the_value_out_of_the_template() {
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("bash");

      binder.bind("a", "#{b}");
      binder.bind("b", "resolved");

      assertThat(binder.render("echo #{a} #{b}"))
          .endsWith("echo \"$OAEV_ARG_A\" \"$OAEV_ARG_B\"")
          .contains("OAEV_ARG_A='#{b}'");
    }
  }

  @Nested
  @DisplayName("Characters deliberately kept")
  class KeptCharacters {

    @Test
    @DisplayName("tab survives on every engine, it separates nothing in any supported shell")
    void tab_survives_on_every_engine() {
      assertThat(rendered("bash", "a\tb")).contains("a\tb");
      assertThat(rendered("psh", "a\tb")).contains("a\tb");
      assertThat(rendered("cmd", "a\tb")).contains("a\tb");
      assertThat(literalRendered("a\tb")).contains("a\tb");
    }

    @Test
    @DisplayName("a byte order mark survives, it is not a line separator")
    void byte_order_mark_survives() {
      // Kept on purpose: BOM is a zero-width no-break space, not a line separator. Removing
      // invisible characters is a different concern from the one this class owns.
      String value = "a" + BYTE_ORDER_MARK + "b";

      assertThat(rendered("bash", value)).contains(value);
      assertThat(literalRendered(value)).contains(value);
    }

    private String rendered(String executor, String value) {
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor(executor);
      binder.bind("t", value);
      return binder.render("echo #{t}");
    }

    private String literalRendered(String value) {
      CommandArgumentBinder binder = CommandArgumentBinder.literal();
      binder.bind("t", value);
      return binder.render("host-#{t}");
    }
  }

  @Nested
  @DisplayName("Variable naming")
  class Naming {

    @Test
    @DisplayName("given keys colliding after sanitization should allocate distinct variables")
    void given_colliding_keys_should_allocate_distinct_variables() {
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("bash");

      binder.bind("my-arg", "first");
      binder.bind("my.arg", "second");
      String rendered = binder.render("echo #{my-arg} #{my.arg}");

      assertThat(rendered)
          .contains("OAEV_ARG_MY_ARG='first'")
          .contains("OAEV_ARG_MY_ARG_1='second'");
      assertThat(rendered).endsWith("echo \"$OAEV_ARG_MY_ARG\" \"$OAEV_ARG_MY_ARG_1\"");
    }

    @Test
    @DisplayName("given a key referenced twice should declare it once")
    void given_repeated_key_should_declare_once() {
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("bash");

      binder.bind("a", "value");
      String rendered = binder.render("echo #{a} #{a}");

      assertThat(rendered.split("OAEV_ARG_A=", -1)).hasSize(2);
      assertThat(rendered).endsWith("echo \"$OAEV_ARG_A\" \"$OAEV_ARG_A\"");
    }
  }

  @Nested
  @DisplayName("Unsupported executor (fail closed)")
  class UnsupportedExecutor {

    @ParameterizedTest
    @ValueSource(strings = {"python", "perl", "bash5", "unknown"})
    @DisplayName("given an unmapped executor and a bound argument should refuse to render")
    void given_unmappedExecutorWithArgument_should_throw(String executor) {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor(executor);
      binder.bind("host", "a; whoami");

      // Act + Assert
      assertThatThrownBy(() -> binder.render("echo #{host}"))
          .isInstanceOf(CommandBindingException.class)
          .hasMessageContaining(executor);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @DisplayName("given a null or blank executor and a bound argument should refuse to render")
    void given_blankExecutorWithArgument_should_throw(String executor) {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor(executor);
      binder.bind("host", "a; whoami");

      // Act + Assert
      assertThatThrownBy(() -> binder.render("echo #{host}"))
          .isInstanceOf(CommandBindingException.class);
    }

    @Test
    @DisplayName("given an unmapped executor without any argument should render unchanged")
    void given_unmappedExecutorWithoutArgument_should_render() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("python");

      // Act + Assert
      assertThat(binder.render("print('hello')")).isEqualTo("print('hello')");
    }

    @Test
    @DisplayName("given the explicit literal binder should still substitute placeholders")
    void given_literalBinder_should_stillSubstitute() {
      // Arrange
      CommandArgumentBinder binder = CommandArgumentBinder.literal();
      binder.bind("host", "localhost");

      // Act + Assert
      assertThat(binder.render("echo #{host}")).isEqualTo("echo localhost");
    }
  }
}
