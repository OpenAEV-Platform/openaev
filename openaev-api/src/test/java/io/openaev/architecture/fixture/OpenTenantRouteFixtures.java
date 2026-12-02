package io.openaev.architecture.fixture;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;

import io.openaev.annotation.NoTenantScope;
import io.openaev.aop.AccessControl;
import io.openaev.context.TxCtx;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Handlers the rules of {@code OpenTenantRouteTxCtxRulesTest} select or leave alone. The classes
 * are abstract so that component scanning leaves them out of the application context of the
 * integration tests.
 */
public class OpenTenantRouteFixtures {

  private OpenTenantRouteFixtures() {}

  @RestController
  @RequestMapping(TENANT_PREFIX + "/things")
  public abstract static class PrefixedByTheClass {

    @GetMapping("/with-scope")
    @AccessControl(skipRBAC = true)
    @Transactional
    public void openWithAScope(TxCtx ctx) {}

    @GetMapping("/without-scope")
    @AccessControl(skipRBAC = true)
    @Transactional
    @NoTenantScope
    public void openWithNoScope() {}

    @GetMapping("/guarded")
    @Transactional
    @NoTenantScope
    public void guardedWithNoScope() {}
  }

  @RestController
  @RequestMapping("/api/plain")
  public abstract static class NotPrefixed {

    @GetMapping("/open")
    @AccessControl(skipRBAC = true)
    @Transactional
    @NoTenantScope
    public void openWithNoScope() {}
  }

  @RestController
  public abstract static class PrefixedByTheMethod {

    @GetMapping(path = {"/api/both", TENANT_PREFIX + "/both"})
    @AccessControl(skipRBAC = true)
    @Transactional
    @NoTenantScope
    public void openOnTwoRoutesWithNoScope() {}
  }
}
