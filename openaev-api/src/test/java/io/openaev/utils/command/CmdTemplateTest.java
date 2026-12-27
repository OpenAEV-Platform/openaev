package io.openaev.utils.command;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

@DisplayName("Windows cmd template joined into a single line")
class CmdTemplateTest {

  @ParameterizedTest(name = "{0}")
  @MethodSource("templates")
  void given_template_should_join_its_lines(String description, String template, String expected) {
    assertThat(CmdTemplate.toSingleLine(template)).isEqualTo(expected);
  }

  private static Stream<Arguments> templates() {
    return Stream.of(
        // Lines without a statement that owns the rest of its line
        Arguments.of("empty", "", ""),
        Arguments.of("one line", "echo A", "echo A "),
        Arguments.of("plain lines", "echo A\r\n\r\necho B\n  ", "echo A & echo B "),
        Arguments.of("block", "(\necho A\necho B\n\n)\necho C", "( echo A & echo B ) & echo C "),
        Arguments.of("text parenthesis ending a line", "echo (\necho B", "echo ( & echo B "),
        Arguments.of("escaped parenthesis ending a line", "echo ^(\necho B", "echo ^( & echo B "),
        Arguments.of("redirection to a handle", "dir 2>&1\necho B", "dir 2>&1 & echo B "),

        // if
        Arguments.of("if", "if 1 EQU 2 (echo A)\necho B", "(if 1 EQU 2 (echo A)) & echo B "),
        Arguments.of("if on the last line", "echo A\nif a==b echo B", "echo A & (if a==b echo B) "),
        Arguments.of(
            "multi-line if and else",
            "IF NOT EXIST C:\\x (\necho A\necho B\n) ELSE (\npushd\n)\necho C",
            "(IF NOT EXIST C:\\x ( echo A & echo B ) ELSE ( pushd )) & echo C "),
        Arguments.of(
            "else if",
            "if a==b (\necho A\n) else if /i c EQU d (\necho B\n) else echo C\necho D",
            "(if a==b ( echo A ) else if /i c EQU d ( echo B ) else echo C) & echo D "),
        Arguments.of(
            "if after another command",
            "echo A & if not a==b echo B & echo C\necho D",
            "(echo A & if not a==b echo B & echo C) & echo D "),
        Arguments.of(
            "nested if, wrapped unless it ends the block",
            "if a==a (\nif a==b (echo A)\nif a==c (\necho B\n)\n)\necho C",
            "(if a==a ( (if a==b (echo A)) & if a==c ( echo B ) )) & echo C "),
        Arguments.of(
            "if in a block", "(\nif a==b echo A\necho B\n)", "( (if a==b echo A) & echo B ) "),
        Arguments.of(
            "if already wrapped", "(if a==b echo A)\necho B", "(if a==b echo A) & echo B "),
        Arguments.of("quiet if", "@if a==b echo A\necho B", "(@if a==b echo A) & echo B "),
        Arguments.of("command starting with if", "ifconfig a\necho B", "ifconfig a & echo B "),

        // Parentheses that are only text
        Arguments.of(
            "text parentheses in a wrapped line",
            "if a==b echo (A) :)\necho (B)",
            "(if a==b echo (A^) :^)) & echo (B) "),
        Arguments.of(
            "quoted and escaped parentheses",
            "if a==b (\necho \"(\"\necho ^)\n)\necho B",
            "(if a==b ( echo \"(\" & echo ^) )) & echo B "),
        Arguments.of("operands in parentheses", "if (a)==(b) echo A", "(if (a^)==(b^) echo A) "),

        // for
        Arguments.of(
            "for",
            "for /f \"tokens=*\" %i in ('dir ^| find \")\"') do (\necho %i\n)\necho B",
            "(for /f \"tokens=*\" %i in ('dir ^| find \")\"') do ( echo %i )) & echo B "),

        // Comments
        Arguments.of(
            "comment lines", "rem (a\necho A\n:: b\n:label\nREM\necho B", "echo A & echo B "),
        Arguments.of(
            "comment ending a line",
            "if a==b echo A & rem x\necho B",
            "(if a==b echo A) & echo B "),
        Arguments.of("comments only", "rem a\nrem b", "rem a "),

        // Not understood: joined as they are
        Arguments.of("unclosed block", "if a==b (\necho A", "if a==b ( echo A "),
        Arguments.of("unclosed quote", "if a==b echo \"A\necho B", "if a==b echo \"A & echo B "),
        Arguments.of(
            "unknown comparison", "if a is b echo A\necho B", "if a is b echo A & echo B "),
        Arguments.of("comment as a body", "if a==b rem A\necho B", "if a==b rem A & echo B "),
        Arguments.of("line continuation", "if a==b ^\necho A", "if a==b ^ & echo A "));
  }
}
