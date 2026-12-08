package io.openaev.api.asset;

import static io.openaev.api.asset.AssetOptionsApi.TENANT_ASSET_URI;
import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;

import io.openaev.aop.AccessControl;
import io.openaev.api.asset.dto.AssetOwnerInput;
import io.openaev.api.asset.dto.AssetOwnerOutput;
import io.openaev.config.RequireTenantSelector;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.ResourceType;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.utils.pagination.SearchPaginationInput;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The people and teams owning an asset, and the assets a person or a team owns. */
@RestController
@RequiredArgsConstructor
@Tag(name = "Asset owners", description = "The people and teams that own or manage an asset.")
public class AssetOwnerApi extends RestBehavior {

  static final String OWNERS_URI = TENANT_ASSET_URI + "/{assetId}/owners";
  static final String USER_OWNED_URI = TENANT_PREFIX + "/users/{userId}/owned-assets/search";
  static final String TEAM_OWNED_URI = TENANT_PREFIX + "/teams/{teamId}/owned-assets/search";

  private final AssetOwnerService assetOwnerService;
  private final AssetOwnerMapper assetOwnerMapper;

  @GetMapping(OWNERS_URI)
  @Transactional(readOnly = true)
  @AccessControl(
      resourceId = "#assetId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.ASSET)
  @Operation(summary = "List the owners of an asset, people first, at most 500")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Owners of the asset"),
        @ApiResponse(responseCode = "404", description = "Asset not found")
      })
  public List<AssetOwnerOutput> assetOwners(
      TxCtx ctx, @PathVariable @NotBlank final String assetId) {
    return assetOwnerMapper.toOutputs(assetOwnerService.owners(assetId));
  }

  @PostMapping(OWNERS_URI)
  @Transactional(rollbackFor = Exception.class)
  @AccessControl(
      resourceId = "#assetId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.ASSET)
  @Operation(summary = "Add a person or a team as owner of an asset")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "201", description = "Owner created"),
        @ApiResponse(responseCode = "200", description = "Owner already there, returned unchanged"),
        @ApiResponse(
            responseCode = "400",
            description = "Not exactly one of a person and a team, or outside the asset's tenant"),
        @ApiResponse(responseCode = "404", description = "Asset or team not found")
      })
  public ResponseEntity<AssetOwnerOutput> addAssetOwner(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @PathVariable @NotBlank final String assetId,
      @Valid @RequestBody final AssetOwnerInput input) {
    AssetOwnerService.Added added = assetOwnerService.addOwner(ctx, assetId, input);
    return ResponseEntity.status(added.created() ? HttpStatus.CREATED : HttpStatus.OK)
        .body(assetOwnerMapper.toOutput(added.owner()));
  }

  @DeleteMapping(OWNERS_URI + "/{ownerId}")
  @Transactional(rollbackFor = Exception.class)
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @AccessControl(
      resourceId = "#assetId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.ASSET)
  @Operation(summary = "Remove an owner of an asset")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "204", description = "Owner removed"),
        @ApiResponse(responseCode = "404", description = "Asset or owner not found")
      })
  public void deleteAssetOwner(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @PathVariable @NotBlank final String assetId,
      @PathVariable @NotBlank final String ownerId) {
    assetOwnerService.deleteOwner(assetId, ownerId);
  }

  @PostMapping(USER_OWNED_URI)
  @Transactional(readOnly = true)
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.ASSET)
  @Operation(summary = "Search the assets a person owns or manages, by asset name")
  public Page<AssetOwnerOutput> userOwnedAssets(
      TxCtx ctx,
      @PathVariable @NotBlank final String userId,
      @Valid @RequestBody final SearchPaginationInput input) {
    return assetOwnerService.ownedByUser(userId, page(input)).map(assetOwnerMapper::toOutput);
  }

  @PostMapping(TEAM_OWNED_URI)
  @Transactional(readOnly = true)
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.ASSET)
  @Operation(summary = "Search the assets a team owns or manages, by asset name")
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "Assets of the team"),
        @ApiResponse(responseCode = "404", description = "Team not found")
      })
  public Page<AssetOwnerOutput> teamOwnedAssets(
      TxCtx ctx,
      @PathVariable @NotBlank final String teamId,
      @Valid @RequestBody final SearchPaginationInput input) {
    return assetOwnerService
        .ownedByTeam(ctx, teamId, page(input))
        .map(assetOwnerMapper::toOutput);
  }

  // The order is fixed (asset name): only the page and its size are read from the input.
  private static Pageable page(SearchPaginationInput input) {
    return PageRequest.of(input.getPage(), input.getSize());
  }
}
