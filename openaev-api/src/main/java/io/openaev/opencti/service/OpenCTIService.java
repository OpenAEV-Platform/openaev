package io.openaev.opencti.service;

import static io.openaev.database.model.ExecutionTrace.getNewErrorTrace;
import static io.openaev.database.model.ExecutionTrace.getNewSuccessTrace;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.opencti.client.OpenCTIClient;
import io.openaev.opencti.client.mutations.*;
import io.openaev.opencti.client.response.Response;
import io.openaev.opencti.client.response.ResponseFile;
import io.openaev.opencti.client.response.fields.Error;
import io.openaev.opencti.config.OpenCTIConfig;
import io.openaev.opencti.config.XtmConfig;
import io.openaev.opencti.connectors.ConnectorBase;
import io.openaev.opencti.connectors.service.OpenCTIConnectorPrivilegeService;
import io.openaev.opencti.errors.ConnectorError;
import io.openaev.rest.document.DocumentService;
import io.openaev.rest.document.form.DocumentCreateInput;
import io.openaev.rest.tag.TagService;
import io.openaev.rest.tag.form.TagCreateInput;
import io.openaev.stix.objects.Bundle;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.hc.core5.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
@Slf4j
@RequiredArgsConstructor
public class OpenCTIService {
  private final XtmConfig xtmConfig;
  private final OpenCTIClient openCTIClient;
  private final ObjectMapper mapper;
  private final OpenCTIConnectorPrivilegeService openCTIConnectorPrivilegeService;
  private final TagService tagService;
  private final DocumentService documentService;
  private final OpenCTILinkMonitor linkMonitor;

  public static final String JWKS_FIELD_UNKNOWN_ERROR = "Cannot query field \"jwks\"";

  public RegisterConnector.ResponsePayload registerConnector(ConnectorBase connector)
      throws IOException, ConnectorError {
    openCTIConnectorPrivilegeService.ensurePrivilegedUserExistsForConnector(connector);

    Response r =
        executeWithJwksFallback(connector, withJwks -> new RegisterConnector(connector, withJwks));
    if (r.isError()) {
      throw new ConnectorError(
          """
        Failed to register connector %s with OpenCTI at %s
        OpenCTI >= 6.8.9 is required with valid authentication token
        Errors: %s
        """
              .formatted(
                  connector.getName(),
                  connector.getApiUrl(),
                  r.getErrors().stream().map(Error::toString).collect(Collectors.joining("\n"))));
    } else {
      RegisterConnector.ResponsePayload payload =
          mapper.convertValue(r.getData(), RegisterConnector.ResponsePayload.class);
      log.info(
          "Registered connector {} with OpenCTI at {}", connector.getName(), connector.getApiUrl());
      // side effect on transient state
      connector.setRegistered(true);
      if (payload.getRegisterConnectorContent() != null) {
        connector.setJwks(payload.getRegisterConnectorContent().getJwks());
      }
      return payload;
    }
  }

  public Ping.ResponsePayload pingConnector(ConnectorBase connector)
      throws IOException, ConnectorError {
    if (!connector.isRegistered()) {
      throw new ConnectorError(
          "Cannot ping connector %s with OpenCTI at %s: connector hasn't registered yet. Try again later."
              .formatted(connector.getName(), connector.getApiUrl()));
    }
    openCTIConnectorPrivilegeService.ensurePrivilegedUserExistsForConnector(connector);

    Response r = executeWithJwksFallback(connector, withJwks -> new Ping(connector, withJwks));
    if (r.isError()) {
      throw new ConnectorError(
          """
        Failed to ping connector %s with OpenCTI at %s
        Errors: %s
        """
              .formatted(
                  connector.getName(),
                  connector.getApiUrl(),
                  r.getErrors().stream().map(Error::toString).collect(Collectors.joining("\n"))));
    } else {
      Ping.ResponsePayload payload = mapper.convertValue(r.getData(), Ping.ResponsePayload.class);
      log.info(
          "Pinged connector {} with OpenCTI at {}", connector.getName(), connector.getApiUrl());
      if (payload.getPingConnectorContent() != null) {
        connector.setJwks(payload.getPingConnectorContent().getJwks());
      }
      return payload;
    }
  }

  public WorkToReceived.ResponsePayload workToReceived(
      ConnectorBase connector, String workId, String message) throws IOException, ConnectorError {
    if (!connector.isRegistered()) {
      throw new ConnectorError(
          "Cannot workToReceived via connector %s to OpenCTI at %s: connector hasn't registered yet. Try again later."
              .formatted(connector.getName(), connector.getApiUrl()));
    }

    Response r =
        execute(
            connector.getTenantId(),
            connector.getApiUrl(),
            connector.getToken(),
            new WorkToReceived(workId, message));
    if (r.isError()) {
      throw new ConnectorError(
          """
                  Failed to acknowledge received %s with OpenCTI at %s
                  Errors: %s
                  """
              .formatted(
                  connector.getName(),
                  connector.getApiUrl(),
                  r.getErrors().stream().map(Error::toString).collect(Collectors.joining("\n"))));
    } else {
      WorkToReceived.ResponsePayload payload =
          mapper.convertValue(r.getData(), WorkToReceived.ResponsePayload.class);
      log.info(
          "WorkToReceived connector {} with OpenCTI at {}",
          connector.getName(),
          connector.getApiUrl());
      return payload;
    }
  }

  public WorkToProcessed.ResponsePayload workToProcessed(
      ConnectorBase connector, String workId, String message, Boolean inError)
      throws IOException, ConnectorError {
    if (!connector.isRegistered()) {
      throw new ConnectorError(
          "Cannot workToProcessed via connector %s to OpenCTI at %s: connector hasn't registered yet. Try again later."
              .formatted(connector.getName(), connector.getApiUrl()));
    }

    Response r =
        execute(
            connector.getTenantId(),
            connector.getApiUrl(),
            connector.getToken(),
            new WorkToProcessed(workId, message, inError));
    if (r.isError()) {
      throw new ConnectorError(
          """
                            Failed to acknowledge processed %s with OpenCTI at %s
                            Errors: %s
                            """
              .formatted(
                  connector.getName(),
                  connector.getApiUrl(),
                  r.getErrors().stream().map(Error::toString).collect(Collectors.joining("\n"))));
    } else {
      WorkToProcessed.ResponsePayload payload =
          mapper.convertValue(r.getData(), WorkToProcessed.ResponsePayload.class);
      log.info(
          "WorkToProcessed connector {} with OpenCTI at {}",
          connector.getName(),
          connector.getApiUrl());
      return payload;
    }
  }

  public PushStixBundle.ResponsePayload pushStixBundle(Bundle bundle, ConnectorBase connector)
      throws IOException, ConnectorError {
    if (!connector.isRegistered()) {
      throw new ConnectorError(
          "Cannot push STIX bundle via connector %s to OpenCTI at %s: connector hasn't registered yet. Try again later."
              .formatted(connector.getName(), connector.getApiUrl()));
    }

    Response r =
        execute(
            connector.getTenantId(),
            connector.getApiUrl(),
            connector.getToken(),
            new PushStixBundle(connector, bundle.toStix(mapper)));
    if (r.isError()) {
      throw new ConnectorError(
          """
            Failed to push STIX bundle via connector %s to OpenCTI at %s
            Errors: %s
            """
              .formatted(
                  connector.getName(),
                  connector.getApiUrl(),
                  r.getErrors().stream().map(Error::toString).collect(Collectors.joining("\n"))));
    } else {
      PushStixBundle.ResponsePayload payload =
          mapper.convertValue(r.getData(), PushStixBundle.ResponsePayload.class);
      log.info(
          "Pushed STIX bundle via connector {} to OpenCTI at {}",
          connector.getName(),
          connector.getApiUrl());
      return payload;
    }
  }

  // TODO: support attachments; argument: `List<DataAttachment> attachments`
  public void createCase(
      Execution execution,
      String name,
      String description,
      List<DataAttachment> ignoredAttachments,
      String tenantId)
      throws Exception {
    OpenCTIConfig config = resolveConfig(tenantId);
    Mutation mut = new CreateCase(name, description);
    Response response = execute(tenantId, config.getApiUrl(), config.getToken(), mut);
    if (response.getStatus() == HttpStatus.SC_OK) {
      execution.addTrace(
          getNewSuccessTrace(
              "Case created (" + response.getData() + ")", ExecutionTraceAction.COMPLETE));
    } else {
      execution.addTrace(getNewErrorTrace("Fail to POST", ExecutionTraceAction.COMPLETE));
    }
  }

  // TODO: support attachments; argument: `List<DataAttachment> attachments`
  public void createReport(
      Execution execution,
      String name,
      String description,
      List<DataAttachment> ignoredAttachments,
      String tenantId)
      throws IOException, ConnectorError {
    OpenCTIConfig config = resolveConfig(tenantId);
    Mutation mut = new CreateReport(name, description, Instant.now());
    Response response = execute(tenantId, config.getApiUrl(), config.getToken(), mut);
    if (response.getStatus() == HttpStatus.SC_OK) {
      execution.addTrace(
          getNewSuccessTrace(
              "Report created (" + response.getData() + ")", ExecutionTraceAction.COMPLETE));
    } else {
      execution.addTrace(getNewErrorTrace("Fail to POST", ExecutionTraceAction.COMPLETE));
    }
  }

  /**
   * Download and save file from OpenCTI
   *
   * @param uri of the file
   * @param name of the file to download
   * @param mimeType of the file to download
   * @param tenantId the tenant the OpenCTI lookup runs under and the created document is attributed
   *     to
   * @return the document created from downloaded file
   */
  public Document downloadAndSaveFile(String uri, String name, String mimeType, String tenantId) {
    try {
      ResponseFile octiResponseFile = downloadFile(uri, tenantId);

      if (octiResponseFile != null) {
        Tag openCtiTag = getOpenCTITag(tenantId);
        DocumentCreateInput documentCreateInput = new DocumentCreateInput();
        documentCreateInput.setDescription(name);
        if (openCtiTag != null) {
          documentCreateInput.setTagIds(new ArrayList<>(Set.of(openCtiTag.getId())));
        }

        return documentService.upsert(
            name,
            octiResponseFile.getInputStream(),
            octiResponseFile.getSize(),
            mimeType,
            documentCreateInput,
            tenantId);
      }
    } catch (Exception e) {
      log.error(
          String.format(
              "Error while upserting document from OpenCTI file (uri=%s, name=%s, mimeType=%s)",
              uri, name, mimeType),
          e);
    }
    return null;
  }

  // -- PRIVATE --

  /**
   * Retries without jwks only while OpenCTI has never returned it, and only when OpenCTI rejects
   * the field itself (OpenCTI 6.x); any other error is returned to the caller.
   */
  private Response executeWithJwksFallback(
      ConnectorBase connector, Function<Boolean, Mutation> mutation) throws IOException {
    Response r =
        openCTIClient.execute(connector.getApiUrl(), connector.getToken(), mutation.apply(true));
    if (!r.isError()) {
      connector.setSupportsJwks(true);
      record(connector.getTenantId(), r);
      return r;
    }
    if (connector.isSupportsJwks() || !rejectsJwksField(r)) {
      record(connector.getTenantId(), r);
      return r;
    }
    return execute(
        connector.getTenantId(),
        connector.getApiUrl(),
        connector.getToken(),
        mutation.apply(false));
  }

  /**
   * Calls OpenCTI and records the outcome as the tenant's last call, read by the XTM One health
   * data endpoint ({@code module_link}). A transport failure is recorded, then rethrown.
   */
  private Response execute(String tenantId, String apiUrl, String token, Mutation mutation)
      throws IOException {
    try {
      Response r = openCTIClient.execute(apiUrl, token, mutation);
      record(tenantId, r);
      return r;
    } catch (IOException | RuntimeException e) {
      linkMonitor.failure(tenantId, e.getMessage());
      throw e;
    }
  }

  private void record(String tenantId, Response r) {
    if (r != null && !r.isError() && r.getStatus() == HttpStatus.SC_OK) {
      linkMonitor.success(tenantId);
    } else if (r == null) {
      linkMonitor.failure(tenantId, "no response");
    } else {
      linkMonitor.failure(
          tenantId,
          r.getErrors().isEmpty()
              ? "HTTP " + r.getStatus()
              : r.getErrors().stream().map(Error::getMessage).collect(Collectors.joining("; ")));
    }
  }

  private static boolean rejectsJwksField(Response r) {
    return r.getErrors().stream()
        .map(Error::getMessage)
        .anyMatch(m -> m != null && m.contains(JWKS_FIELD_UNKNOWN_ERROR));
  }

  private ResponseFile downloadFile(String uri, final String tenantId)
      throws IOException, ConnectorError {
    OpenCTIConfig config = resolveConfig(tenantId);
    return openCTIClient.download(
        config.getFormattedUrl() + URLEncoder.encode(uri, StandardCharsets.UTF_8),
        config.getToken());
  }

  private Tag getOpenCTITag(String tenantId) {
    TagCreateInput tagCreateInput = new TagCreateInput();
    tagCreateInput.setName(Tag.OPENCTI_TAG_NAME);
    return tagService.upsertTag(TxCtx.forTenant(tenantId), tagCreateInput);
  }

  private OpenCTIConfig resolveConfig(final String tenantId) throws ConnectorError {
    if (xtmConfig.getOpencti() == null) {
      throw new ConnectorError(
          "No OpenCTI configuration found: the opencti config map is not defined");
    }
    OpenCTIConfig config = xtmConfig.getOpencti().get(tenantId);
    if (config == null) {
      throw new ConnectorError("No OpenCTI configuration found for tenant %s".formatted(tenantId));
    }
    return config;
  }
}
