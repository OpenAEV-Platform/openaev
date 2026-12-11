package io.openaev.api.findings;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;

import io.openaev.aop.AccessControl;
import io.openaev.api.findings.dto.FindingFacetCountsOutput;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.ResourceType;
import io.openaev.rest.finding.FindingService;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.utils.pagination.SearchPaginationInput;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping(FindingFacetApi.TENANT_FINDING_FACETS_URI)
public class FindingFacetApi extends RestBehavior {

  public static final String TENANT_FINDING_FACETS_URI = TENANT_PREFIX + "/findings/facet-counts";

  private final FindingService findingService;

  // -- SEARCH --

  @PostMapping
  @Transactional(readOnly = true)
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.FINDING)
  @Operation(summary = "Count the findings per type for the sidebar")
  public FindingFacetCountsOutput countFacets(
      TxCtx ctx, @RequestBody @Valid final SearchPaginationInput searchPaginationInput) {
    return new FindingFacetCountsOutput(findingService.countFindingsByType(searchPaginationInput));
  }
}
