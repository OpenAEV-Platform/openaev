package io.openaev.api.xtmone;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.NullNode;
import io.openaev.aop.AccessControl;
import io.openaev.api.xtmone.dto.ChatbotAgentOutput;
import io.openaev.config.RequireTenantSelector;
import io.openaev.context.TxCtx;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.telemetry.metric_collectors.AiMetricCollector;
import io.openaev.xtmone.XtmOneClient;
import io.openaev.xtmone.XtmOneConfig;
import jakarta.servlet.http.HttpServletResponse;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@Slf4j
@RestController
@RequiredArgsConstructor
public class XtmOneChatApi extends RestBehavior {

  private static final String XTM_ONE_URI = "/api/xtmone";
  private static final Pattern FILE_ID_PATTERN =
      Pattern.compile(
          "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
  private static final Pattern CONVERSATION_ID_PATTERN = FILE_ID_PATTERN;
  private static final Pattern MESSAGE_ID_PATTERN = FILE_ID_PATTERN;

  /**
   * The id a chat panel names itself with ({@code X-Chat-Client-Id}, {@code client_id}): opaque,
   * random, bounded so it cannot carry anything else upstream.
   */
  private static final Pattern CLIENT_ID_PATTERN = Pattern.compile("^[A-Za-z0-9._:-]{1,128}$");

  private static final String REJECT_VERDICT = "reject";
  private static final Set<String> ALLOWED_VERDICTS =
      Set.of("approve", "approve_always", REJECT_VERDICT);
  private static final int MAX_DECISIONS_PER_REQUEST = 50;
  private static final int MAX_REJECTION_REASON_LENGTH = 2000;

  private static final Set<String> ALLOWED_RATINGS = Set.of("positive", "negative");
  private static final int MAX_FEEDBACK_COMMENT_LENGTH = 2000;

  /** What an answer can make besides a file, and the shape of a download format. */
  private static final Set<String> ARTIFACT_KINDS = Set.of("presentation", "report", "video");

  private static final Pattern ARTIFACT_FORMAT_PATTERN = Pattern.compile("^[a-z0-9_]{1,20}$");

  private final XtmOneClient client;
  private final XtmOneConfig config;
  private final AiMetricCollector aiMetricCollector;

  @GetMapping(XTM_ONE_URI + "/chat/agents")
  @Transactional(propagation = Propagation.NEVER)
  // skipRBAC: chat data lives in XTM One and is scoped there to the per-user JWT minted by
  // XtmOneClient. The EE gate matches the other chat endpoints.
  @AccessControl(skipRBAC = true, isEnterpriseEdition = true)
  public ResponseEntity<List<ChatbotAgentOutput>> listAgents(TxCtx ctx) {
    if (!config.isConfigured()) {
      return ResponseEntity.ok(List.of());
    }
    return ResponseEntity.ok(client.listChatAgents("global.assistant"));
  }

  @PostMapping(XTM_ONE_URI + "/chat/sessions")
  @Transactional(propagation = Propagation.NEVER)
  // skipRBAC: chat data lives in XTM One and is scoped there to the per-user JWT minted by
  // XtmOneClient. The EE gate matches the other chat endpoints.
  @AccessControl(skipRBAC = true, isEnterpriseEdition = true)
  public ResponseEntity<Map<String, Object>> createSession(
      TxCtx ctx, @RequestBody Map<String, Object> body) {
    if (!config.isConfigured()) {
      return ResponseEntity.badRequest().build();
    }
    String agentSlug = body.get("agent_slug") != null ? body.get("agent_slug").toString() : null;
    String conversationId =
        body.get("conversation_id") != null ? body.get("conversation_id").toString() : null;
    boolean supportsArtifacts = Boolean.TRUE.equals(body.get("supports_artifacts"));
    Map<String, Object> result =
        client.createChatSession(agentSlug, conversationId, supportsArtifacts);
    if (result == null) {
      return ResponseEntity.internalServerError().build();
    }
    return ResponseEntity.ok(result);
  }

  /** Lists past conversations for the chatbot history menu. */
  @GetMapping(XTM_ONE_URI + "/chat/sessions")
  @Transactional(propagation = Propagation.NEVER)
  // skipRBAC: chat data lives in XTM One and is scoped there to the per-user JWT minted by
  // XtmOneClient — there is no OpenAEV resource to check grants against. The EE gate matches the
  // Ariane feature gating (see AskArianeButton) and XtmOneProxyApi.
  @AccessControl(skipRBAC = true, isEnterpriseEdition = true)
  public ResponseEntity<Map<String, Object>> listSessions(TxCtx ctx) {
    if (!config.isConfigured()) {
      return ResponseEntity.ok(Map.of("conversations", List.of()));
    }
    Map<String, Object> result = client.listChatSessions();
    if (result == null) {
      // Degrade to an empty history instead of breaking the chat panel.
      return ResponseEntity.ok(Map.of("conversations", List.of()));
    }
    return ResponseEntity.ok(result);
  }

  /** Removes a conversation from the chatbot history menu (archived upstream). */
  @DeleteMapping(XTM_ONE_URI + "/chat/sessions/{conversationId}")
  @Transactional(propagation = Propagation.NEVER)
  // skipRBAC: see listSessions — per-user scoping is enforced upstream by the minted JWT.
  @AccessControl(skipRBAC = true, isEnterpriseEdition = true)
  public ResponseEntity<Void> deleteSession(TxCtx ctx, @PathVariable String conversationId) {
    if (!config.isConfigured()) {
      return ResponseEntity.badRequest().build();
    }
    if (conversationId == null || !CONVERSATION_ID_PATTERN.matcher(conversationId).matches()) {
      return ResponseEntity.badRequest().build();
    }
    if (!client.deleteChatSession(conversationId)) {
      return ResponseEntity.internalServerError().build();
    }
    return ResponseEntity.noContent().build();
  }

  /**
   * Mid-run steering: injects a user message into the running agent loop of the conversation.
   * Upstream status codes propagate as-is (e.g. 409 when no response is currently being generated)
   * — the chatbot rolls back its optimistic bubble on any non-2xx.
   */
  @PostMapping(XTM_ONE_URI + "/chat/messages/steer")
  @Transactional(propagation = Propagation.NEVER)
  // skipRBAC: see listSessions — per-user scoping is enforced upstream by the minted JWT.
  @AccessControl(skipRBAC = true, isEnterpriseEdition = true)
  public ResponseEntity<Map<String, Object>> steerMessage(
      TxCtx ctx,
      @RequestBody Map<String, Object> body,
      @RequestHeader(value = XtmOneClient.CHAT_CLIENT_ID_HEADER, required = false)
          String clientId) {
    if (!config.isConfigured()) {
      return ResponseEntity.badRequest().build();
    }
    String content = body.get("content") != null ? body.get("content").toString() : "";
    String conversationId =
        body.get("conversation_id") != null ? body.get("conversation_id").toString() : null;
    if (content.isBlank()
        || conversationId == null
        || !CONVERSATION_ID_PATTERN.matcher(conversationId).matches()) {
      return ResponseEntity.badRequest().build();
    }
    return ResponseEntity.ok(
        client.steerChatMessage(content, conversationId, validClientIdOrNull(clientId)));
  }

  /**
   * Stops the conversation's running turn. A refusal carries the upstream {@code detail}: the
   * chatbot shows it, or closes its stream when XTM One has no such route.
   */
  @PostMapping(XTM_ONE_URI + "/chat/messages/cancel")
  @Transactional(propagation = Propagation.NEVER)
  // skipRBAC: see listSessions - per-user scoping is enforced upstream by the minted JWT.
  @AccessControl(skipRBAC = true, isEnterpriseEdition = true)
  public ResponseEntity<Map<String, Object>> cancelTurn(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @RequestBody Map<String, Object> body,
      @RequestHeader(value = XtmOneClient.CHAT_CLIENT_ID_HEADER, required = false)
          String clientId) {
    if (!config.isConfigured()) {
      return ResponseEntity.badRequest().build();
    }
    String conversationId =
        body.get("conversation_id") != null ? body.get("conversation_id").toString() : null;
    if (conversationId == null || !CONVERSATION_ID_PATTERN.matcher(conversationId).matches()) {
      return ResponseEntity.badRequest().build();
    }
    boolean awaitingSend = Boolean.TRUE.equals(body.get("awaiting_send"));
    try {
      return ResponseEntity.accepted()
          .body(client.cancelChatTurn(conversationId, awaitingSend, validClientIdOrNull(clientId)));
    } catch (ResponseStatusException e) {
      String reason = e.getReason() != null ? e.getReason() : "";
      return ResponseEntity.status(e.getStatusCode()).body(Map.of("detail", reason));
    }
  }

  @PostMapping(XTM_ONE_URI + "/chat/messages/approve")
  @Transactional(propagation = Propagation.NEVER)
  // skipRBAC: see listSessions — per-user scoping is enforced upstream by the minted JWT.
  @AccessControl(skipRBAC = true, isEnterpriseEdition = true)
  public ResponseEntity<Map<String, Object>> approveToolCalls(
      TxCtx ctx,
      @RequestBody Map<String, Object> body,
      @RequestHeader(value = XtmOneClient.CHAT_CLIENT_ID_HEADER, required = false)
          String clientId) {
    if (!config.isConfigured()) {
      return ResponseEntity.badRequest().build();
    }
    String conversationId =
        body.get("conversation_id") != null ? body.get("conversation_id").toString() : null;
    if (conversationId == null || !CONVERSATION_ID_PATTERN.matcher(conversationId).matches()) {
      return ResponseEntity.badRequest().build();
    }
    if (!(body.get("decisions") instanceof List<?> rawDecisions) || rawDecisions.isEmpty()) {
      return ResponseEntity.badRequest().build();
    }
    if (rawDecisions.size() > MAX_DECISIONS_PER_REQUEST) {
      return ResponseEntity.badRequest().build();
    }
    List<Map<String, Object>> decisions = new ArrayList<>();
    for (Object raw : rawDecisions) {
      if (!(raw instanceof Map<?, ?> decision)) {
        return ResponseEntity.badRequest().build();
      }
      Object toolCallId = decision.get("tool_call_id");
      Object verdict = decision.get("decision");
      if (toolCallId == null || verdict == null) {
        return ResponseEntity.badRequest().build();
      }
      if (!ALLOWED_VERDICTS.contains(verdict.toString())) {
        return ResponseEntity.badRequest().build();
      }
      Map<String, Object> forwarded = new HashMap<>();
      forwarded.put("tool_call_id", toolCallId.toString());
      forwarded.put("decision", verdict.toString());
      Object reason = decision.get("rejection_reason");
      if (reason != null) {
        String reasonText = reason.toString();
        if (reasonText.length() > MAX_REJECTION_REASON_LENGTH) {
          return ResponseEntity.badRequest().build();
        }
        // Dropped rather than rejected: a stray reason beside an approval is still a valid
        // decision, and a 400 would lose a consent the reviewer did give.
        if (REJECT_VERDICT.equals(verdict.toString())) {
          forwarded.put("rejection_reason", reasonText);
        }
      }
      decisions.add(forwarded);
    }
    return ResponseEntity.ok(
        client.approveToolCalls(conversationId, decisions, validClientIdOrNull(clientId)));
  }

  /** Relays the conversation's event stream so the chatbot can finish turns it did not stream. */
  @GetMapping(
      path = XTM_ONE_URI + "/chat/conversations/{conversationId}/events",
      produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  @Transactional(propagation = Propagation.NEVER)
  // skipRBAC: see listSessions — per-user scoping is enforced upstream by the minted JWT.
  @AccessControl(skipRBAC = true, isEnterpriseEdition = true)
  public ResponseEntity<StreamingResponseBody> conversationEvents(
      TxCtx ctx,
      @PathVariable String conversationId,
      @RequestParam(name = "client_id") String clientId,
      HttpServletResponse response) {
    if (!config.isConfigured()) {
      return ResponseEntity.badRequest().build();
    }
    if (conversationId == null
        || !CONVERSATION_ID_PATTERN.matcher(conversationId).matches()
        || validClientIdOrNull(clientId) == null) {
      return ResponseEntity.badRequest().build();
    }
    StreamingResponseBody responseBody =
        outputStream -> {
          try {
            client.streamConversationEvents(
                conversationId, clientId, SseRelay.to(outputStream, response));
          } catch (ResponseStatusException e) {
            // The chatbot decides from the upstream status whether to stop or retry.
            if (!response.isCommitted()) {
              response.setStatus(e.getStatusCode().value());
            }
          }
        };
    return ResponseEntity.ok()
        .contentType(MediaType.TEXT_EVENT_STREAM)
        .header("Cache-Control", "no-cache")
        .header("X-Accel-Buffering", "no")
        .body(responseBody);
  }

  private static String validClientIdOrNull(String clientId) {
    return clientId != null && CLIENT_ID_PATTERN.matcher(clientId).matches() ? clientId : null;
  }

  @GetMapping(XTM_ONE_URI + "/chat/conversations/{conversationId}/pending-approvals")
  @Transactional(propagation = Propagation.NEVER)
  // skipRBAC: see listSessions — per-user scoping is enforced upstream by the minted JWT.
  @AccessControl(skipRBAC = true, isEnterpriseEdition = true)
  public ResponseEntity<Map<String, Object>> pendingApprovals(
      TxCtx ctx, @PathVariable String conversationId) {
    if (!config.isConfigured()) {
      return ResponseEntity.badRequest().build();
    }
    if (conversationId == null || !CONVERSATION_ID_PATTERN.matcher(conversationId).matches()) {
      return ResponseEntity.badRequest().build();
    }
    return ResponseEntity.ok(client.getPendingApprovals(conversationId));
  }

  /** The prompt library of the user's XTM One web chat, offered by the chatbot prompt picker. */
  @GetMapping(XTM_ONE_URI + "/chat/prompts")
  @Transactional(propagation = Propagation.NEVER)
  // skipRBAC: see listSessions - per-user scoping is enforced upstream by the minted JWT.
  @AccessControl(skipRBAC = true, isEnterpriseEdition = true)
  public ResponseEntity<Map<String, Object>> listPrompts(TxCtx ctx) {
    if (!config.isConfigured()) {
      return ResponseEntity.ok(Map.of("prompts", List.of()));
    }
    return ResponseEntity.ok(client.getChatPrompts());
  }

  /**
   * The user's agentic quota for the chatbot quota indicator: the XTM One payload as-is, or a JSON
   * {@code null} when there is nothing to show (the chatbot then hides the indicator).
   */
  @GetMapping(XTM_ONE_URI + "/chat/quota")
  @Transactional(propagation = Propagation.NEVER)
  // skipRBAC: see listSessions - per-user scoping is enforced upstream by the minted JWT.
  @AccessControl(skipRBAC = true, isEnterpriseEdition = true)
  public ResponseEntity<Object> getQuota(TxCtx ctx) {
    if (!config.isConfigured()) {
      return ResponseEntity.ok(NullNode.getInstance());
    }
    return ResponseEntity.ok(client.getChatQuota());
  }

  /** Rates an assistant message (thumbs up / down with an optional comment). */
  @PostMapping(XTM_ONE_URI + "/chat/conversations/{conversationId}/messages/{messageId}/feedback")
  @Transactional(propagation = Propagation.NEVER)
  // skipRBAC: see listSessions - per-user scoping is enforced upstream by the minted JWT.
  @AccessControl(skipRBAC = true, isEnterpriseEdition = true)
  public ResponseEntity<Map<String, Object>> submitMessageFeedback(
      TxCtx ctx,
      @PathVariable String conversationId,
      @PathVariable String messageId,
      @RequestBody Map<String, Object> body) {
    if (!config.isConfigured()) {
      return ResponseEntity.badRequest().build();
    }
    if (!isValidMessagePath(conversationId, messageId)) {
      return ResponseEntity.badRequest().build();
    }
    if (!(body.get("rating") instanceof String rating) || !ALLOWED_RATINGS.contains(rating)) {
      return ResponseEntity.badRequest().build();
    }
    String comment = null;
    Object rawComment = body.get("comment");
    if (rawComment != null) {
      // XTM One caps the comment in characters (code points), not UTF-16 units: a comment it
      // would store must not be refused here.
      if (!(rawComment instanceof String text)
          || text.codePointCount(0, text.length()) > MAX_FEEDBACK_COMMENT_LENGTH) {
        return ResponseEntity.badRequest().build();
      }
      comment = text;
    }
    return ResponseEntity.ok(
        client.submitMessageFeedback(conversationId, messageId, rating, comment));
  }

  /** Removes the user's rating of an assistant message. */
  @DeleteMapping(XTM_ONE_URI + "/chat/conversations/{conversationId}/messages/{messageId}/feedback")
  @Transactional(propagation = Propagation.NEVER)
  // skipRBAC: see listSessions - per-user scoping is enforced upstream by the minted JWT.
  @AccessControl(skipRBAC = true, isEnterpriseEdition = true)
  public ResponseEntity<Void> retractMessageFeedback(
      TxCtx ctx, @PathVariable String conversationId, @PathVariable String messageId) {
    if (!config.isConfigured()) {
      return ResponseEntity.badRequest().build();
    }
    if (!isValidMessagePath(conversationId, messageId)) {
      return ResponseEntity.badRequest().build();
    }
    client.retractMessageFeedback(conversationId, messageId);
    return ResponseEntity.noContent().build();
  }

  private static boolean isValidMessagePath(String conversationId, String messageId) {
    return conversationId != null
        && CONVERSATION_ID_PATTERN.matcher(conversationId).matches()
        && messageId != null
        && MESSAGE_ID_PATTERN.matcher(messageId).matches();
  }

  @PostMapping(path = XTM_ONE_URI + "/chat/messages", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  @Transactional(propagation = Propagation.NEVER)
  // skipRBAC: see listSessions — per-user scoping is enforced upstream by the minted JWT.
  @AccessControl(skipRBAC = true, isEnterpriseEdition = true)
  public ResponseEntity<StreamingResponseBody> sendMessage(
      TxCtx ctx,
      @RequestBody Map<String, Object> body,
      @RequestHeader(value = XtmOneClient.CHAT_CLIENT_ID_HEADER, required = false) String clientId,
      HttpServletResponse response) {
    if (!config.isConfigured()) {
      return ResponseEntity.badRequest().build();
    }
    // Telemetry: one chatbot message (attempts semantics, before the upstream call).
    aiMetricCollector.recordChatbotMessage();
    String content = body.get("content") != null ? body.get("content").toString() : "";
    String conversationId =
        body.get("conversation_id") != null ? body.get("conversation_id").toString() : null;
    String agentSlug = body.get("agent_slug") != null ? body.get("agent_slug").toString() : null;
    // Arbitrary host page/application context (e.g. current URL) forwarded so
    // the agent is aware of where the user is. Optional and flexible — only
    // passed upstream when present.
    @SuppressWarnings("unchecked")
    Map<String, Object> context =
        body.get("context") instanceof Map ? (Map<String, Object>) body.get("context") : null;
    boolean supportsToolApproval = Boolean.TRUE.equals(body.get("supports_tool_approval"));
    // The chatbot renders the decks, reports and videos of the answer itself.
    boolean supportsArtifacts = Boolean.TRUE.equals(body.get("supports_artifacts"));
    // The chatbot stops a turn through cancelTurn: a closed stream is then a lost connection.
    boolean supportsCancel = Boolean.TRUE.equals(body.get("supports_cancel"));
    String panelClientId = validClientIdOrNull(clientId);

    StreamingResponseBody responseBody =
        outputStream -> {
          try {
            client.streamChatMessage(
                content,
                conversationId,
                agentSlug,
                context,
                supportsToolApproval,
                supportsArtifacts,
                supportsCancel,
                panelClientId,
                SseRelay.to(outputStream, response));
          } catch (ResponseStatusException e) {
            String detail =
                e.getReason() != null && !e.getReason().isBlank()
                    ? e.getReason()
                    : "Unable to connect to the AI assistant. Please try again.";
            String errorContent =
                e.getStatusCode().value() == 429
                    ? "⚠️ **Quota exceeded** — " + detail
                    : "⚠️ **Error** — " + detail;
            outputStream.write(
                ("data: {\"type\":\"error\",\"content\":\"" + errorContent + "\"}\n\n")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            response.flushBuffer();
          } catch (Exception e) {
            log.warn("[XTM One Chat] Stream error, agent={}.", agentSlug, e);
            outputStream.write(
                ("data: "
                        + "{\"type\":\"error\",\"content\":\"Unable to connect to the AI assistant. Please try again.\"}"
                        + "\n\n")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            response.flushBuffer();
          }
        };

    return ResponseEntity.ok()
        .contentType(MediaType.TEXT_EVENT_STREAM)
        .header("Cache-Control", "no-cache")
        .header("X-Accel-Buffering", "no")
        .body(responseBody);
  }

  @PostMapping(path = XTM_ONE_URI + "/chat/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  @Transactional(propagation = Propagation.NEVER)
  // skipRBAC: chat data lives in XTM One and is scoped there to the per-user JWT minted by
  // XtmOneClient. The EE gate matches the other chat endpoints.
  @AccessControl(skipRBAC = true, isEnterpriseEdition = true)
  public ResponseEntity<Map<String, Object>> uploadFiles(
      TxCtx ctx,
      @RequestParam("conversation_id") String conversationId,
      MultipartHttpServletRequest request) {
    if (!config.isConfigured()) {
      return ResponseEntity.badRequest().build();
    }
    if (conversationId.isBlank()) {
      return ResponseEntity.badRequest().build();
    }
    List<MultipartFile> requestedFiles =
        request.getMultiFileMap().values().stream()
            .flatMap(List::stream)
            .filter(file -> file != null && !file.isEmpty())
            .toList();
    if (requestedFiles.isEmpty()) {
      return ResponseEntity.badRequest().build();
    }

    List<String> fileIds = new ArrayList<>();
    for (MultipartFile file : requestedFiles) {
      String fileId = client.uploadChatFile(conversationId, file);
      if (fileId != null && !fileId.isBlank()) {
        fileIds.add(fileId);
      }
    }

    if (fileIds.isEmpty()) {
      return ResponseEntity.internalServerError().build();
    }
    return ResponseEntity.ok(Map.of("file_ids", fileIds));
  }

  /**
   * Downloads an agent-generated file from XTM One.
   *
   * <p>The OpenAEV user is authenticated here (platform session + CSRF); the XTM One JWT is minted
   * server-side by {@link XtmOneClient#downloadChatFile}. The end user therefore never
   * authenticates to XTM One directly — the embedded chatbot points its download URL at this proxy
   * (relative to its {@code apiBaseUrl} of {@code /api/xtmone/chat}).
   */
  @GetMapping(XTM_ONE_URI + "/chat/files/{fileId}/download")
  @Transactional(propagation = Propagation.NEVER)
  // skipRBAC: chat data lives in XTM One and is scoped there to the per-user JWT minted by
  // XtmOneClient. The EE gate matches the other chat endpoints.
  @AccessControl(skipRBAC = true, isEnterpriseEdition = true)
  public ResponseEntity<byte[]> downloadFile(TxCtx ctx, @PathVariable String fileId) {
    if (!config.isConfigured()) {
      return ResponseEntity.badRequest().build();
    }
    if (fileId == null || !FILE_ID_PATTERN.matcher(fileId).matches()) {
      return ResponseEntity.badRequest().build();
    }

    XtmOneClient.DownloadedFile file = client.downloadChatFile(fileId);

    HttpHeaders headers = new HttpHeaders();
    headers.setContentType(parseContentType(file.contentType()));
    if (file.contentDisposition() != null && !file.contentDisposition().isBlank()) {
      headers.set(HttpHeaders.CONTENT_DISPOSITION, file.contentDisposition());
    }
    return new ResponseEntity<>(file.content(), headers, HttpStatus.OK);
  }

  /**
   * Describes a deck, report or video an answer made, as of now: the chatbot card follows a video
   * whose render was still running when the answer arrived.
   */
  @GetMapping(XTM_ONE_URI + "/chat/artifacts/{kind}/{artifactId}")
  @Transactional(propagation = Propagation.NEVER)
  // skipRBAC: see listSessions - per-user scoping is enforced upstream by the minted JWT.
  @AccessControl(skipRBAC = true, isEnterpriseEdition = true)
  public ResponseEntity<JsonNode> getArtifact(
      TxCtx ctx, @PathVariable String kind, @PathVariable String artifactId) {
    if (!config.isConfigured()) {
      return ResponseEntity.badRequest().build();
    }
    if (!isValidArtifact(kind, artifactId)) {
      return ResponseEntity.badRequest().build();
    }
    return ResponseEntity.ok(client.getChatArtifact(kind, artifactId));
  }

  /**
   * Downloads a deck (PDF, PowerPoint), a report (PDF) or a video (MP4) an answer made. Streamed
   * from XTM One with its content headers: a video can be large, and the user stays authenticated
   * to OpenAEV only, as for {@link #downloadFile}.
   */
  @PostMapping(XTM_ONE_URI + "/chat/artifacts/{kind}/{artifactId}/download")
  @Transactional(propagation = Propagation.NEVER)
  // skipRBAC: see listSessions - per-user scoping is enforced upstream by the minted JWT.
  @AccessControl(skipRBAC = true, isEnterpriseEdition = true)
  public void downloadArtifact(
      TxCtx ctx,
      @PathVariable String kind,
      @PathVariable String artifactId,
      @RequestBody Map<String, Object> body,
      HttpServletResponse response) {
    if (!config.isConfigured()
        || !isValidArtifact(kind, artifactId)
        || !(body.get("format") instanceof String format)
        || !ARTIFACT_FORMAT_PATTERN.matcher(format).matches()) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid artifact download");
    }
    client.downloadChatArtifact(
        kind,
        artifactId,
        format,
        (contentType, contentDisposition, contentLength, fileBody) -> {
          response.setStatus(HttpStatus.OK.value());
          response.setContentType(parseContentType(contentType).toString());
          if (contentDisposition != null && !contentDisposition.isBlank()) {
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, contentDisposition);
          }
          if (contentLength >= 0) {
            response.setContentLengthLong(contentLength);
          }
          response.setHeader(HttpHeaders.CACHE_CONTROL, "private, no-store");
          fileBody.transferTo(response.getOutputStream());
        });
  }

  private static boolean isValidArtifact(String kind, String artifactId) {
    return kind != null
        && ARTIFACT_KINDS.contains(kind)
        && artifactId != null
        && FILE_ID_PATTERN.matcher(artifactId).matches();
  }

  private MediaType parseContentType(String contentType) {
    if (contentType == null || contentType.isBlank()) {
      return MediaType.APPLICATION_OCTET_STREAM;
    }
    try {
      return MediaType.parseMediaType(contentType);
    } catch (Exception ignored) {
      return MediaType.APPLICATION_OCTET_STREAM;
    }
  }
}
