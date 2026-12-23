package io.openaev.notification.engine;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.io.JsonStringEncoder;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.web.util.HtmlUtils;

/**
 * Subject and body templates of email and webhook notifiers. A template is text with {@code
 * ${name}} placeholders, replaced in a single pass: inserted values are never read again, and any
 * other text is kept as written.
 */
public final class NotificationTemplate {

  public static final String NOTIFICATION_NAME = "notification_name";
  public static final String NOTIFICATION_TYPE = "notification_type";
  public static final String PLATFORM_URL = "platform_url";
  public static final String USER_EMAIL = "user_email";
  public static final String USER_NAME = "user_name";
  public static final String CONTENT = "content";

  /** The supported placeholders, in the order the validation message lists them. */
  public static final List<String> PLACEHOLDERS =
      List.of(NOTIFICATION_NAME, NOTIFICATION_TYPE, PLATFORM_URL, USER_EMAIL, USER_NAME, CONTENT);

  public static final int MAX_SUBJECT_LENGTH = 1_000;
  public static final int MAX_BODY_LENGTH = 100_000;

  private static final Pattern PLACEHOLDER =
      Pattern.compile("\\$\\{(" + String.join("|", PLACEHOLDERS) + ")}");
  // Also matches an unterminated opening, so that validation reads a template only once
  private static final Pattern ANY_PLACEHOLDER = Pattern.compile("\\$\\{[^}]*+(}|\\z)");
  private static final int MAX_ECHOED_LENGTH = 64;
  private static final Pattern DIRECTIVE = Pattern.compile("</?[#@]");

  private static final String GROUP_TITLE_HTML =
      "<h4 style=\"margin: 24px 0 8px; font-size: 16px; font-weight: 700\">%s</h4>";
  private static final String EVENT_LIST_HTML =
      "<ul style=\"margin: 0; padding-left: 20px\">%s</ul>";
  private static final String EVENT_HTML =
      "<li style=\"margin-bottom: 6px; font-size: 14px\">%s</li>";

  private NotificationTemplate() {}

  /** What a notification tells one recipient. */
  public record Values(
      String notificationName,
      String notificationType,
      String platformUrl,
      String userEmail,
      String userName,
      List<NotificationContent.Group> content) {}

  /**
   * Checks a template before it is saved.
   *
   * @throws IllegalArgumentException when it is longer than {@code maxLength}, holds a directive or
   *     uses a placeholder that is not supported
   */
  public static void validate(String field, String template, int maxLength) {
    if (template == null || template.isEmpty()) {
      return;
    }
    if (template.length() > maxLength) {
      throw new IllegalArgumentException(
          field + " must be at most " + maxLength + " characters long");
    }
    if (DIRECTIVE.matcher(template).find()) {
      throw new IllegalArgumentException(
          field
              + " cannot use template directives (<#...>, <@...>). Supported placeholders: "
              + supportedPlaceholders());
    }
    Matcher placeholder = ANY_PLACEHOLDER.matcher(template);
    while (placeholder.find()) {
      boolean terminated = !placeholder.group(1).isEmpty();
      if (terminated && !PLACEHOLDER.matcher(placeholder.group()).matches()) {
        throw new IllegalArgumentException(
            field
                + " uses "
                + shortened(placeholder.group())
                + ", which is not supported. Supported placeholders: "
                + supportedPlaceholders());
      }
    }
  }

  // Echoes at most a short prefix of what the user wrote
  private static String shortened(String text) {
    return text.length() <= MAX_ECHOED_LENGTH ? text : text.substring(0, MAX_ECHOED_LENGTH) + "...";
  }

  /** Renders plain text on one line, such as an email subject. */
  public static String renderText(String template, Values values) {
    UnaryOperator<String> oneLine = value -> value == null ? "" : value.replaceAll("[\\r\\n]", " ");
    String content =
        values.content().stream()
            .map(NotificationContent.Group::title)
            .collect(Collectors.joining(", "));
    return render(template, strings(values, oneLine, oneLine.apply(content)));
  }

  /** Renders an HTML email body: values are escaped and the content is an HTML list. */
  public static String renderHtml(String template, Values values) {
    UnaryOperator<String> escape = value -> value == null ? "" : HtmlUtils.htmlEscape(value);
    StringBuilder content = new StringBuilder();
    for (NotificationContent.Group group : values.content()) {
      content.append(GROUP_TITLE_HTML.formatted(escape.apply(group.title())));
      String events =
          group.events().stream()
              .map(event -> EVENT_HTML.formatted(escape.apply(event.message())))
              .collect(Collectors.joining());
      content.append(EVENT_LIST_HTML.formatted(events));
    }
    return render(template, strings(values, escape, content.toString()));
  }

  /**
   * Renders a JSON webhook body: values are escaped for use inside a JSON string, and the content
   * is a JSON array to insert as is.
   */
  public static String renderJson(String template, Values values, ObjectMapper mapper)
      throws JsonProcessingException {
    JsonStringEncoder encoder = JsonStringEncoder.getInstance();
    UnaryOperator<String> escape =
        value -> value == null ? "" : new String(encoder.quoteAsString(value));
    String content = mapper.writeValueAsString(NotificationContent.toContentJson(values.content()));
    return render(template, strings(values, escape, content));
  }

  private static Map<String, String> strings(
      Values values, UnaryOperator<String> encode, String content) {
    Map<String, String> strings = new LinkedHashMap<>();
    strings.put(NOTIFICATION_NAME, encode.apply(values.notificationName()));
    strings.put(NOTIFICATION_TYPE, encode.apply(values.notificationType()));
    strings.put(PLATFORM_URL, encode.apply(values.platformUrl()));
    strings.put(USER_EMAIL, encode.apply(values.userEmail()));
    strings.put(USER_NAME, encode.apply(values.userName()));
    strings.put(CONTENT, content);
    return strings;
  }

  private static String render(String template, Map<String, String> strings) {
    return PLACEHOLDER
        .matcher(template)
        .replaceAll(match -> Matcher.quoteReplacement(strings.get(match.group(1))));
  }

  private static String supportedPlaceholders() {
    return PLACEHOLDERS.stream().map(name -> "${" + name + "}").collect(Collectors.joining(", "));
  }
}
