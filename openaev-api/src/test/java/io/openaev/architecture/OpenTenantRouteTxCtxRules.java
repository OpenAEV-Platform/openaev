package io.openaev.architecture;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.AccessTarget.MethodCallTarget;
import com.tngtech.archunit.core.domain.JavaAnnotation;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import io.openaev.aop.AccessControl;
import io.openaev.config.OpenToCallerOfNoTenant;
import io.openaev.config.TenantUriUtils;
import io.openaev.config.TxCtxArgumentResolver;
import io.openaev.context.TxCtx;
import java.lang.annotation.Annotation;
import java.lang.reflect.Parameter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;

/**
 * {@code TenantInterceptor} lets a caller of no tenant through only on an open handler ({@code
 * skipRBAC}) under the tenant prefix that carries {@code @OpenToCallerOfNoTenant}. The rules name
 * each such handler, with what it answers that caller, and fail when a named one loses the marker,
 * {@code skipRBAC} or its prefixed mapping.
 *
 * <p>Denominator: the methods of production classes that carry a Spring mapping annotation and
 * {@code @AccessControl(skipRBAC = true)} on the method itself, as the interceptor reads it. A
 * route mapped by a constant is read as its value. A call to read the tenant of the URL is searched
 * in the handler and the methods of its class it calls. Not seen: a mapping registered
 * programmatically, a call through a lambda or another class, a tenant read from a request header.
 */
final class OpenTenantRouteTxCtxRules {

  private static final List<Class<? extends Annotation>> MAPPINGS =
      List.of(
          GetMapping.class,
          PostMapping.class,
          PutMapping.class,
          PatchMapping.class,
          DeleteMapping.class,
          RequestMapping.class);

  private OpenTenantRouteTxCtxRules() {}

  /** Fully qualified class name and method name: a same-named class elsewhere matches nothing. */
  static String key(JavaMethod method) {
    return method.getOwner().getFullName() + "#" + method.getName();
  }

  /** A handler is a method with a request mapping: a helper of the same name is not one. */
  static boolean isHandler(JavaMethod method) {
    return hasMapping(method);
  }

  static DescribedPredicate<JavaMethod> openHandlersUnderTheTenantPrefix() {
    return DescribedPredicate.describe(
        "are open handlers mapped under the tenant prefix",
        OpenTenantRouteTxCtxRules::isOpenHandlerUnderTheTenantPrefix);
  }

  static boolean isOpenHandlerUnderTheTenantPrefix(JavaMethod method) {
    return method
            .tryGetAnnotationOfType(AccessControl.class)
            .map(AccessControl::skipRBAC)
            .orElse(false)
        && routes(method).stream()
            .anyMatch(route -> route.startsWith(TenantUriUtils.TENANT_BASE_PATH));
  }

  static boolean declaresTxCtx(JavaMethod method) {
    return method.getRawParameterTypes().stream()
        .anyMatch(type -> type.isEquivalentTo(TxCtx.class));
  }

  /**
   * Whether the handler names the tenant of the URL: a {@code {tenantId}} path variable, a map of
   * every path variable, or a call to {@code tenantNamedBy} or {@code getTenantIdFromRequestUrl}.
   */
  static boolean readsThePathTenant(JavaMethod method) {
    return bindsThePathTenant(method) || namesTheTenantOfTheRequest(method);
  }

  private static boolean bindsThePathTenant(JavaMethod method) {
    for (Parameter parameter : method.reflect().getParameters()) {
      PathVariable pathVariable = parameter.getAnnotation(PathVariable.class);
      if (pathVariable == null) {
        continue;
      }
      if (Map.class.isAssignableFrom(parameter.getType())) {
        return true;
      }
      String bound =
          !pathVariable.name().isEmpty()
              ? pathVariable.name()
              : !pathVariable.value().isEmpty() ? pathVariable.value() : parameter.getName();
      if (TenantUriUtils.TENANT_ID_PATH_VARIABLE.equals(bound)) {
        return true;
      }
    }
    return false;
  }

  private static boolean namesTheTenantOfTheRequest(JavaMethod handler) {
    Set<JavaMethod> seen = new HashSet<>();
    Deque<JavaMethod> toVisit = new ArrayDeque<>(List.of(handler));
    while (!toVisit.isEmpty()) {
      JavaMethod method = toVisit.pop();
      if (!seen.add(method)) {
        continue;
      }
      for (JavaMethodCall call : method.getMethodCallsFromSelf()) {
        if (readsTheTenantOfTheUrl(call.getTarget())) {
          return true;
        }
        call.getTarget().resolveMember().stream()
            .filter(target -> target.getOwner().equals(handler.getOwner()))
            .forEach(toVisit::push);
      }
    }
    return false;
  }

  private static boolean readsTheTenantOfTheUrl(MethodCallTarget target) {
    boolean resolver =
        target.getOwner().isEquivalentTo(TxCtxArgumentResolver.class)
            && target.getName().equals("tenantNamedBy");
    boolean uriUtils =
        target.getOwner().isEquivalentTo(TenantUriUtils.class)
            && target.getName().equals("getTenantIdFromRequestUrl");
    return resolver || uriUtils;
  }

  /** The routes of a handler, the class mapping prepended to each method mapping. */
  private static List<String> routes(JavaMethod method) {
    List<String> methodRoutes = pathsOf(method.getAnnotations());
    if (methodRoutes.isEmpty() && !hasMapping(method)) {
      return List.of();
    }
    List<String> classRoutes = pathsOf(method.getOwner().getAnnotations());
    List<String> routes = new ArrayList<>();
    for (String methodRoute : methodRoutes.isEmpty() ? List.of("") : methodRoutes) {
      if (classRoutes.isEmpty()) {
        routes.add(methodRoute);
      } else {
        classRoutes.forEach(classRoute -> routes.add(classRoute + methodRoute));
      }
    }
    return routes;
  }

  private static boolean hasMapping(JavaMethod method) {
    return MAPPINGS.stream().anyMatch(method::isAnnotatedWith);
  }

  private static List<String> pathsOf(Set<? extends JavaAnnotation<?>> annotations) {
    List<String> paths = new ArrayList<>();
    for (JavaAnnotation<?> annotation : annotations) {
      boolean mapping =
          MAPPINGS.stream().anyMatch(type -> annotation.getRawType().isEquivalentTo(type));
      if (!mapping) {
        continue;
      }
      for (String attribute : List.of("path", "value")) {
        Optional<Object> values = annotation.get(attribute);
        if (values.isPresent() && values.get() instanceof Object[] array) {
          for (Object value : array) {
            paths.add(String.valueOf(value));
          }
        }
      }
    }
    return paths;
  }

  static boolean carriesTheMarker(JavaMethod method) {
    return isHandler(method) && method.isAnnotatedWith(OpenToCallerOfNoTenant.class);
  }

  static DescribedPredicate<JavaMethod> carryingTheMarker() {
    return DescribedPredicate.describe(
        "carry @OpenToCallerOfNoTenant", OpenTenantRouteTxCtxRules::carriesTheMarker);
  }

  /** The marker lets a caller of no tenant through: only the named handlers may carry it. */
  static ArchCondition<JavaMethod> beNamedToCarryTheMarker(Set<String> named) {
    return new ArchCondition<>("be named as a handler that answers a caller of no tenant") {
      @Override
      public void check(JavaMethod method, ConditionEvents events) {
        if (!named.contains(key(method))) {
          events.add(
              SimpleConditionEvent.violated(
                  method,
                  key(method)
                      + " carries @OpenToCallerOfNoTenant and is not named: the marker"
                      + " lets a caller of no tenant through, so each handler is named with what it"
                      + " answers that caller."));
        }
      }
    };
  }

  static ArchCondition<JavaMethod> needTheMarker() {
    return new ArchCondition<>("be an open handler under the tenant prefix, carrying the marker") {
      @Override
      public void check(JavaMethod method, ConditionEvents events) {
        if (!carriesTheMarker(method) || !isOpenHandlerUnderTheTenantPrefix(method)) {
          events.add(
              SimpleConditionEvent.violated(
                  method,
                  key(method)
                      + " is named as open to a caller of no tenant and is not an open handler under"
                      + " the tenant prefix that carries the marker: restore it, or remove it from"
                      + " the list of named handlers"));
        }
      }
    };
  }

  /** A handler the interceptor admits reads through its {@code TxCtx}, bar the ones named. */
  static ArchCondition<JavaMethod> declareATxCtxUnless(Set<String> namedWithNone) {
    return new ArchCondition<>("declare a TxCtx parameter, or be named as a handler with none") {
      @Override
      public void check(JavaMethod method, ConditionEvents events) {
        if (!declaresTxCtx(method) && !namedWithNone.contains(key(method))) {
          events.add(
              SimpleConditionEvent.violated(
                  method,
                  key(method)
                      + " is open to a caller of no tenant and declares no TxCtx: it must read"
                      + " through the empty scope the resolver gives that caller, or be named as a"
                      + " handler that answers it with nothing."));
        }
      }
    };
  }

  static DescribedPredicate<JavaMethod> namedExceptions(Set<String> exceptions) {
    return DescribedPredicate.describe(
        "are named handlers", method -> isHandler(method) && exceptions.contains(key(method)));
  }

  static ArchCondition<JavaMethod> notReadThePathTenant(Set<String> exceptions) {
    return new ArchCondition<>("not name the tenant of the URL, or be a named exception") {
      @Override
      public void check(JavaMethod method, ConditionEvents events) {
        if (readsThePathTenant(method) && !exceptions.contains(key(method))) {
          events.add(
              SimpleConditionEvent.violated(
                  method,
                  key(method)
                      + " is open to every user under the tenant prefix and names the tenant of the"
                      + " URL (a path variable, or the request through tenantNamedBy or"
                      + " getTenantIdFromRequestUrl): a caller of no tenant would pass it to a"
                      + " source the scope does not bound. Read through the TxCtx, or name the"
                      + " handler as an exception with the check it makes."));
        }
      }
    };
  }

  static ArchCondition<JavaMethod> beAnOpenHandlerThatReadsThePathTenant() {
    return new ArchCondition<>(
        "be an open handler under the tenant prefix that names the tenant of the URL") {
      @Override
      public void check(JavaMethod method, ConditionEvents events) {
        if (!readsThePathTenant(method) || !isOpenHandlerUnderTheTenantPrefix(method)) {
          events.add(
              SimpleConditionEvent.violated(
                  method,
                  key(method)
                      + " is not an open handler that names the tenant of the URL: remove it from the"
                      + " list of named exceptions"));
        }
      }
    };
  }
}
