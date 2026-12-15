package io.openaev.api.stix_process;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;

import io.openaev.aop.AccessControl;
import io.openaev.config.TenantWriteScopeResolver;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.ResourceType;
import io.openaev.database.model.User;
import io.openaev.opencti.dto.CTIEvent;
import io.openaev.opencti.errors.ConnectorError;
import io.openaev.opencti.service.OpenCTIEnrichmentService;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.service.UserService;
import io.openaev.stix.parsing.ParsingException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

@Slf4j
@RestController
@RequiredArgsConstructor
@RequestMapping({StixApi.STIX_URI, StixApi.TENANT_STIX_URI})
@Tag(name = "STIX API", description = "Operations related to STIX bundles")
public class StixApi extends RestBehavior {

  public static final String STIX_URI = "/api/stix";
  public static final String TENANT_STIX_URI = TENANT_PREFIX + "/stix";
  public static final String DRAFT_SKIPPED_MESSAGE =
      "Coverage is in an OpenCTI draft: OpenAEV builds its scenario when the draft is validated";
  private final OpenCTIEnrichmentService openCTIEnrichmentService;
  private final TenantWriteScopeResolver writeScopeResolver;
  private final UserService userService;

  @PostMapping(
      value = "/process-bundle",
      consumes = MediaType.APPLICATION_JSON_VALUE,
      produces = MediaType.APPLICATION_JSON_VALUE)
  @Transactional(rollbackFor = Exception.class)
  @Operation(
      summary = "Process a STIX bundle",
      description =
          "Processes a STIX bundle and generates related entities such as Scenarios and Injects.")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "STIX bundle processed successfully"),
    @ApiResponse(
        responseCode = "400",
        description = "Invalid STIX bundle (e.g., too many security coverages)"),
    @ApiResponse(responseCode = "500", description = "Unexpected server error")
  })
  @AccessControl(actionPerformed = Action.PROCESS, resourceType = ResourceType.STIX_BUNDLE)
  public ResponseEntity<?> processBundle(TxCtx ctx, @RequestBody @Validated CTIEvent ctiEvent)
      throws ParsingException, ConnectorError, IOException {
    String tenantId = writeScopeResolver.tenantForWrite(ctx, null);
    // Resolved here, where the caller is authenticated: the service records it as the scheduler of
    // the scenario and must not read it from the security context, which a background worker lacks.
    User caller = userService.currentUser();

    OpenCTIEnrichmentService.BundleImportReport report =
        openCTIEnrichmentService.processBundle(ctx, ctiEvent, tenantId, caller);

    return ResponseEntity.ok(report);
  }
}
