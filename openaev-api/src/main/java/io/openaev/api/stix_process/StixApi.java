package io.openaev.api.stix_process;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;

import io.openaev.aop.AccessControl;
import io.openaev.config.TenantWriteScopeResolver;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.ResourceType;
import io.openaev.database.model.User;
import io.openaev.opencti.errors.ConnectorError;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.service.UserService;
import io.openaev.service.stix.StixBundleQueueService;
import io.openaev.stix.parsing.ParsingException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.NotBlank;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping({StixApi.STIX_URI, StixApi.TENANT_STIX_URI})
@Tag(name = "STIX API", description = "Operations related to STIX bundles")
public class StixApi extends RestBehavior {

  public static final String STIX_URI = "/api/stix";
  public static final String TENANT_STIX_URI = TENANT_PREFIX + "/stix";
  private final StixBundleQueueService stixBundleQueueService;
  private final TenantWriteScopeResolver writeScopeResolver;
  private final UserService userService;

  @PostMapping(
      value = "/process-bundle",
      consumes = MediaType.APPLICATION_JSON_VALUE,
      produces = MediaType.APPLICATION_JSON_VALUE)
  @Transactional(rollbackFor = Exception.class)
  @Operation(
      summary = "Stores a STIX bundle for background processing",
      description = "Stores a STIX bundle and queue contents for background processing.")
  @ApiResponses({
    @ApiResponse(responseCode = "400", description = "Body is null or blank"),
    @ApiResponse(responseCode = "500", description = "Unexpected server error")
  })
  @AccessControl(actionPerformed = Action.PROCESS, resourceType = ResourceType.STIX_BUNDLE)
  public ResponseEntity<?> processBundle(TxCtx ctx, @RequestBody @NotBlank String rawBody)
      throws ParsingException, ConnectorError, IOException {
    String tenantId = writeScopeResolver.tenantForWrite(ctx, null);
    User caller = userService.currentUser();
    stixBundleQueueService.enqueueRawStixBundle(rawBody, tenantId, caller);
    return ResponseEntity.ok().build();
  }
}
