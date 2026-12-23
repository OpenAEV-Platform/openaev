package io.openaev.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import io.openaev.aop.AccessControl;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Every HTTP endpoint declares {@link AccessControl}: either a resource and an action for the
 * shared check, or {@code skipRBAC = true} with a comment saying why. An endpoint without it gets
 * no license gate and no rights decision, and a reviewer cannot tell a public route from a
 * forgotten one.
 */
@AnalyzeClasses(packages = "io.openaev", importOptions = ImportOption.DoNotIncludeTests.class)
class EndpointAccessControlArchTest {

  @ArchTest
  static final ArchRule http_endpoints_must_declare_access_control =
      methods()
          .that(
              new DescribedPredicate<JavaMethod>("are HTTP endpoints of a @RestController") {
                @Override
                public boolean test(JavaMethod method) {
                  return method.getOwner().isAnnotatedWith(RestController.class)
                      && (method.isAnnotatedWith(GetMapping.class)
                          || method.isAnnotatedWith(PostMapping.class)
                          || method.isAnnotatedWith(PutMapping.class)
                          || method.isAnnotatedWith(DeleteMapping.class)
                          || method.isAnnotatedWith(PatchMapping.class)
                          || method.isAnnotatedWith(RequestMapping.class));
                }
              })
          .should()
          .beAnnotatedWith(AccessControl.class)
          .because("an endpoint must make an explicit access-control decision");
}
