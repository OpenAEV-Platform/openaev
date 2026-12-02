package io.openaev.architecture;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaAnnotation;
import com.tngtech.archunit.core.domain.JavaCall;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaConstructorReference;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaMethodReference;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.domain.JavaParameter;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import io.openaev.config.RequireTenantSelector;
import io.openaev.config.TenantWriteScopeResolver;
import io.openaev.database.model.TenantBase;
import io.openaev.utils.TxCtxScopeUtils;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * A create handler writes its row in the tenant of the request write scope. Two rules hold for
 * every {@code POST} handler of a controller:
 *
 * <p><b>Source.</b> A handler whose call path creates a tenant row, that is instantiates a {@link
 * TenantBase} entity, copies one by reflection or calls {@code setTenant} on one, also calls {@link
 * TenantWriteScopeResolver#tenantForWrite} or {@link TxCtxScopeUtils#requireOneTenantOfScope}. A
 * handler that does not is named in the catalog with the category that says where its rows take
 * their tenant, and the test that pins it.
 *
 * <p><b>No default tenant.</b> A handler that resolves a write tenant does not carry {@link
 * RequireTenantSelector}: with it, a caller of several tenants that names none gets the default
 * tenant, and a create must answer 400 and write nothing instead.
 *
 * <p>What the rules do not see: the call path is an over-approximation (every call that can resolve
 * to a production method, an interface call widened to its implementations), so a handler that
 * reaches the resolver through code unrelated to the row it writes passes; whether the value the
 * resolver returns is the value stamped on the row is not checked, a test reads it back. A create
 * that starts from an {@code @Async} method, an event listener, a scheduled job or a thread
 * hand-off, a row persisted through {@code EntityManager} with no call to {@code setTenant} and
 * built by reflection other than the copy helpers, and a handler that is not a {@code POST} (a
 * {@code PUT} that upserts) are outside the call path.
 */
final class CreateHandlerTenantRules {

  private static final String POST_MAPPING = "org.springframework.web.bind.annotation.PostMapping";
  private static final String REQUEST_MAPPING =
      "org.springframework.web.bind.annotation.RequestMapping";
  private static final Set<String> CONTROLLER_ANNOTATIONS =
      Set.of(
          "org.springframework.web.bind.annotation.RestController",
          "org.springframework.stereotype.Controller");
  private static final Set<String> COPY_HELPERS = Set.of("copyObjectWithoutId", "copyWithoutIds");
  private static final String COPY_HELPER_OWNER = "CopyObjectListUtils";

  /** Where the rows of a catalogued handler take their tenant. */
  enum Category {
    /** The row follows the parent or owner row, read in the request scope. */
    PARENT_ROW,
    /** The row follows the run or schedule it belongs to, read in the request scope. */
    RUN_ROW,
    /** The row follows the hosted page of a public link. */
    HOSTED_PAGE,
    /**
     * The handler writes no row of its own: the path reaches an instantiation through shared code.
     */
    NOT_A_CREATE,
    /** A handler that resolves a write tenant for something other than a new row of the caller. */
    SELECTOR_BY_DESIGN
  }

  /** A catalogued handler: its category, why, and the test class that pins it (null if none). */
  record Entry(Category category, String reason, String pinnedBy) {}

  /** What a call path from a handler reaches. */
  record Reach(boolean createsTenantRow, boolean resolvesWriteTenant) {}

  private CreateHandlerTenantRules() {}

  static DescribedPredicate<JavaMethod> postHandlers() {
    return DescribedPredicate.describe(
        "are POST handlers of a controller", CreateHandlerTenantRules::isPostHandler);
  }

  static boolean isPostHandler(JavaMethod method) {
    JavaClass owner = method.getOwner();
    boolean controller =
        CONTROLLER_ANNOTATIONS.stream().anyMatch(owner::isAnnotatedWith)
            || owner.getAllRawSuperclasses().stream()
                .anyMatch(s -> CONTROLLER_ANNOTATIONS.stream().anyMatch(s::isAnnotatedWith));
    if (!controller) {
      return false;
    }
    if (method.isAnnotatedWith(POST_MAPPING)) {
      return true;
    }
    return method.tryGetAnnotationOfType(REQUEST_MAPPING).stream()
        .anyMatch(a -> String.valueOf(a.get("method").orElse("")).contains("POST"));
  }

  static String key(JavaMethod method) {
    return method.getOwner().getSimpleName() + "#" + method.getName();
  }

  static boolean hasRequireTenantSelector(JavaMethod method) {
    for (JavaParameter parameter : method.getParameters()) {
      for (JavaAnnotation<?> annotation : parameter.getAnnotations()) {
        if (annotation.getRawType().isEquivalentTo(RequireTenantSelector.class)) {
          return true;
        }
      }
    }
    return false;
  }

  /** Walks every production code unit reachable from the handler. */
  static Reach reachFrom(JavaMethod handler) {
    Set<JavaCodeUnit> seen = new HashSet<>();
    Deque<JavaCodeUnit> queue = new ArrayDeque<>();
    queue.add(handler);
    seen.add(handler);
    boolean creates = false;
    boolean resolves = false;
    while (!queue.isEmpty()) {
      JavaCodeUnit unit = queue.poll();
      List<JavaCodeUnit> next = new ArrayList<>();
      for (JavaCall<?> call : unit.getCallsFromSelf()) {
        JavaClass target = call.getTargetOwner();
        String name = call.getName();
        if (name.equals("<init>")
            && target.isAssignableTo(TenantBase.class)
            && !target.isInterface()
            && !target.getModifiers().contains(JavaModifier.ABSTRACT)) {
          creates = true;
        }
        if (name.equals("setTenant") && target.isAssignableTo(TenantBase.class)) {
          creates = true;
        }
        if (COPY_HELPERS.contains(name) && target.getSimpleName().equals(COPY_HELPER_OWNER)) {
          creates = true;
        }
        if (target.isEquivalentTo(TenantWriteScopeResolver.class)
            && name.equals("tenantForWrite")) {
          resolves = true;
        }
        if (target.isEquivalentTo(TxCtxScopeUtils.class)
            && name.equals("requireOneTenantOfScope")) {
          resolves = true;
        }
        if (!target.getName().startsWith("io.openaev")) {
          continue;
        }
        Optional<? extends JavaCodeUnit> resolved = call.getTarget().resolveMember();
        resolved.ifPresent(next::add);
        if (target.isInterface() || target.getModifiers().contains(JavaModifier.ABSTRACT)) {
          for (JavaClass sub : target.getAllSubclasses()) {
            for (JavaMethod candidate : sub.getMethods()) {
              if (candidate.getName().equals(name)) {
                next.add(candidate);
              }
            }
          }
        }
      }
      for (JavaMethodReference reference : unit.getMethodReferencesFromSelf()) {
        reference.getTarget().resolveMember().ifPresent(next::add);
      }
      for (JavaConstructorReference reference : unit.getConstructorReferencesFromSelf()) {
        reference.getTarget().resolveMember().ifPresent(next::add);
      }
      for (JavaCodeUnit candidate : next) {
        if (candidate.getOwner().getName().startsWith("io.openaev") && seen.add(candidate)) {
          queue.add(candidate);
        }
      }
    }
    return new Reach(creates, resolves);
  }

  /** A handler that creates a tenant row resolves the write tenant, or is in the catalog. */
  static ArchCondition<JavaMethod> takeTheTenantFromTheWriteScope(Map<String, Entry> catalog) {
    return new ArchCondition<>("take the tenant of a created row from the request write scope") {
      @Override
      public void check(JavaMethod handler, ConditionEvents events) {
        Reach reach = reachFrom(handler);
        String key = key(handler);
        boolean listed =
            catalog.containsKey(key) && catalog.get(key).category() != Category.SELECTOR_BY_DESIGN;
        if (reach.createsTenantRow() && !reach.resolvesWriteTenant() && !listed) {
          events.add(
              SimpleConditionEvent.violated(
                  handler,
                  key
                      + " creates a tenant row and never resolves the write tenant: call"
                      + " TenantWriteScopeResolver#tenantForWrite, or list it in the catalog with"
                      + " the category that says where the row takes its tenant ("
                      + handler.getSourceCodeLocation()
                      + ")"));
        }
        if (listed && (!reach.createsTenantRow() || reach.resolvesWriteTenant())) {
          events.add(
              SimpleConditionEvent.violated(
                  handler,
                  key
                      + " is in the catalog but "
                      + (reach.resolvesWriteTenant()
                          ? "now resolves the write tenant"
                          : "creates no tenant row")
                      + ": remove the entry ("
                      + handler.getSourceCodeLocation()
                      + ")"));
        }
      }
    };
  }

  /**
   * A handler that resolves the write tenant carries no selector that falls back to the default.
   */
  static ArchCondition<JavaMethod> refuseTheDefaultTenantFallback(Map<String, Entry> catalog) {
    return new ArchCondition<>("not carry @RequireTenantSelector when it resolves a write tenant") {
      @Override
      public void check(JavaMethod handler, ConditionEvents events) {
        String key = key(handler);
        boolean selector = hasRequireTenantSelector(handler);
        boolean resolves = reachFrom(handler).resolvesWriteTenant();
        Entry entry = catalog.get(key);
        boolean byDesign = entry != null && entry.category() == Category.SELECTOR_BY_DESIGN;
        if (selector && resolves && !byDesign) {
          events.add(
              SimpleConditionEvent.violated(
                  handler,
                  key
                      + " resolves a write tenant and carries @RequireTenantSelector, so a caller"
                      + " of several tenants that names none writes in the default tenant: drop"
                      + " the annotation, or list the handler as SELECTOR_BY_DESIGN with the reason ("
                      + handler.getSourceCodeLocation()
                      + ")"));
        }
        if (byDesign && !(selector && resolves)) {
          events.add(
              SimpleConditionEvent.violated(
                  handler,
                  key
                      + " is catalogued as SELECTOR_BY_DESIGN but "
                      + (selector ? "resolves no write tenant" : "has no selector")
                      + ": remove the entry ("
                      + handler.getSourceCodeLocation()
                      + ")"));
        }
      }
    };
  }
}
