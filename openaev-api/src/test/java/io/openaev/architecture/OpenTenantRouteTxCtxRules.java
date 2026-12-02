package io.openaev.architecture;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaAnnotation;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import io.openaev.aop.AccessControl;
import io.openaev.config.TenantUriUtils;
import io.openaev.context.TxCtx;
import java.lang.annotation.Annotation;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.List;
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
 * A handler open to every user ({@code skipRBAC}) and mapped under the tenant prefix takes a {@code
 * TxCtx}. {@code TenantInterceptor} lets a caller of no tenant through only on such a handler,
 * because the resolver then hands it an empty scope; a handler without one answers that caller with
 * a refusal, and an exception to the rule is a route that caller can never use.
 *
 * <p>Denominator: the methods of production classes that carry a Spring mapping annotation and
 * {@code @AccessControl(skipRBAC = true)} on the method itself, as the interceptor reads it. A
 * route mapped by a constant is read as its value. Not seen: a mapping registered programmatically.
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

  static String key(JavaMethod method) {
    return method.getOwner().getSimpleName() + "#" + method.getName();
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
   * A parameter bound to the {@code {tenantId}} segment: a {@code @PathVariable} named by its
   * {@code name} or {@code value}, or, with none, by the name of the parameter.
   */
  static boolean readsThePathTenant(JavaMethod method) {
    for (Parameter parameter : method.reflect().getParameters()) {
      PathVariable pathVariable = parameter.getAnnotation(PathVariable.class);
      if (pathVariable == null) {
        continue;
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

  static ArchCondition<JavaMethod> declareATxCtx(Set<String> exceptions) {
    return new ArchCondition<>("declare a TxCtx parameter, or be a named exception") {
      @Override
      public void check(JavaMethod method, ConditionEvents events) {
        if (!declaresTxCtx(method) && !exceptions.contains(key(method))) {
          events.add(
              SimpleConditionEvent.violated(
                  method,
                  key(method)
                      + " is open to every user under the tenant prefix and declares no TxCtx:"
                      + " a caller of no tenant is refused on it. Add a TxCtx parameter, so that"
                      + " the caller gets an empty scope."));
        }
      }
    };
  }

  static ArchCondition<JavaMethod> stillNeedTheException() {
    return new ArchCondition<>("be an open handler under the tenant prefix with no TxCtx") {
      @Override
      public void check(JavaMethod method, ConditionEvents events) {
        if (declaresTxCtx(method) || !isOpenHandlerUnderTheTenantPrefix(method)) {
          events.add(
              SimpleConditionEvent.violated(
                  method,
                  key(method)
                      + " is not an open handler without a TxCtx: remove it from the list of named"
                      + " exceptions"));
        }
      }
    };
  }

  static DescribedPredicate<JavaMethod> namedExceptions(Set<String> exceptions) {
    return DescribedPredicate.describe(
        "are named exceptions", method -> exceptions.contains(key(method)));
  }

  static ArchCondition<JavaMethod> notReadThePathTenant(Set<String> exceptions) {
    return new ArchCondition<>("not take the path tenant as a parameter, or be a named exception") {
      @Override
      public void check(JavaMethod method, ConditionEvents events) {
        if (readsThePathTenant(method) && !exceptions.contains(key(method))) {
          events.add(
              SimpleConditionEvent.violated(
                  method,
                  key(method)
                      + " is open to every user under the tenant prefix and takes the path"
                      + " tenantId as a parameter: a caller of no tenant would pass it to a source"
                      + " the scope does not bound. Read through the TxCtx, or name the handler as"
                      + " an exception with the check it makes."));
        }
      }
    };
  }

  static ArchCondition<JavaMethod> stillReadThePathTenant() {
    return new ArchCondition<>(
        "be an open handler under the tenant prefix that takes the path tenant") {
      @Override
      public void check(JavaMethod method, ConditionEvents events) {
        if (!readsThePathTenant(method) || !isOpenHandlerUnderTheTenantPrefix(method)) {
          events.add(
              SimpleConditionEvent.violated(
                  method,
                  key(method)
                      + " is not an open handler that takes the path tenantId: remove it from the"
                      + " list of named exceptions"));
        }
      }
    };
  }
}
