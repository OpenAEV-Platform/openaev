package io.openaev.service.expectation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Recognizes, in the output of a command, a script PowerShell refused for its syntax. PowerShell
 * parses a whole script before running it, so nothing of a refused script ran.
 *
 * <p>The {@code ParserError} category is not enough: a script blocked by the antimalware scan is
 * reported with it too, under the id {@code ScriptContainedMaliciousContent}, and that block is a
 * real outcome. Only the ids known to be syntax errors are accepted, so an unknown one keeps the
 * expectation scored.
 */
final class PowerShellSyntaxError {

  private PowerShellSyntaxError() {}

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static final Set<String> SYNTAX_ERROR_IDS =
      Set.of(
          "AmpersandNotAllowed",
          "EmptyPipeElement",
          "ExpectedExpression",
          "ExpectedValueExpression",
          "InvalidVariableReference",
          "InvalidVariableReferenceWithDrive",
          "MissingArgument",
          "MissingArrayIndexExpression",
          "MissingEndCurlyBrace",
          "MissingEndParenthesisInExpression",
          "MissingExpressionAfterToken",
          "TerminatorExpectedAtEndOfString",
          "UnexpectedToken");

  /**
   * The category of an error of the script itself: an empty target and no command. A string parsed
   * at run time (Invoke-Expression) names its command between the brackets, and the lines before it
   * ran.
   */
  private static final Pattern SCRIPT_PARSER_ERROR =
      Pattern.compile("CategoryInfo\\s*:\\s*ParserError:\\s*\\(:\\)\\s*\\[]");

  /** The whole id, the name of a command after a comma included. */
  private static final Pattern ERROR_ID =
      Pattern.compile("FullyQualifiedErrorId\\s*:\\s*([\\w.,]+)");

  /**
   * @param message the message of the execution trace: the JSON output of the implant ({@code
   *     stdout}, {@code stderr}, {@code exit_code}), or a plain text
   */
  static boolean isReportedBy(String message) {
    if (message == null) {
      return false;
    }
    String errors = errorsOfACommandThatPrintedNothing(message);
    if (!SCRIPT_PARSER_ERROR.matcher(errors).find()) {
      return false;
    }
    Matcher id = ERROR_ID.matcher(errors);
    boolean found = false;
    while (id.find()) {
      if (!SYNTAX_ERROR_IDS.contains(id.group(1))) {
        return false;
      }
      found = true;
    }
    return found;
  }

  /** A command that printed something ran, at least in part: its errors are not read. */
  private static String errorsOfACommandThatPrintedNothing(String message) {
    try {
      JsonNode output = MAPPER.readTree(message);
      if (output != null && output.isObject()) {
        return output.path("stdout").asText("").isBlank() ? output.path("stderr").asText("") : "";
      }
    } catch (JsonProcessingException e) {
      // Not the JSON output of the implant: the message is the output itself
    }
    return message;
  }
}
