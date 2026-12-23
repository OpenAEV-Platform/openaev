package io.openaev.api.capabilities;

import io.openaev.aop.AccessControl;
import io.openaev.context.TxCtx;
import io.openaev.database.model.CapabilityScope;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.PreviewFeatureService;
import io.swagger.v3.oas.annotations.Operation;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/capabilities")
public class CapabilityApi {

  private final PreviewFeatureService previewFeatureService;

  @Operation(
      summary = "Get the capability tree",
      description =
          "Returns the hierarchical tree of all capabilities. "
              + "Optionally filter by scope (PLATFORM or TENANT).")
  @Transactional
  @GetMapping
  // skipRBAC: the capability tree is static and the UI needs it for every signed-in user.
  @AccessControl(skipRBAC = true)
  public ResponseEntity<List<CapabilityOutput>> getCapabilities(
      TxCtx ctx, @RequestParam(required = false) CapabilityScope scope) {
    Set<PreviewFeature> enabledFeatures =
        CapabilityTreeBuilder.featureGates().stream()
            .filter(previewFeatureService::isFeatureEnabled)
            .collect(Collectors.toUnmodifiableSet());
    List<CapabilityOutput> tree = CapabilityTreeBuilder.buildTree(scope, enabledFeatures);
    return ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofDays(1))).body(tree);
  }
}
