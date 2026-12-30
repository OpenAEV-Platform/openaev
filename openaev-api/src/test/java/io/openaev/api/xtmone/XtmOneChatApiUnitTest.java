package io.openaev.api.xtmone;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.NullNode;
import io.openaev.context.TxCtx;
import io.openaev.telemetry.metric_collectors.AiMetricCollector;
import io.openaev.xtmone.XtmOneClient;
import io.openaev.xtmone.XtmOneConfig;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * Unit test for the {@code /api/xtmone/chat} proxy forwarding contract. For {@code /messages} it
 * executes the returned {@link StreamingResponseBody} so the controller body actually runs and we
 * can verify the arguments handed to {@link XtmOneClient#streamChatMessage}; the prompts, quota and
 * message feedback routes are checked for their validation and what they hand to the client. Pure
 * POJO (no Spring / async dispatch) to keep the contract check fast and deterministic.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("XTM One Chat API forwarding tests")
class XtmOneChatApiUnitTest {

  @Mock private XtmOneClient client;
  @Mock private XtmOneConfig config;
  @Mock private AiMetricCollector aiMetricCollector;
  @InjectMocks private XtmOneChatApi api;

  @Test
  @DisplayName("Given a context in the request body should forward it to streamChatMessage")
  void given_context_should_forwardToClient() throws Exception {
    // -- ARRANGE --
    when(config.isConfigured()).thenReturn(true);
    Map<String, Object> context = Map.of("url", "/dashboard/reports/1");
    Map<String, Object> body = new HashMap<>();
    body.put("content", "hello");
    body.put("agent_slug", "agent-1");
    body.put("context", context);

    // -- ACT --
    ResponseEntity<StreamingResponseBody> response =
        api.sendMessage(TxCtx.missing(), body, null, new MockHttpServletResponse());
    response.getBody().writeTo(new ByteArrayOutputStream());

    // -- ASSERT --
    verify(client)
        .streamChatMessage(
            eq("hello"),
            isNull(),
            eq("agent-1"),
            eq(context),
            eq(false),
            eq(false),
            eq(false),
            isNull(),
            any());
  }

  @Test
  @DisplayName("Given no context in the request body should forward a null context")
  void given_noContext_should_forwardNull() throws Exception {
    // -- ARRANGE --
    when(config.isConfigured()).thenReturn(true);
    Map<String, Object> body = new HashMap<>();
    body.put("content", "hello");
    body.put("agent_slug", "agent-1");

    // -- ACT --
    ResponseEntity<StreamingResponseBody> response =
        api.sendMessage(TxCtx.missing(), body, null, new MockHttpServletResponse());
    response.getBody().writeTo(new ByteArrayOutputStream());

    // -- ASSERT --
    verify(client)
        .streamChatMessage(
            eq("hello"),
            isNull(),
            eq("agent-1"),
            isNull(),
            eq(false),
            eq(false),
            eq(false),
            isNull(),
            any());
  }

  @Test
  @DisplayName("Given supports_tool_approval true should forward the declaration upstream")
  void given_supportsToolApproval_should_forwardTrue() throws Exception {
    // -- ARRANGE --
    when(config.isConfigured()).thenReturn(true);
    Map<String, Object> body = new HashMap<>();
    body.put("content", "hello");
    body.put("agent_slug", "agent-1");
    body.put("supports_tool_approval", true);

    // -- ACT --
    ResponseEntity<StreamingResponseBody> response =
        api.sendMessage(TxCtx.missing(), body, null, new MockHttpServletResponse());
    response.getBody().writeTo(new ByteArrayOutputStream());

    // -- ASSERT --
    verify(client)
        .streamChatMessage(
            eq("hello"),
            isNull(),
            eq("agent-1"),
            isNull(),
            eq(true),
            eq(false),
            eq(false),
            isNull(),
            any());
  }

  @Test
  @DisplayName("Given supports_tool_approval false should forward false")
  void given_supportsToolApprovalFalse_should_forwardFalse() throws Exception {
    // -- ARRANGE --
    when(config.isConfigured()).thenReturn(true);
    Map<String, Object> body = new HashMap<>();
    body.put("content", "hello");
    body.put("supports_tool_approval", false);

    // -- ACT --
    ResponseEntity<StreamingResponseBody> response =
        api.sendMessage(TxCtx.missing(), body, null, new MockHttpServletResponse());
    response.getBody().writeTo(new ByteArrayOutputStream());

    // -- ASSERT --
    verify(client)
        .streamChatMessage(
            eq("hello"),
            isNull(),
            isNull(),
            isNull(),
            eq(false),
            eq(false),
            eq(false),
            isNull(),
            any());
  }

  @Test
  @DisplayName("Given a non-boolean supports_tool_approval should not claim support")
  void given_nonBooleanSupportsToolApproval_should_forwardFalse() throws Exception {
    // -- ARRANGE --
    when(config.isConfigured()).thenReturn(true);
    Map<String, Object> body = new HashMap<>();
    body.put("content", "hello");
    body.put("supports_tool_approval", "true");

    // -- ACT --
    ResponseEntity<StreamingResponseBody> response =
        api.sendMessage(TxCtx.missing(), body, null, new MockHttpServletResponse());
    response.getBody().writeTo(new ByteArrayOutputStream());

    // -- ASSERT --
    verify(client)
        .streamChatMessage(
            eq("hello"),
            isNull(),
            isNull(),
            isNull(),
            eq(false),
            eq(false),
            eq(false),
            isNull(),
            any());
  }

  @Nested
  @DisplayName("Prompts and quota")
  class PromptsAndQuota {

    @Test
    @DisplayName("Given XTM One not configured should answer an empty prompt list")
    void given_notConfigured_should_answerNoPrompts() {
      when(config.isConfigured()).thenReturn(false);

      ResponseEntity<Map<String, Object>> response = api.listPrompts(TxCtx.missing());

      assertEquals(Map.of("prompts", List.of()), response.getBody());
      verifyNoInteractions(client);
    }

    @Test
    @DisplayName("Given XTM One configured should relay the prompts")
    void given_configured_should_relayPrompts() {
      when(config.isConfigured()).thenReturn(true);
      Map<String, Object> payload = Map.of("prompts", List.of(Map.of("id", "p-1")));
      when(client.getChatPrompts()).thenReturn(payload);

      ResponseEntity<Map<String, Object>> response = api.listPrompts(TxCtx.missing());

      assertEquals(payload, response.getBody());
    }

    @Test
    @DisplayName("Given XTM One not configured should answer a null quota")
    void given_notConfigured_should_answerNullQuota() {
      when(config.isConfigured()).thenReturn(false);

      ResponseEntity<Object> response = api.getQuota(TxCtx.missing());

      assertEquals(NullNode.getInstance(), response.getBody());
      verifyNoInteractions(client);
    }

    @Test
    @DisplayName("Given XTM One configured should relay the quota")
    void given_configured_should_relayQuota() {
      when(config.isConfigured()).thenReturn(true);
      JsonNode quota = JsonNodeFactory.instance.objectNode().put("used", 3);
      when(client.getChatQuota()).thenReturn(quota);

      ResponseEntity<Object> response = api.getQuota(TxCtx.missing());

      assertEquals(quota, response.getBody());
    }
  }

  @Nested
  @DisplayName("Message feedback")
  class MessageFeedback {

    private static final String CONVERSATION_ID = "11111111-1111-1111-1111-111111111111";
    private static final String MESSAGE_ID = "22222222-2222-2222-2222-222222222222";

    private static Stream<Arguments> invalidPaths() {
      return Stream.of(
          Arguments.of("not-a-uuid", MESSAGE_ID),
          Arguments.of(CONVERSATION_ID, "not-a-uuid"),
          Arguments.of(CONVERSATION_ID, "../" + MESSAGE_ID));
    }

    private static Stream<Arguments> invalidBodies() {
      return Stream.of(
          Arguments.of(Map.of()),
          Arguments.of(Map.of("rating", "Positive")),
          Arguments.of(Map.of("rating", 1)),
          Arguments.of(Map.of("rating", "positive", "comment", 42)),
          Arguments.of(Map.of("rating", "negative", "comment", "x".repeat(2001))));
    }

    @Test
    @DisplayName("Given XTM One not configured should refuse a rating")
    void given_notConfigured_should_refuseRating() {
      when(config.isConfigured()).thenReturn(false);

      ResponseEntity<Map<String, Object>> response =
          api.submitMessageFeedback(
              TxCtx.missing(), CONVERSATION_ID, MESSAGE_ID, Map.of("rating", "positive"));

      assertEquals(400, response.getStatusCode().value());
      verifyNoInteractions(client);
    }

    @ParameterizedTest
    @MethodSource("invalidPaths")
    @DisplayName("Given a malformed conversation or message id should refuse without forwarding")
    void given_malformedIds_should_refuse(String conversationId, String messageId) {
      when(config.isConfigured()).thenReturn(true);

      ResponseEntity<Map<String, Object>> post =
          api.submitMessageFeedback(
              TxCtx.missing(), conversationId, messageId, Map.of("rating", "positive"));
      ResponseEntity<Void> delete =
          api.retractMessageFeedback(TxCtx.missing(), conversationId, messageId);

      assertEquals(400, post.getStatusCode().value());
      assertEquals(400, delete.getStatusCode().value());
      verifyNoInteractions(client);
    }

    @ParameterizedTest
    @MethodSource("invalidBodies")
    @DisplayName("Given an invalid rating or comment should refuse without forwarding")
    void given_invalidBody_should_refuse(Map<String, Object> body) {
      when(config.isConfigured()).thenReturn(true);

      ResponseEntity<Map<String, Object>> response =
          api.submitMessageFeedback(TxCtx.missing(), CONVERSATION_ID, MESSAGE_ID, body);

      assertEquals(400, response.getStatusCode().value());
      verifyNoInteractions(client);
    }

    @Test
    @DisplayName("Given a valid rating should forward it and relay the stored rating")
    void given_validRating_should_forward() {
      when(config.isConfigured()).thenReturn(true);
      Map<String, Object> stored = Map.of("rating", "negative", "comment", "Wrong CVE");
      when(client.submitMessageFeedback(CONVERSATION_ID, MESSAGE_ID, "negative", "Wrong CVE"))
          .thenReturn(stored);

      ResponseEntity<Map<String, Object>> response =
          api.submitMessageFeedback(
              TxCtx.missing(),
              CONVERSATION_ID,
              MESSAGE_ID,
              Map.of("rating", "negative", "comment", "Wrong CVE"));

      assertEquals(200, response.getStatusCode().value());
      assertEquals(stored, response.getBody());
    }

    @Test
    @DisplayName("Given no comment should forward a null comment")
    void given_noComment_should_forwardNullComment() {
      when(config.isConfigured()).thenReturn(true);

      api.submitMessageFeedback(
          TxCtx.missing(), CONVERSATION_ID, MESSAGE_ID, Map.of("rating", "positive"));

      verify(client)
          .submitMessageFeedback(eq(CONVERSATION_ID), eq(MESSAGE_ID), eq("positive"), isNull());
    }

    @Test
    @DisplayName("Given a comment of 2000 characters beyond the BMP should forward it")
    void given_maxLengthCommentInCodePoints_should_forward() {
      // XTM One counts characters, not UTF-16 units: 2000 emoji are 4000 Java chars.
      when(config.isConfigured()).thenReturn(true);
      String comment = "\uD83D\uDE00".repeat(2000);

      ResponseEntity<Map<String, Object>> response =
          api.submitMessageFeedback(
              TxCtx.missing(),
              CONVERSATION_ID,
              MESSAGE_ID,
              Map.of("rating", "positive", "comment", comment));

      assertEquals(200, response.getStatusCode().value());
      verify(client).submitMessageFeedback(CONVERSATION_ID, MESSAGE_ID, "positive", comment);
    }

    @Test
    @DisplayName("Given XTM One not configured should refuse a retraction")
    void given_notConfigured_should_refuseRetraction() {
      when(config.isConfigured()).thenReturn(false);

      ResponseEntity<Void> response =
          api.retractMessageFeedback(TxCtx.missing(), CONVERSATION_ID, MESSAGE_ID);

      assertEquals(400, response.getStatusCode().value());
      verifyNoInteractions(client);
    }

    @Test
    @DisplayName("Given valid ids should retract the rating and answer 204")
    void given_validIds_should_retractAndAnswerNoContent() {
      when(config.isConfigured()).thenReturn(true);

      ResponseEntity<Void> response =
          api.retractMessageFeedback(TxCtx.missing(), CONVERSATION_ID, MESSAGE_ID);

      assertEquals(204, response.getStatusCode().value());
      verify(client).retractMessageFeedback(CONVERSATION_ID, MESSAGE_ID);
    }
  }

  @Nested
  @DisplayName("Decks, reports and videos an answer made")
  class Artifacts {

    private static final String CONVERSATION_ID = "11111111-1111-1111-1111-111111111111";
    private static final String ARTIFACT_ID = "33333333-3333-4333-8333-333333333333";

    @Test
    @DisplayName("Given supports_artifacts true should forward the declaration with the message")
    void given_supportsArtifacts_should_forwardTrue() throws Exception {
      when(config.isConfigured()).thenReturn(true);
      Map<String, Object> body = new HashMap<>();
      body.put("content", "a deck please");
      body.put("supports_artifacts", true);

      ResponseEntity<StreamingResponseBody> response =
          api.sendMessage(TxCtx.missing(), body, null, new MockHttpServletResponse());
      response.getBody().writeTo(new ByteArrayOutputStream());

      verify(client)
          .streamChatMessage(
              eq("a deck please"),
              isNull(),
              isNull(),
              isNull(),
              eq(false),
              eq(true),
              eq(false),
              isNull(),
              any());
    }

    @Test
    @DisplayName("Given supports_artifacts on a session restore should forward it")
    void given_supportsArtifactsOnRestore_should_forwardIt() {
      when(config.isConfigured()).thenReturn(true);
      when(client.createChatSession("agent-1", CONVERSATION_ID, true))
          .thenReturn(Map.of("conversation_id", CONVERSATION_ID));

      ResponseEntity<Map<String, Object>> response =
          api.createSession(
              TxCtx.missing(),
              Map.of(
                  "agent_slug",
                  "agent-1",
                  "conversation_id",
                  CONVERSATION_ID,
                  "supports_artifacts",
                  true));

      assertEquals(200, response.getStatusCode().value());
      verify(client).createChatSession("agent-1", CONVERSATION_ID, true);
    }

    @Test
    @DisplayName("Given an unknown kind or a non-UUID id should refuse without calling XTM One")
    void given_invalidArtifact_should_refuse() {
      when(config.isConfigured()).thenReturn(true);

      assertEquals(
          400,
          api.getArtifact(TxCtx.missing(), "spreadsheet", ARTIFACT_ID).getStatusCode().value());
      assertEquals(
          400, api.getArtifact(TxCtx.missing(), "report", "../settings").getStatusCode().value());
      verifyNoInteractions(client);
    }

    @Test
    @DisplayName("Given a valid artifact should return the descriptor XTM One answers")
    void given_validArtifact_should_returnDescriptor() {
      when(config.isConfigured()).thenReturn(true);
      JsonNode descriptor = JsonNodeFactory.instance.objectNode().put("kind", "video");
      when(client.getChatArtifact("video", ARTIFACT_ID)).thenReturn(descriptor);

      ResponseEntity<JsonNode> response = api.getArtifact(TxCtx.missing(), "video", ARTIFACT_ID);

      assertEquals(200, response.getStatusCode().value());
      assertEquals(descriptor, response.getBody());
    }

    @Test
    @DisplayName("Given an odd format should refuse the download without calling XTM One")
    void given_invalidFormat_should_refuseDownload() {
      when(config.isConfigured()).thenReturn(true);
      MockHttpServletResponse servletResponse = new MockHttpServletResponse();

      ResponseStatusException refused =
          assertThrows(
              ResponseStatusException.class,
              () ->
                  api.downloadArtifact(
                      TxCtx.missing(),
                      "report",
                      ARTIFACT_ID,
                      Map.of("format", "../pdf"),
                      servletResponse));

      assertEquals(400, refused.getStatusCode().value());
      verifyNoInteractions(client);
    }

    @Test
    @DisplayName("Given a valid download should stream the file with its content headers")
    void given_validDownload_should_streamTheFile() throws Exception {
      when(config.isConfigured()).thenReturn(true);
      byte[] pdf = "%PDF-1.7".getBytes(StandardCharsets.UTF_8);
      doAnswer(
              invocation -> {
                XtmOneClient.ArtifactSink sink = invocation.getArgument(3);
                sink.accept(
                    "application/pdf",
                    "attachment; filename=\"Q3 readout.pdf\"",
                    pdf.length,
                    new ByteArrayInputStream(pdf));
                return null;
              })
          .when(client)
          .downloadChatArtifact(eq("report"), eq(ARTIFACT_ID), eq("pdf"), any());
      MockHttpServletResponse servletResponse = new MockHttpServletResponse();

      api.downloadArtifact(
          TxCtx.missing(), "report", ARTIFACT_ID, Map.of("format", "pdf"), servletResponse);

      assertEquals(200, servletResponse.getStatus());
      assertEquals("application/pdf", servletResponse.getContentType());
      assertEquals(
          "attachment; filename=\"Q3 readout.pdf\"",
          servletResponse.getHeader(HttpHeaders.CONTENT_DISPOSITION));
      assertEquals(pdf.length, servletResponse.getContentLengthLong());
      assertEquals("private, no-store", servletResponse.getHeader(HttpHeaders.CACHE_CONTROL));
      assertArrayEquals(pdf, servletResponse.getContentAsByteArray());
    }
  }

  @Nested
  @DisplayName("Conversation events and the panel's client id")
  class ConversationEvents {

    private static final String CONVERSATION_ID = "0b6c1f8e-4f5a-4d3b-9c2e-1a2b3c4d5e6f";
    private static final String CLIENT_ID = "panel-3f2a9c";

    @Test
    @DisplayName("Given a valid request should stream the upstream events through unbuffered")
    void given_validRequest_should_streamEvents() throws Exception {
      // -- ARRANGE --
      when(config.isConfigured()).thenReturn(true);
      byte[] frames =
          ": keepalive\n\ndata: {\"type\":\"thinking\",\"turn_id\":\"t1\"}\n\n"
              .getBytes(StandardCharsets.UTF_8);
      doAnswer(
              invocation -> {
                XtmOneClient.StreamConsumer consumer = invocation.getArgument(2);
                consumer.accept(new ByteArrayInputStream(frames));
                return null;
              })
          .when(client)
          .streamConversationEvents(eq(CONVERSATION_ID), eq(CLIENT_ID), any());
      MockHttpServletResponse servletResponse = new MockHttpServletResponse();

      // -- ACT --
      ResponseEntity<StreamingResponseBody> response =
          api.conversationEvents(TxCtx.missing(), CONVERSATION_ID, CLIENT_ID, servletResponse);
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      response.getBody().writeTo(out);

      // -- ASSERT --
      assertEquals(200, response.getStatusCode().value());
      assertEquals("no", response.getHeaders().getFirst("X-Accel-Buffering"));
      assertEquals("no-cache", response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL));
      assertArrayEquals(frames, out.toByteArray());
    }

    @Test
    @DisplayName("Given upstream answers 404 should hand the status to the chatbot")
    void given_upstreamNotFound_should_setStatus() throws Exception {
      // -- ARRANGE --
      when(config.isConfigured()).thenReturn(true);
      doAnswer(
              invocation -> {
                throw new ResponseStatusException(
                    org.springframework.http.HttpStatus.NOT_FOUND, "not found");
              })
          .when(client)
          .streamConversationEvents(eq(CONVERSATION_ID), eq(CLIENT_ID), any());
      MockHttpServletResponse servletResponse = new MockHttpServletResponse();

      // -- ACT --
      ResponseEntity<StreamingResponseBody> response =
          api.conversationEvents(TxCtx.missing(), CONVERSATION_ID, CLIENT_ID, servletResponse);
      response.getBody().writeTo(new ByteArrayOutputStream());

      // -- ASSERT --
      assertEquals(404, servletResponse.getStatus());
    }

    static Stream<Arguments> invalidRequests() {
      return Stream.of(
          Arguments.of("not-a-uuid", CLIENT_ID),
          Arguments.of(CONVERSATION_ID, ""),
          Arguments.of(CONVERSATION_ID, "bad id\r\nX-Injected: 1"),
          Arguments.of(CONVERSATION_ID, "x".repeat(129)));
    }

    @ParameterizedTest
    @MethodSource("invalidRequests")
    @DisplayName("Given an invalid conversation or client id should answer 400 without a call")
    void given_invalidIds_should_answer400(String conversationId, String clientId) {
      // -- ARRANGE --
      when(config.isConfigured()).thenReturn(true);

      // -- ACT --
      ResponseEntity<StreamingResponseBody> response =
          api.conversationEvents(
              TxCtx.missing(), conversationId, clientId, new MockHttpServletResponse());

      // -- ASSERT --
      assertEquals(400, response.getStatusCode().value());
      verifyNoInteractions(client);
    }

    @Test
    @DisplayName("Given X-Chat-Client-Id on a send should forward it upstream")
    void given_clientIdOnSend_should_forwardIt() throws Exception {
      // -- ARRANGE --
      when(config.isConfigured()).thenReturn(true);
      Map<String, Object> body = new HashMap<>();
      body.put("content", "hello");

      // -- ACT --
      ResponseEntity<StreamingResponseBody> response =
          api.sendMessage(TxCtx.missing(), body, CLIENT_ID, new MockHttpServletResponse());
      response.getBody().writeTo(new ByteArrayOutputStream());

      // -- ASSERT --
      verify(client)
          .streamChatMessage(
              eq("hello"),
              isNull(),
              isNull(),
              isNull(),
              eq(false),
              eq(false),
              eq(false),
              eq(CLIENT_ID),
              any());
    }

    @Test
    @DisplayName("Given a malformed X-Chat-Client-Id on a send should drop it")
    void given_malformedClientIdOnSend_should_dropIt() throws Exception {
      // -- ARRANGE --
      when(config.isConfigured()).thenReturn(true);
      Map<String, Object> body = new HashMap<>();
      body.put("content", "hello");

      // -- ACT --
      ResponseEntity<StreamingResponseBody> response =
          api.sendMessage(TxCtx.missing(), body, "bad id", new MockHttpServletResponse());
      response.getBody().writeTo(new ByteArrayOutputStream());

      // -- ASSERT --
      verify(client)
          .streamChatMessage(
              eq("hello"),
              isNull(),
              isNull(),
              isNull(),
              eq(false),
              eq(false),
              eq(false),
              isNull(),
              any());
    }

    @Test
    @DisplayName("Given supports_cancel on a send should forward the declaration upstream")
    void given_supportsCancelOnSend_should_forwardIt() throws Exception {
      // -- ARRANGE --
      when(config.isConfigured()).thenReturn(true);
      Map<String, Object> body = new HashMap<>();
      body.put("content", "hello");
      body.put("supports_cancel", true);

      // -- ACT --
      ResponseEntity<StreamingResponseBody> response =
          api.sendMessage(TxCtx.missing(), body, CLIENT_ID, new MockHttpServletResponse());
      response.getBody().writeTo(new ByteArrayOutputStream());

      // -- ASSERT --
      verify(client)
          .streamChatMessage(
              eq("hello"),
              isNull(),
              isNull(),
              isNull(),
              eq(false),
              eq(false),
              eq(true),
              eq(CLIENT_ID),
              any());
    }

    @Test
    @DisplayName("Given a Stop should forward it with its client id and answer 202")
    void given_cancel_should_forwardItAndAnswer202() {
      // -- ARRANGE --
      when(config.isConfigured()).thenReturn(true);
      when(client.cancelChatTurn(CONVERSATION_ID, true, CLIENT_ID))
          .thenReturn(Map.of("turn", "none"));

      // -- ACT --
      ResponseEntity<Map<String, Object>> response =
          api.cancelTurn(
              TxCtx.missing(),
              Map.of("conversation_id", CONVERSATION_ID, "awaiting_send", true),
              CLIENT_ID);

      // -- ASSERT --
      assertEquals(202, response.getStatusCode().value());
      assertEquals("none", response.getBody().get("turn"));
    }

    @ParameterizedTest(name = "Given XTM One refuses with 404 {0} should hand that detail on")
    @ValueSource(strings = {"Not Found", "Conversation not found"})
    void given_refusedCancel_should_keepStatusAndDetail(String detail) {
      // -- ARRANGE --
      when(config.isConfigured()).thenReturn(true);
      when(client.cancelChatTurn(CONVERSATION_ID, false, null))
          .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, detail));

      // -- ACT --
      ResponseEntity<Map<String, Object>> response =
          api.cancelTurn(
              TxCtx.missing(), Map.of("conversation_id", CONVERSATION_ID), "bad client id");

      // -- ASSERT --
      assertEquals(404, response.getStatusCode().value());
      assertEquals(detail, response.getBody().get("detail"));
    }

    @Test
    @DisplayName("Given a non-UUID conversation id on a Stop should answer 400 without a call")
    void given_cancelOfInvalidConversation_should_answer400() {
      // -- ARRANGE --
      when(config.isConfigured()).thenReturn(true);

      // -- ACT --
      ResponseEntity<Map<String, Object>> response =
          api.cancelTurn(TxCtx.missing(), Map.of("conversation_id", "not-a-uuid"), CLIENT_ID);

      // -- ASSERT --
      assertEquals(400, response.getStatusCode().value());
      verifyNoInteractions(client);
    }

    @Test
    @DisplayName("Given no conversation id on a Stop should answer 400 without a call")
    void given_cancelWithoutConversation_should_answer400() {
      // -- ARRANGE --
      when(config.isConfigured()).thenReturn(true);

      // -- ACT --
      ResponseEntity<Map<String, Object>> response =
          api.cancelTurn(TxCtx.missing(), Map.of("awaiting_send", true), CLIENT_ID);

      // -- ASSERT --
      assertEquals(400, response.getStatusCode().value());
      verifyNoInteractions(client);
    }

    @Test
    @DisplayName("Given XTM One not configured should refuse a Stop without a call")
    void given_notConfigured_should_refuseCancel() {
      // -- ARRANGE --
      when(config.isConfigured()).thenReturn(false);

      // -- ACT --
      ResponseEntity<Map<String, Object>> response =
          api.cancelTurn(TxCtx.missing(), Map.of("conversation_id", CONVERSATION_ID), CLIENT_ID);

      // -- ASSERT --
      assertEquals(400, response.getStatusCode().value());
      verifyNoInteractions(client);
    }

    @Test
    @DisplayName("Given XTM One refuses a Stop without a reason should answer an empty detail")
    void given_refusedCancelWithoutReason_should_answerEmptyDetail() {
      // -- ARRANGE --
      when(config.isConfigured()).thenReturn(true);
      when(client.cancelChatTurn(CONVERSATION_ID, false, CLIENT_ID))
          .thenThrow(new ResponseStatusException(HttpStatus.CONFLICT));

      // -- ACT --
      ResponseEntity<Map<String, Object>> response =
          api.cancelTurn(TxCtx.missing(), Map.of("conversation_id", CONVERSATION_ID), CLIENT_ID);

      // -- ASSERT --
      assertEquals(409, response.getStatusCode().value());
      assertEquals("", response.getBody().get("detail"));
    }

    @Test
    @DisplayName("Given X-Chat-Client-Id on a steer should forward it upstream")
    void given_clientIdOnSteer_should_forwardIt() {
      // -- ARRANGE --
      when(config.isConfigured()).thenReturn(true);
      when(client.steerChatMessage("hello", CONVERSATION_ID, CLIENT_ID))
          .thenReturn(Map.of("status", "queued"));

      // -- ACT --
      ResponseEntity<Map<String, Object>> response =
          api.steerMessage(
              TxCtx.missing(),
              Map.of("content", "hello", "conversation_id", CONVERSATION_ID),
              CLIENT_ID);

      // -- ASSERT --
      assertEquals("queued", response.getBody().get("status"));
    }

    @Test
    @DisplayName("Given X-Chat-Client-Id on an approval should forward it upstream")
    void given_clientIdOnApprove_should_forwardIt() {
      // -- ARRANGE --
      when(config.isConfigured()).thenReturn(true);
      Map<String, Object> body =
          Map.of(
              "conversation_id",
              CONVERSATION_ID,
              "decisions",
              List.of(Map.of("tool_call_id", "toolu_1", "decision", "approve")));

      // -- ACT --
      api.approveToolCalls(TxCtx.missing(), body, CLIENT_ID);

      // -- ASSERT --
      verify(client)
          .approveToolCalls(
              eq(CONVERSATION_ID),
              eq(List.of(Map.of("tool_call_id", "toolu_1", "decision", "approve"))),
              eq(CLIENT_ID));
    }
  }
}
