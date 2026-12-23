package io.openaev.notification.engine;

import static io.openaev.utils.fixtures.NotifierFixture.templateValues;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayName("Notifier templates")
class NotificationTemplateTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  @Nested
  @DisplayName("Rendering")
  class Rendering {

    @Test
    @DisplayName("replaces each placeholder with its value")
    void given_placeholders_should_replaceEachWithItsValue() {
      // Arrange
      String template = "${notification_name} (${notification_type}) for ${user_name}";

      // Act
      String rendered = NotificationTemplate.renderText(template, templateValues("Daily", "Ada"));

      // Assert
      assertEquals("Daily (live) for Ada", rendered);
    }

    @Test
    @DisplayName("inserts a value as written, even when it looks like a placeholder")
    void given_valueLookingLikeAPlaceholder_should_insertItAsWritten() {
      // Arrange
      String template = "Hello ${user_name}";

      // Act
      String rendered =
          NotificationTemplate.renderText(template, templateValues("Daily", "Ada ${user_email}"));

      // Assert
      assertEquals("Hello Ada ${user_email}", rendered);
    }

    @Test
    @DisplayName("keeps any other text as written")
    void given_textBesidePlaceholders_should_keepItAsWritten() {
      // Arrange
      String template = "<#if x>${unknown} ${notification_name}</#if>";

      // Act
      String rendered = NotificationTemplate.renderText(template, templateValues("Daily", "Ada"));

      // Assert
      assertEquals("<#if x>${unknown} Daily</#if>", rendered);
    }

    @Test
    @DisplayName("keeps a subject on one line")
    void given_valueWithLineBreaks_should_renderTheTextOnOneLine() {
      // Act
      String rendered =
          NotificationTemplate.renderText(
              "[OpenAEV] ${notification_name}", templateValues("A\r\nB", "x"));

      // Assert
      assertEquals("[OpenAEV] A  B", rendered);
    }

    @Test
    @DisplayName("escapes values in an HTML body and renders the content as a list")
    void given_htmlBody_should_escapeValuesAndRenderTheContent() {
      // Arrange
      String template = "<h2>${notification_name}</h2><p>${user_name}</p>${content}";

      // Act
      String rendered =
          NotificationTemplate.renderHtml(template, templateValues("<b>Daily</b>", "Ada & Bob"));

      // Assert
      assertTrue(rendered.startsWith("<h2>&lt;b&gt;Daily&lt;/b&gt;</h2><p>Ada &amp; Bob</p>"));
      assertTrue(rendered.contains(">Scenarios</h4>"));
      assertTrue(rendered.contains(">[scenario] &lt;Q1&gt; created</li>"));
      assertFalse(rendered.contains("<Q1>"));
    }

    @Test
    @DisplayName("escapes values in a JSON body and renders the content as a JSON array")
    void given_jsonBody_should_escapeStringsAndRenderTheContentAsAnArray() throws Exception {
      // Arrange
      String template =
          "{\"name\": \"${notification_name}\", \"user\": \"${user_name}\", \"content\": ${content}}";

      // Act
      String rendered =
          NotificationTemplate.renderJson(
              template, templateValues("Say \"hi\"\n", "Ada\\Bob"), MAPPER);

      // Assert
      JsonNode json = MAPPER.readTree(rendered);
      assertEquals("Say \"hi\"\n", json.get("name").asText());
      assertEquals("Ada\\Bob", json.get("user").asText());
      assertEquals("Scenarios", json.get("content").get(0).get("title").asText());
      assertEquals(
          "[scenario] <Q1> created",
          json.get("content").get(0).get("events").get(0).get("message").asText());
    }
  }

  @Nested
  @DisplayName("Validation")
  class Validation {

    @Test
    @DisplayName("accepts text with the supported placeholders")
    void given_supportedPlaceholders_should_accept() {
      assertDoesNotThrow(
          () ->
              NotificationTemplate.validate(
                  "Body template",
                  "${notification_name} ${notification_type} ${platform_url} ${user_email}"
                      + " ${user_name} ${content}",
                  NotificationTemplate.MAX_BODY_LENGTH));
    }

    @Test
    @DisplayName("accepts an empty template, which selects the default one")
    void given_emptyTemplate_should_accept() {
      assertDoesNotThrow(
          () ->
              NotificationTemplate.validate(
                  "Body template", "", NotificationTemplate.MAX_BODY_LENGTH));
      assertDoesNotThrow(
          () ->
              NotificationTemplate.validate(
                  "Body template", null, NotificationTemplate.MAX_BODY_LENGTH));
    }

    @Test
    @DisplayName("rejects a placeholder that is not supported")
    void given_unsupportedPlaceholder_should_reject() {
      IllegalArgumentException error =
          assertThrows(
              IllegalArgumentException.class,
              () ->
                  NotificationTemplate.validate(
                      "Body template", "Hello ${user.name}", NotificationTemplate.MAX_BODY_LENGTH));
      assertTrue(error.getMessage().contains("${user.name}"));
      assertTrue(error.getMessage().contains("${notification_name}"));
    }

    @Test
    @DisplayName("echoes only the start of a long unsupported placeholder")
    void given_longUnsupportedPlaceholder_should_echoOnlyItsStart() {
      // Arrange
      String template = "${" + "x".repeat(10_000) + "}";

      // Act
      IllegalArgumentException error =
          assertThrows(
              IllegalArgumentException.class,
              () ->
                  NotificationTemplate.validate(
                      "Body template", template, NotificationTemplate.MAX_BODY_LENGTH));

      // Assert
      assertTrue(error.getMessage().length() < 500);
    }

    @Test
    @DisplayName("rejects template directives, which are not supported")
    void given_directive_should_reject() {
      for (String template :
          List.of("<#list content as g>${g}</#list>", "<@macro/>", "text </#if>")) {
        assertThrows(
            IllegalArgumentException.class,
            () ->
                NotificationTemplate.validate(
                    "Body template", template, NotificationTemplate.MAX_BODY_LENGTH),
            template);
      }
    }

    @Test
    @DisplayName("accepts an opening with no closing brace as plain text")
    void given_unterminatedPlaceholder_should_accept() {
      assertDoesNotThrow(
          () ->
              NotificationTemplate.validate(
                  "Body template", "cost: ${ each", NotificationTemplate.MAX_BODY_LENGTH));
    }

    @Test
    @DisplayName("reads a template full of unterminated openings only once")
    void given_manyUnterminatedOpenings_should_validateQuickly() {
      // A rescan from each opening takes seconds at this length, a single read a few milliseconds
      String template = "${".repeat(NotificationTemplate.MAX_BODY_LENGTH / 2);

      assertTimeoutPreemptively(
          Duration.ofSeconds(1),
          () ->
              NotificationTemplate.validate(
                  "Body template", template, NotificationTemplate.MAX_BODY_LENGTH));
    }

    @Test
    @DisplayName("rejects a template longer than the limit")
    void given_tooLongTemplate_should_reject() {
      String template = "x".repeat(NotificationTemplate.MAX_SUBJECT_LENGTH + 1);

      assertThrows(
          IllegalArgumentException.class,
          () ->
              NotificationTemplate.validate(
                  "Subject template", template, NotificationTemplate.MAX_SUBJECT_LENGTH));
    }
  }
}
