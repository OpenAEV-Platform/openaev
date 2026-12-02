package io.openaev.architecture.fixture;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;

import io.openaev.annotation.NoTenantScope;
import io.openaev.aop.AccessControl;
import io.openaev.config.AnswersCallerOfNoTenantWithNothing;
import io.openaev.context.TxCtx;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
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

  @RestController
  @RequestMapping(TENANT_PREFIX + "/paths")
  public abstract static class ReadsThePathTenant {

    @GetMapping("/by-name")
    @AccessControl(skipRBAC = true)
    @Transactional
    public void openByParameterName(TxCtx ctx, @PathVariable String tenantId) {}

    @GetMapping("/by-value")
    @AccessControl(skipRBAC = true)
    @Transactional
    public void openByAnnotationValue(TxCtx ctx, @PathVariable("tenantId") String owner) {}

    @GetMapping("/by-attribute")
    @AccessControl(skipRBAC = true)
    @Transactional
    public void openByAnnotationName(TxCtx ctx, @PathVariable(name = "tenantId") String owner) {}

    @GetMapping("/{thingId}/other")
    @AccessControl(skipRBAC = true)
    @Transactional
    public void openOnAnotherPathVariable(TxCtx ctx, @PathVariable String thingId) {}

    @GetMapping("/through-the-scope")
    @AccessControl(skipRBAC = true)
    @Transactional
    public void openThroughTheScope(TxCtx ctx) {}

    @GetMapping("/guarded")
    @Transactional
    public void guardedByTheName(TxCtx ctx, @PathVariable String tenantId) {}
  }

  @RestController
  @RequestMapping(TENANT_PREFIX + "/marked")
  public abstract static class CarriesTheMarker {

    @GetMapping("/open")
    @AccessControl(skipRBAC = true)
    @Transactional
    @AnswersCallerOfNoTenantWithNothing
    @NoTenantScope
    public void openMarked() {}

    @GetMapping("/with-scope")
    @AccessControl(skipRBAC = true)
    @Transactional
    @AnswersCallerOfNoTenantWithNothing
    public void openMarkedWithAScope(TxCtx ctx) {}

    @GetMapping("/guarded")
    @Transactional
    @AnswersCallerOfNoTenantWithNothing
    @NoTenantScope
    public void guardedMarked() {}

    @GetMapping("/unmarked")
    @AccessControl(skipRBAC = true)
    @Transactional
    @NoTenantScope
    public void openUnmarked() {}
  }
}
