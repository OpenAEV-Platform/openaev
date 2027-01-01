package io.openaev.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import org.springframework.context.annotation.Bean;
import org.springframework.web.bind.annotation.RestController;

@AnalyzeClasses(packages = "io.openaev", importOptions = ImportOption.DoNotIncludeTests.class)
class ControllerBeanMethodsArchTest {

  @ArchTest
  static final ArchRule controllers_declare_no_beans =
      noMethods()
          .that()
          .areDeclaredInClassesThat()
          .areAnnotatedWith(RestController.class)
          .should()
          .beAnnotatedWith(Bean.class)
          .because(
              "a @Bean method of a @RestController goes through the controller aspects: building"
                  + " the bean then runs the rate limiter and its database reads while the context"
                  + " starts, and a failure there stops the startup; declare it in a @Configuration"
                  + " class");
}
