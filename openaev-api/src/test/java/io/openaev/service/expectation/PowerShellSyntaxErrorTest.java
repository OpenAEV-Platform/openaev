package io.openaev.service.expectation;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("PowerShellSyntaxError")
class PowerShellSyntaxErrorTest {

  private static final String SCRIPT_CATEGORY = "ParserError: (:) [], ParentContainsErrorRecordEx";

  private static String errors(String category, String errorId) {
    return "At line:3 char:23\\r\\n"
        + "    + CategoryInfo          : "
        + category
        + "\\r\\n   ception\\r\\n    + FullyQualifiedErrorId : "
        + errorId
        + "\\r\\n ";
  }

  private static String implantOutput(String stdout, String stderr) {
    return "{\"stdout\":\"" + stdout + "\",\"stderr\":\"" + stderr + "\",\"exit_code\":1}";
  }

  @ParameterizedTest
  @ValueSource(strings = {"UnexpectedToken", "MissingEndCurlyBrace"})
  @DisplayName("A script refused for its syntax is recognized")
  void given_syntaxError_should_beRecognized(String errorId) {
    assertThat(
            PowerShellSyntaxError.isReportedBy(implantOutput("", errors(SCRIPT_CATEGORY, errorId))))
        .isTrue();
  }

  @Test
  @DisplayName("A plain text message is read too")
  void given_plainText_should_beRecognized() {
    String message = errors(SCRIPT_CATEGORY, "UnexpectedToken").replace("\\r\\n", "\n");

    assertThat(PowerShellSyntaxError.isReportedBy(message)).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"ScriptContainedMaliciousContent", "SomeUnknownParserError"})
  @DisplayName("An antimalware block, or an unknown parser error, is not a syntax error")
  void given_antimalwareBlockOrUnknownId_should_notBeRecognized(String errorId) {
    assertThat(
            PowerShellSyntaxError.isReportedBy(implantOutput("", errors(SCRIPT_CATEGORY, errorId))))
        .isFalse();
  }

  @Test
  @DisplayName("A string parsed while the script runs is not a refused script")
  void given_errorOfInvokeExpression_should_notBeRecognized() {
    String stderr =
        errors(
            "ParserError: (:) [Invoke-Expression], ParseException",
            "UnexpectedToken,Microsoft.PowerShell.Commands.InvokeExpressionCommand");

    assertThat(PowerShellSyntaxError.isReportedBy(implantOutput("", stderr))).isFalse();
  }

  @Test
  @DisplayName("A script that printed something ran")
  void given_output_should_notBeRecognized() {
    String message = implantOutput("done", errors(SCRIPT_CATEGORY, "UnexpectedToken"));

    assertThat(PowerShellSyntaxError.isReportedBy(message)).isFalse();
  }

  @Test
  @DisplayName("No message, or another error, is not a syntax error")
  void given_otherMessages_should_notBeRecognized() {
    assertThat(PowerShellSyntaxError.isReportedBy(null)).isFalse();
    assertThat(PowerShellSyntaxError.isReportedBy("")).isFalse();
    assertThat(PowerShellSyntaxError.isReportedBy(implantOutput("", "Access is denied"))).isFalse();
  }
}
