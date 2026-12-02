package io.openaev.api.lab;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;

import io.openaev.aop.AccessControl;
import io.openaev.aop.RequirePreviewFeature;
import io.openaev.api.lab.dto.LabVmInstallInput;
import io.openaev.api.lab.dto.LabVmInstallOutput;
import io.openaev.config.RequireTenantSelector;
import io.openaev.config.TenantWriteScopeResolver;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.ResourceType;
import io.openaev.lab.LabVmService;
import io.openaev.rest.settings.PreviewFeature;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Lab VMs installed one by one from the VM marketplace. */
@RestController
@RequirePreviewFeature(PreviewFeature.LAB)
@RequiredArgsConstructor
public class LabVmInstallApi {

  public static final String LAB_VM_INSTALLS_URI = TENANT_PREFIX + "/lab-vm-installs";

  private final LabVmService labVmService;
  private final TenantWriteScopeResolver writeScopeResolver;

  // -- READ --

  @Operation(summary = "Where the installation of a lab VM stands")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "The installation"),
    @ApiResponse(responseCode = "404", description = "No installation of this name is known")
  })
  @GetMapping(LAB_VM_INSTALLS_URI + "/{name}")
  // Not read-only: the first poll after the agent registered completes its endpoint.
  @Transactional(rollbackFor = Exception.class)
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.ASSET)
  public LabVmInstallOutput find(
      @RequireTenantSelector TxCtx ctx, @PathVariable @NotBlank final String name) {
    return LabVmInstallMapper.toOutput(
        labVmService.find(writeScopeResolver.tenantForWrite(ctx, null), name));
  }

  // -- CREATE --

  @Operation(
      summary = "Install a lab VM",
      description = "Creates the VM and installs the agent in it, in the background.")
  @ApiResponses({
    @ApiResponse(responseCode = "201", description = "The installation, just started"),
    @ApiResponse(responseCode = "400", description = "The lab provider is unavailable"),
    @ApiResponse(responseCode = "409", description = "The quota of lab VMs is reached")
  })
  @PostMapping(LAB_VM_INSTALLS_URI)
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional(rollbackFor = Exception.class)
  @AccessControl(actionPerformed = Action.CREATE, resourceType = ResourceType.AGENT)
  public LabVmInstallOutput install(
      @RequireTenantSelector TxCtx ctx, @Valid @RequestBody final LabVmInstallInput input) {
    return LabVmInstallMapper.toOutput(
        labVmService.install(
            writeScopeResolver.tenantForWrite(ctx, null), LabVmInstallMapper.toDetails(input)));
  }

  // -- DELETE --

  @Operation(
      summary = "Delete a lab VM",
      description = "Deletes the VM, and keeps its endpoint tagged lab-destroyed.")
  @ApiResponses({
    @ApiResponse(responseCode = "204", description = "The VM is being deleted"),
    @ApiResponse(responseCode = "404", description = "No lab VM of this name"),
    @ApiResponse(responseCode = "409", description = "The VM is still being installed")
  })
  @DeleteMapping(LAB_VM_INSTALLS_URI + "/{name}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional(rollbackFor = Exception.class)
  @AccessControl(actionPerformed = Action.DELETE, resourceType = ResourceType.ASSET)
  public void remove(@RequireTenantSelector TxCtx ctx, @PathVariable @NotBlank final String name) {
    labVmService.remove(writeScopeResolver.tenantForWrite(ctx, null), name);
  }
}
