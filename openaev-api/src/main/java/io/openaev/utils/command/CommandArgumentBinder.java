package io.openaev.utils.command;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;

/**
 * Binds inject argument values to shell variables instead of substituting them verbatim into a
 * command template.
 *
 * <p>This is the command-line equivalent of a SQL prepared statement: the value is declared once,
 * in a fully quoted/escaped declaration (the "prologue"), and the template only ever sees a
 * variable reference. Shell metacharacters carried by an argument value therefore cannot alter the
 * structure of the command that finally runs on the endpoint.
 *
 * <p>Rendered shape, for {@code echo #{target}} with {@code target = "a; whoami"}:
 *
 * <ul>
 *   <li>sh/bash/zsh — {@code OAEV_ARG_TARGET='a; whoami'\necho "$OAEV_ARG_TARGET"}
 *   <li>powershell — {@code $OAEV_ARG_TARGET = 'a; whoami'\necho ${OAEV_ARG_TARGET}}
 *   <li>cmd — {@code set "OAEV_ARG_TARGET=a; whoami" & echo "!OAEV_ARG_TARGET!"}
 * </ul>
 *
 * <p><b>Template authoring rule</b>: do not quote a placeholder yourself ({@code "#{arg}"}). The
 * binder owns the quoting, and removes the double quotes directly wrapping a placeholder. A
 * placeholder may sit inside a single-quoted string: the binder reads the quotes of the template up
 * to it, as each engine does.
 *
 * <ul>
 *   <li>sh/bash/zsh — the string is closed and reopened around the reference, so it still expands,
 *       as in {@code echo 'a = "#{x}"'}. Heredoc bodies are not tracked, and after a {@code case}
 *       inside {@code $(...)} placeholders render as they did before the binder read quotes.
 *   <li>cmd — between a pair of apostrophes the reference is written without double quotes, which
 *       {@code echo} would print.
 *   <li>powershell — a single-quoted string holding a placeholder is rewritten as a parenthesised
 *       concatenation, as in {@code Write-Output 'a #{x}'}. Comments and here-string bodies are not
 *       read as strings.
 * </ul>
 *
 * <p>A single-quoted string the template never closes renders as it would without the tracker.
 *
 * <p>The operands of a {@code cmd} {@code if} comparison are the exception: {@code cmd} compares
 * quotes as text, so the binder adds none there and keeps those of the template.
 *
 * <p>Not thread-safe: create one instance per rendered command.
 */
@Slf4j
public class CommandArgumentBinder {

  /**
   * Prefix of every generated variable, namespaced to avoid clashing with the payload's own vars.
   */
  private static final String VARIABLE_PREFIX = "OAEV_ARG_";

  private static final Pattern NON_IDENTIFIER_CHARS = Pattern.compile("[^A-Za-z0-9_]");

  private static final Pattern BARE_PLACEHOLDER = Pattern.compile("#\\{([^#{}]+)}");

  /**
   * Characters no legitimate argument value needs: NUL and the other C0 controls, DEL, and every
   * character a consumer may read as the end of a line. Line separators are removed for all engines
   * so a value is the single token the template describes, whatever reads it afterwards. Tab is
   * deliberately kept: it separates nothing in any of the supported shells.
   */
  private static final Pattern NUL_AND_CONTROL_CHARS =
      Pattern.compile("[\\u0000-\\u0008\\u000A-\\u001F\\u007F\\u0085\\u2028\\u2029]");

  /**
   * Characters PowerShell reads as a single-quote delimiter: the ASCII apostrophe and the
   * typographic U+2018, U+2019, U+201A and U+201B (PowerShell language specification, section
   * 2.3.5.2). Any of them opens or closes a single-quoted string, whichever one opened it.
   */
  private static final Pattern POWERSHELL_SINGLE_QUOTES =
      Pattern.compile("[" + PwshQuoteTracker.SINGLE_QUOTES + "]");

  private final ExecutorShell shell;

  /**
   * {@code true} when {@link ExecutorShell#NONE} was <em>suffered</em> (unknown executor) rather
   * than <em>chosen</em> ({@link #literal()}). Falling back to verbatim substitution on a command
   * line would reintroduce command injection, so rendering is refused instead.
   */
  private final boolean rejectPlaceholders;

  /** Executor this binder was built for, kept for diagnostics only. */
  private final String executor;

  /** argument key -> generated variable name, in declaration order. */
  private final Map<String, String> variablesByKey = new LinkedHashMap<>();

  /** generated variable name -> already escaped declaration value. */
  private final Map<String, String> valuesByVariable = new LinkedHashMap<>();

  private final Set<String> authoredVariables = new HashSet<>();

  private CommandArgumentBinder(ExecutorShell shell, boolean rejectPlaceholders, String executor) {
    this.shell = shell;
    this.rejectPlaceholders = rejectPlaceholders;
    this.executor = executor;
  }

  /**
   * Binder for a command that will actually be executed on an endpoint.
   *
   * <p>If no binding strategy exists for the executor, the binder is built in <em>fail-closed</em>
   * mode: a template referencing arguments is rejected at {@link #render(String)} rather than
   * silently substituted.
   */
  public static CommandArgumentBinder forExecutor(String executor) {
    ExecutorShell resolved = ExecutorShell.from(executor);
    return new CommandArgumentBinder(resolved, !resolved.supportsBinding(), executor);
  }

  /**
   * Binder for a value that never reaches a shell (read-only display, DNS hostname): placeholders
   * are substituted verbatim, only control characters are stripped.
   */
  public static CommandArgumentBinder literal() {
    return new CommandArgumentBinder(ExecutorShell.NONE, false, null);
  }

  /**
   * Registers an argument value. Binding the same key twice keeps the first value (a key can appear
   * several times in a template but resolves to a single value).
   *
   * @param argumentKey the raw key as written in {@code #{key}}
   * @param value the resolved value, possibly attacker-controlled
   */
  public void bind(String argumentKey, String value) {
    bind(argumentKey, value, false);
  }

  /**
   * Registers a value written by the payload author, such as an unchanged default. Like in the
   * template, its environment variables expand on the endpoint; the rest stays literal.
   */
  public void bindAuthored(String argumentKey, String value) {
    bind(argumentKey, value, true);
  }

  private void bind(String argumentKey, String value, boolean authored) {
    if (variablesByKey.containsKey(argumentKey)) {
      return;
    }
    String sanitized = sanitize(value == null ? "" : value);
    if (!shell.canRepresent(sanitized)) {
      // Fail closed rather than render a declaration the shell would read differently than the
      // template describes. Logged so a refusal is visible in operation, not only to the caller.
      log.error(
          "Refusing to bind argument '{}' for executor '{}': the value cannot be represented in "
              + "this shell's declaration syntax.",
          argumentKey,
          executor);
      throw new CommandBindingException(
          "Argument '%s' cannot be represented for executor '%s': %s."
              .formatted(argumentKey, executor, shell.unrepresentableValueReason()));
    }
    if (!shell.supportsBinding()) {
      // Literal mode: keep the value, no variable is declared.
      variablesByKey.put(argumentKey, null);
      valuesByVariable.put(argumentKey, sanitized);
      return;
    }
    String variable = allocateVariableName(argumentKey);
    variablesByKey.put(argumentKey, variable);
    valuesByVariable.put(variable, sanitized);
    if (authored) {
      authoredVariables.add(variable);
    }
  }

  /**
   * Replaces every bound placeholder by its variable reference and prepends the declarations.
   *
   * @param template the command template authored on the payload
   * @return the command ready to be obfuscated and encoded
   */
  public String render(String template) {
    if (template == null) {
      return null;
    }
    // Fail closed: an unmapped executor must never fall back to verbatim substitution, which is
    // exactly the command injection this class exists to prevent. Templates without any argument
    // are still rendered, so payloads using an exotic executor keep working.
    if (rejectPlaceholders && !variablesByKey.isEmpty()) {
      log.error(
          "Refusing to render a command with argument placeholders for executor '{}': no binding "
              + "strategy available. Add the executor to ExecutorShell to enable safe binding.",
          executor);
      throw new CommandBindingException(
          "Unsupported executor '%s' for argument binding: refusing to render a command with placeholders."
              .formatted(executor));
    }
    String rendered = substitutePlaceholders(substituteComparisonOperands(template));
    if (!shell.supportsBinding() || valuesByVariable.isEmpty()) {
      return rendered;
    }
    return buildPrologue() + rendered;
  }

  // -- PLACEHOLDER SUBSTITUTION --

  /**
   * Replaces the placeholders compared by a {@code cmd} {@code if}. {@code cmd} compares the quotes
   * too, so there the reference takes no quotes of its own and those of the template are kept. The
   * operands are read before the variable expands, so the value stays a single operand.
   */
  private String substituteComparisonOperands(String template) {
    if (shell != ExecutorShell.CMD || variablesByKey.isEmpty()) {
      return template;
    }
    StringBuilder result = new StringBuilder();
    int copied = 0;
    for (CmdTemplate.Span operand : new CmdTemplate(template).comparisonOperands()) {
      result.append(template, copied, operand.start());
      result.append(bareReferences(template.substring(operand.start(), operand.end())));
      copied = operand.end();
    }
    return result.append(template, copied, template.length()).toString();
  }

  private String bareReferences(String operand) {
    Matcher matcher = BARE_PLACEHOLDER.matcher(operand);
    boolean hasOwnText = !matcher.replaceAll("").isEmpty();
    return matcher.replaceAll(
        placeholder -> {
          String variable = variablesByKey.get(placeholder.group(1));
          if (variable == null) {
            return Matcher.quoteReplacement(placeholder.group());
          }
          // Outside a batch file, cmd leaves the reference to an empty variable as it is written.
          boolean isEmpty = valuesByVariable.get(variable).isEmpty();
          return isEmpty && hasOwnText ? "" : "!" + variable + "!";
        });
  }

  /**
   * Replaces every bound {@code #{key}} in a single pass over the template, so a substituted value
   * is never re-examined. Reading the template more than once would let the value of one argument
   * be interpreted as a placeholder naming another, which would make the result depend on the order
   * the arguments happened to be bound.
   *
   * <p>In binding mode a pair of quotes directly wrapping a placeholder is dropped, since the
   * binder owns the quoting. In literal mode the template is left structurally untouched: it backs
   * the read-only display path, where {@code echo "#{host}"} must render as {@code echo
   * "localhost"}.
   */
  private String substitutePlaceholders(String template) {
    if (variablesByKey.isEmpty()) {
      return template;
    }
    return shell == ExecutorShell.POWERSHELL
        ? substitutePowerShellPlaceholders(template)
        : substituteIn(template);
  }

  /**
   * PowerShell is read in two steps. A single-quoted string holding a placeholder is rewritten
   * whole, since its reference needs the string cut open (see {@link #concatenation}); the text
   * around those strings goes through the same substitution as before, so a placeholder outside a
   * single-quoted string, or in one the template never closes, renders as it did.
   */
  private String substitutePowerShellPlaceholders(String template) {
    Pattern placeholder = plainPlaceholderPattern();
    StringBuilder result = new StringBuilder();
    int copied = 0;
    for (PwshQuoteTracker.Range string : new PwshQuoteTracker(template).singleQuotedStrings()) {
      String content = template.substring(string.start() + 1, string.end());
      if (placeholder.matcher(content).find()) {
        result.append(substituteIn(template.substring(copied, string.start())));
        result.append(concatenation(content, placeholder));
        copied = string.end() + 1;
      }
    }
    return result.append(substituteIn(template.substring(copied))).toString();
  }

  /**
   * Rewrites the content of a single-quoted string as one parenthesised concatenation, a reference
   * per placeholder, so that each value expands whether PowerShell parses the command in argument
   * or in expression mode (RFC-OAEV-0020, EXP-001). The literal text between placeholders stays
   * single-quoted, doubled quotes included.
   */
  private String concatenation(String content, Pattern placeholder) {
    StringJoiner parts = new StringJoiner(" + ", "(", ")");
    Matcher matcher = placeholder.matcher(content);
    int literalStart = 0;
    while (matcher.find()) {
      parts.add("'" + content.substring(literalStart, matcher.start()) + "'");
      parts.add(reference(variablesByKey.get(matcher.group("key"))));
      literalStart = matcher.end();
    }
    parts.add("'" + content.substring(literalStart) + "'");
    return parts.toString();
  }

  private String substituteIn(String template) {
    Matcher matcher = placeholderPattern().matcher(template);
    StringBuilder result = new StringBuilder();
    ShQuoteTracker shQuotes = shell == ExecutorShell.SH ? new ShQuoteTracker(template) : null;
    CmdQuoteTracker cmdQuotes = shell == ExecutorShell.CMD ? new CmdQuoteTracker(template) : null;
    while (matcher.find()) {
      String substitution =
          switch (shell) {
            case SH -> shSubstitutionFor(matcher, shQuotes);
            case CMD -> cmdSubstitutionFor(matcher, cmdQuotes);
            default -> substitutionFor(matcher);
          };
      matcher.appendReplacement(result, Matcher.quoteReplacement(substitution));
    }
    matcher.appendTail(result);
    return result.toString();
  }

  /**
   * Matches any bound placeholder, and in binding mode the quotes directly wrapping it. Groups are
   * named rather than numbered: the two alternatives do not hold the same groups, and a numbering
   * that only lined up by accident would break silently the day one of them changes.
   */
  private Pattern placeholderPattern() {
    return shell.supportsBinding()
        ? Pattern.compile("(?<quote>['\"])?#\\{(?<key>" + boundKeys() + ")}\\k<quote>?")
        : plainPlaceholderPattern();
  }

  private Pattern plainPlaceholderPattern() {
    return Pattern.compile("#\\{(?<key>" + boundKeys() + ")}");
  }

  private String boundKeys() {
    return variablesByKey.keySet().stream().map(Pattern::quote).collect(Collectors.joining("|"));
  }

  private String substitutionFor(Matcher matcher) {
    String argumentKey = matcher.group("key");
    if (!shell.supportsBinding()) {
      return valuesByVariable.get(argumentKey);
    }
    String replacement = reference(variablesByKey.get(argumentKey));
    // The quote group is optional, so it is absent rather than empty when the placeholder is bare.
    String openingQuote = matcher.group("quote");
    if (openingQuote == null || openingQuote.isEmpty()) {
      return replacement;
    }
    // Only drop the quotes when they actually form a pair around the placeholder.
    return matcher.group().endsWith(openingQuote) ? replacement : openingQuote + replacement;
  }

  /**
   * Same as {@link #substitutionFor(Matcher)}, but aware of the pair of apostrophes the template
   * opened before the placeholder: {@code echo} prints the double quotes of a reference written
   * between them, so there the reference is written without. Everywhere else, including inside a
   * double-quoted string and after an apostrophe that closes no pair, the reference is the one
   * written before this change. Delayed expansion does not re-parse the value, so an operator in it
   * stays text (RFC-OAEV-0020, EXP-002).
   */
  private String cmdSubstitutionFor(Matcher matcher, CmdQuoteTracker quotes) {
    CmdQuoteTracker.State before = quotes.advanceTo(matcher.start());
    String openingQuote = matcher.group("quote");
    String variable = variablesByKey.get(matcher.group("key"));
    if (openingQuote == null) {
      String substitution =
          before == CmdQuoteTracker.State.APOSTROPHES
              ? delayedExpansion(variable)
              : substitutionFor(matcher);
      quotes.skipTo(matcher.end());
      return substitution;
    }
    boolean paired = matcher.group().endsWith(openingQuote);
    // The tracker reads the quote the pattern captured, which tells whether it opens a pair.
    CmdQuoteTracker.State after = quotes.advanceTo(matcher.start() + 1);
    boolean opensPair =
        "'".equals(openingQuote)
            && before == CmdQuoteTracker.State.OUTSIDE
            && after == CmdQuoteTracker.State.APOSTROPHES;
    String substitution =
        opensPair
            ? "'" + delayedExpansion(variable) + (paired ? "'" : "")
            : substitutionFor(matcher);
    if (paired) {
      quotes.skipTo(matcher.end() - 1);
      quotes.advanceTo(matcher.end());
    } else {
      quotes.skipTo(matcher.end());
    }
    return substitution;
  }

  /**
   * Same as {@link #substitutionFor(Matcher)}, but aware of the quotes the template opened before
   * the placeholder: a single-quoted reference would never expand, so the string is closed around
   * it. Apostrophes written directly against the placeholder are read through the tracker like any
   * other character, so {@code '#{a}'} renders {@code ''"$VAR"''}. A single-quoted string that the
   * template never closes is left to {@link #substitutionFor(Matcher)}: closing it here would
   * quietly repair a command the author wrote wrongly. The same holds after a {@code case} inside
   * {@code $(...)}, where the tracker can no longer tell the end of the substitution from the end
   * of a pattern.
   */
  private String shSubstitutionFor(Matcher matcher, ShQuoteTracker quotes) {
    ShQuoteTracker.State before = quotes.advanceTo(matcher.start());
    if (!quotes.isReliable()) {
      quotes.skipTo(matcher.end());
      return substitutionFor(matcher);
    }
    String openingQuote = matcher.group("quote");
    String reference = reference(variablesByKey.get(matcher.group("key")));
    boolean paired = openingQuote != null && matcher.group().endsWith(openingQuote);
    // Only a double quote can be dropped: an apostrophe is a delimiter the tracker must read.
    boolean droppableQuotes = paired && "\"".equals(openingQuote);
    // A backslash before the opening quote already consumed it: the quote is plain data.
    boolean escapedQuote = quotes.position() > matcher.start();
    if (droppableQuotes && !escapedQuote && before == ShQuoteTracker.State.UNQUOTED) {
      quotes.skipTo(matcher.end());
      return reference;
    }
    StringBuilder substitution = new StringBuilder();
    if (openingQuote != null) {
      substitution.append(openingQuote);
      quotes.advanceTo(matcher.start() + 1);
    }
    boolean closesInsideTemplate = paired && "'".equals(openingQuote);
    if (quotes.state() == ShQuoteTracker.State.SINGLE
        && !closesInsideTemplate
        && !quotes.closesSingleQuoteFrom(matcher.end())) {
      quotes.skipTo(matcher.end());
      return substitutionFor(matcher);
    }
    substitution.append(
        quotes.state() == ShQuoteTracker.State.SINGLE ? "'" + reference + "'" : reference);
    if (paired) {
      substitution.append(openingQuote);
      quotes.skipTo(matcher.end() - 1);
      quotes.advanceTo(matcher.end());
    } else {
      quotes.skipTo(matcher.end());
    }
    return substitution.toString();
  }

  // -- DECLARATIONS --

  private String buildPrologue() {
    StringBuilder prologue = new StringBuilder();
    valuesByVariable.forEach(
        (variable, value) -> prologue.append(declaration(variable, value)).append(separator()));
    return prologue.toString();
  }

  private String declaration(String variable, String value) {
    return switch (shell) {
      case SH -> variable + "=" + declaredValue(variable, value, CommandArgumentBinder::quoteSh);
      case POWERSHELL ->
          "$"
              + variable
              + " = "
              + declaredValue(variable, value, CommandArgumentBinder::quotePowerShell);
      case CMD ->
          "set \""
              + variable
              + "="
              + declaredValue(variable, value, CommandArgumentBinder::escapeCmd)
              + "\"";
      case NONE -> "";
    };
  }

  /**
   * Quotes the value; in an authored value, the environment variables are left out of the quotes so
   * that they expand.
   */
  private String declaredValue(String variable, String value, UnaryOperator<String> quote) {
    if (!authoredVariables.contains(variable)) {
      return quote.apply(value);
    }
    StringJoiner parts = new StringJoiner(shell.concatenation);
    Matcher environmentVariable = shell.environmentVariable.matcher(value);
    int literalStart = 0;
    while (environmentVariable.find()) {
      if (environmentVariable.start() > literalStart) {
        parts.add(quote.apply(value.substring(literalStart, environmentVariable.start())));
      }
      parts.add(shell.environmentVariableReference(environmentVariable));
      literalStart = environmentVariable.end();
    }
    if (literalStart < value.length() || parts.length() == 0) {
      parts.add(quote.apply(value.substring(literalStart)));
    }
    return parts.toString();
  }

  private String reference(String variable) {
    return switch (shell) {
      // Double quotes prevent word splitting and globbing; adjacent-string concatenation makes it
      // work even when the placeholder sits inside a wider double-quoted literal.
      case SH -> "\"$" + variable + "\"";
      // PowerShell never word-splits a variable, so a bare reference is both safe and composable.
      case POWERSHELL -> "${" + variable + "}";
      // Delayed expansion: the content of !VAR! is not re-parsed for metacharacters.
      case CMD -> "\"" + delayedExpansion(variable) + "\"";
      case NONE -> "";
    };
  }

  private static String delayedExpansion(String variable) {
    return "!" + variable + "!";
  }

  /** Statement separator: cmd is collapsed to a single line downstream, others stay multiline. */
  private String separator() {
    return shell == ExecutorShell.CMD ? " & " : "\n";
  }

  // -- ESCAPING --

  /**
   * Single quotes make the value fully literal in POSIX shells; {@code '} is the only escape. These
   * shells delimit strings with the ASCII apostrophe alone, so typographic quotes are plain data.
   */
  private static String quoteSh(String value) {
    return "'" + value.replace("'", "'\\''") + "'";
  }

  /**
   * Single-quoted PowerShell strings do not interpolate. Any of the {@link
   * #POWERSHELL_SINGLE_QUOTES} ends one, and two of them in a row read as one literal quote: the
   * second of the pair. Each is therefore doubled with itself, as PowerShell's own escaping does
   * ({@code CodeGeneration.EscapeSingleQuotedStringContent}), so the string carries the value
   * unchanged rather than normalized to the ASCII apostrophe.
   */
  private static String quotePowerShell(String value) {
    return "'" + POWERSHELL_SINGLE_QUOTES.matcher(value).replaceAll("$0$0") + "'";
  }

  /**
   * Escapes a value for {@code set "VAR=value"}. Inside the quoted form {@code & | < > ^ ( )} are
   * already literal; only percent expansion and delayed expansion need neutralising. A value that
   * cannot be carried by this form at all is refused earlier, see {@link
   * ExecutorShell#canRepresent(String)}. Line separators are already gone by then, removed for
   * every engine by {@link #sanitize(String)}. cmd delimits with the ASCII double quote alone, so
   * typographic quotes are plain data.
   */
  private static String escapeCmd(String value) {
    return value.replace("%", "%%").replace("!", "^^!");
  }

  /** Drops the characters listed on {@link #NUL_AND_CONTROL_CHARS}. */
  private static String sanitize(String value) {
    return NUL_AND_CONTROL_CHARS.matcher(value).replaceAll("");
  }

  // -- VARIABLE NAMING --

  private String allocateVariableName(String argumentKey) {
    String base =
        VARIABLE_PREFIX
            + NON_IDENTIFIER_CHARS.matcher(argumentKey).replaceAll("_").toUpperCase(Locale.ROOT);
    String candidate = base;
    int suffix = 1;
    // Two distinct keys can sanitize to the same identifier (e.g. "my-arg" and "my.arg").
    while (valuesByVariable.containsKey(candidate)) {
      candidate = base + "_" + suffix++;
    }
    return candidate;
  }
}
