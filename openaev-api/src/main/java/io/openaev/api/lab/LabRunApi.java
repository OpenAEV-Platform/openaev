package io.openaev.api.lab;

import static io.openaev.rest.atomic_testing.AtomicTestingApi.TENANT_ATOMIC_TESTING_URI;

import io.openaev.aop.AccessControl;
import io.openaev.aop.RequirePreviewFeature;
import io.openaev.api.lab.dto.LabRunCreateInput;
import io.openaev.api.lab.dto.LabRunOutput;
import io.openaev.api.lab.dto.LabVmsOutput;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.ResourceType;
import io.openaev.lab.LabRunService;
import io.openaev.rest.settings.PreviewFeature;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Runs of an atomic testing on lab VMs, from the launch dialog. */
@RestController
@RequirePreviewFeature(PreviewFeature.LAB)
@RequiredArgsConstructor
public class LabRunApi {

  public static final String LAB_VMS_URI = TENANT_ATOMIC_TESTING_URI + "/{atomicTestingId}/lab-vms";
  public static final String LAB_RUN_URI = TENANT_ATOMIC_TESTING_URI + "/{atomicTestingId}/lab-run";
  public static final String LAB_RUNS_URI =
      TENANT_ATOMIC_TESTING_URI + "/{atomicTestingId}/lab-runs";

  private final LabRunService labRunService;

  // -- READ --

  @Operation(summary = "Lab VMs an atomic testing can run on")
  @GetMapping(LAB_VMS_URI)
  @Transactional(readOnly = true)
  @AccessControl(
      resourceId = "#atomicTestingId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.ATOMIC_TESTING)
  public LabVmsOutput labVms(TxCtx ctx, @PathVariable @NotBlank final String atomicTestingId) {
    return LabRunMapper.toOutput(labRunService.findLabVmChoice(ctx, atomicTestingId));
  }

  @Operation(
      summary = "Lab run an atomic testing executes",
      description = "The run whose copy is this atomic testing; its later steps are streamed.")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "The lab run"),
    @ApiResponse(responseCode = "404", description = "The atomic testing runs on real assets")
  })
  @GetMapping(LAB_RUN_URI)
  @Transactional(readOnly = true)
  @AccessControl(
      resourceId = "#atomicTestingId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.ATOMIC_TESTING)
  public LabRunOutput labRun(TxCtx ctx, @PathVariable @NotBlank final String atomicTestingId) {
    return LabRunMapper.toOutput(labRunService.findRunOfCopy(ctx, atomicTestingId));
  }

  // -- CREATE --

  @Operation(
      summary = "Run an atomic testing on lab VMs",
      description = "Runs a copy on the picked lab VMs, or on VMs created for it (dry run).")
  @ApiResponses({
    @ApiResponse(responseCode = "201", description = "The lab run, and the copy it executes"),
    @ApiResponse(responseCode = "400", description = "Not a lab VM, or no platform to create"),
    @ApiResponse(responseCode = "409", description = "A lab VM is busy, or the quota is reached")
  })
  @PostMapping(LAB_RUNS_URI)
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional(rollbackFor = Exception.class)
  @AccessControl(
      resourceId = "#atomicTestingId",
      actionPerformed = Action.LAUNCH,
      resourceType = ResourceType.ATOMIC_TESTING)
  public LabRunOutput createLabRun(
      TxCtx ctx,
      @PathVariable @NotBlank final String atomicTestingId,
      @Valid @RequestBody final LabRunCreateInput input) {
    return LabRunMapper.toOutput(
        labRunService.createRun(
            ctx, atomicTestingId, input.mode(), input.labAssetIds(), input.relaunch()));
  }
}
