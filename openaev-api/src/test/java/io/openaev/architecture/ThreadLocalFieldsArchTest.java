package io.openaev.architecture;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import io.openaev.config.ThreadPoolTaskLoggerConfig;
import io.openaev.context.BulkOperationContext;
import io.openaev.debug.OrmInsightContext;
import io.openaev.rest.reporting.service.BrowserPoolService;

/**
 * A tenant reaches the code through the request scope, the row or an explicit argument, never
 * through a value held by the thread. The thread-local fields of the platform are listed here:
 * request logging context, query statistics, bulk event suppression and the browser pool. A new one
 * is added to the list on purpose.
 */
@AnalyzeClasses(packages = "io.openaev", importOptions = ImportOption.DoNotIncludeTests.class)
class ThreadLocalFieldsArchTest {

  @ArchTest
  static final ArchRule no_thread_local_field_outside_the_listed_holders =
      noFields()
          .that()
          .areDeclaredInClassesThat()
          .doNotBelongToAnyOf(
              ThreadPoolTaskLoggerConfig.class,
              OrmInsightContext.class,
              BulkOperationContext.class,
              BrowserPoolService.class)
          .should()
          .haveRawType(assignableTo(ThreadLocal.class))
          .because(
              "a value held by the thread survives into the next task of a pooled thread; the"
                  + " tenant of a request, a job or an event is passed explicitly");
}
