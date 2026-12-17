package io.openaev.architecture.fixture.samename;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;

import io.openaev.aop.AccessControl;
import io.openaev.config.OpenToCallerOfNoTenant;
import io.openaev.context.TxCtx;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Carries the simple class name and a method name of {@code
 * OpenTenantRouteFixtures.ReadsThePathTenant}, in another package, to prove a named handler is
 * matched by its full class name. The class is abstract so that component scanning leaves it out of
 * the application context of the integration tests.
 */
@RestController
@RequestMapping(TENANT_PREFIX + "/same-name")
public abstract class ReadsThePathTenant {

  @GetMapping("/by-name")
  @AccessControl(skipRBAC = true)
  @Transactional
  @OpenToCallerOfNoTenant
  public void openByParameterName(TxCtx ctx, @PathVariable String tenantId) {}

  /** Not a handler: no request mapping, so no route reaches it. */
  @AccessControl(skipRBAC = true)
  @OpenToCallerOfNoTenant
  public void helper(TxCtx ctx, @PathVariable String tenantId) {}
}
