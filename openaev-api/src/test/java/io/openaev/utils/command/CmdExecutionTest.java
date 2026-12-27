package io.openaev.utils.command;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Runs rendered commands in a real {@code cmd}, with the command line the implant builds. */
@EnabledOnOs(OS.WINDOWS)
@DisplayName("Windows cmd template run by cmd")
class CmdExecutionTest {

  private record Result(List<String> output, int exitCode) {}

  @ParameterizedTest(name = "{0}")
  @MethodSource("commands")
  void given_template_should_run_what_its_lines_say(
      String description,
      String template,
      Map<String, String> arguments,
      List<String> expectedOutput,
      int expectedExitCode)
      throws Exception {
    assertThat(run(template, arguments)).isEqualTo(new Result(expectedOutput, expectedExitCode));
  }

  private static Stream<Arguments> commands() {
    String bothBranches = "if #{x} NEQ 1 (echo N)\nif #{x} EQU 1 (echo E)";
    String chain =
        "if #{x} EQU 1 (\n"
            + "echo one\n"
            + ") else if #{x} EQU 2 (\n"
            + "echo two\n"
            + ") else (\n"
            + "echo other\n"
            + ")\n"
            + "echo end";
    String nested =
        "if #{x} EQU 1 (\nif #{y} EQU 1 (echo inner)\necho rest\n) else (\necho no\n)\necho end";
    return Stream.of(
        // Operands
        command("equal", bothBranches, Map.of("x", "1"), "E"),
        command("not equal", bothBranches, Map.of("x", "0"), "N"),
        command("guard not met", "if #{x} NEQ 0 echo R", Map.of("x", "0")),
        command("numeric order", "if #{x} LSS 10 echo less", Map.of("x", "5"), "less"),
        command("right operand", "if 1==#{x} echo E", Map.of("x", "1"), "E"),
        command("options", "if /i not #{x}==abc echo N", Map.of("x", "ABC")),
        command("glued operand", "if x#{x}==x1 echo E", Map.of("x", "1"), "E"),
        command("quoted operand", "if \"#{x}\"==\"a b\" echo E", Map.of("x", "a b"), "E"),
        command(
            "inside a quoted operand", "if \"x#{x}\"==\"xa b\" echo E", Map.of("x", "a b"), "E"),
        command("apostrophes", "if '#{x}'=='1' echo E", Map.of("x", "1"), "E"),
        command("empty in brackets", "if [#{x}]==[] echo empty", Map.of("x", ""), "empty"),
        command("empty in quotes", "if \"#{x}\"==\"\" echo empty", Map.of("x", ""), "empty"),
        command("empty alone", "if #{x} EQU 1 (echo E) else (echo N)", Map.of("x", ""), "N"),
        command(
            "path and body keep their quotes",
            "if exist #{dir} if #{x} EQU 1 echo #{y}",
            Map.of("dir", "C:\\Program Files", "x", "1", "y", "a b"),
            "\"a b\""),

        // Lines after an if
        command("lines after a false if", "if 1 EQU 2 (echo A)\necho B", Map.of(), "B"),
        command(
            "lines after an else",
            "IF NOT EXIST C:\\nope (echo COPY) ELSE ( pushd )\necho NEXT",
            Map.of(),
            "COPY",
            "NEXT"),
        command("first branch", chain, Map.of("x", "1"), "one", "end"),
        command("second branch", chain, Map.of("x", "2"), "two", "end"),
        command("last branch", chain, Map.of("x", "3"), "other", "end"),
        command("nested, both true", nested, Map.of("x", "1", "y", "1"), "inner", "rest", "end"),
        command("nested, inner false", nested, Map.of("x", "1", "y", "0"), "rest", "end"),
        command("nested, outer false", nested, Map.of("x", "0", "y", "1"), "no", "end"),
        command(
            "text parentheses",
            "if 1==1 echo (a) :)\necho ^(\necho b",
            Map.of(),
            "(a) :)",
            "(",
            "b"),
        command("operands in parentheses", "if (1)==(1) echo E\necho B", Map.of(), "E", "B"),

        // for and comments
        command("for", "for %i in (1 2) do @echo %i\necho B", Map.of(), "1", "2", "B"),
        command(
            "for without a match", "for %i in (C:\\nope\\*) do @echo %i\necho B", Map.of(), "B"),
        command(
            "comments",
            "rem a\necho A\n:: b\nif 1==1 (\nrem c\necho C\n)\necho D & rem d\necho E",
            Map.of(),
            "A",
            "C",
            "D",
            "E"),

        // Exit code
        failing("failure before a false if", "cmd /c exit 5\nif 1==2 (echo A)", 5),
        failing("failure in an if", "if 1==1 (cmd /c exit 5)", 5));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "a b",
        "1&echo INJECTED",
        "1 EQU 1 (echo INJECTED) & rem",
        "1) & echo INJECTED & (",
        "/i a==a echo INJECTED",
        "not",
        "exist C:\\",
        "| echo INJECTED",
        "> INJECTED",
        "%OS%",
        "!OS!",
        "^"
      })
  @DisplayName("given a hostile operand should compare it as a single value")
  void given_hostile_operand_should_compare_it_as_a_single_value(String value) throws Exception {
    Result result = run("if #{x} EQU 1 (echo E) else (echo N)\necho B", Map.of("x", value));

    assertThat(result).isEqualTo(new Result(List.of("N", "B"), 0));
  }

  private static Arguments command(
      String description, String template, Map<String, String> arguments, String... output) {
    return Arguments.of(description, template, arguments, List.of(output), 0);
  }

  private static Arguments failing(String description, String template, int exitCode) {
    return Arguments.of(description, template, Map.of(), List.of(), exitCode);
  }

  private static Result run(String template, Map<String, String> arguments)
      throws IOException, InterruptedException {
    CommandArgumentBinder binder = CommandArgumentBinder.forExecutor("cmd");
    arguments.forEach(binder::bind);
    String rendered = binder.render(CmdTemplate.toSingleLine(template)).strip();
    String line = "cmd /V /C setlocal & " + rendered + " & exit /b errorlevel";

    // One argument per word: Java quotes an argument that holds a space or is empty.
    List<String> words = new ArrayList<>(List.of(line.split(" ", -1)));
    Process process = new ProcessBuilder(words).redirectErrorStream(true).start();
    process.getOutputStream().close();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    List<String> lines =
        output.lines().map(String::strip).filter(outputLine -> !outputLine.isEmpty()).toList();
    return new Result(lines, process.waitFor());
  }
}
