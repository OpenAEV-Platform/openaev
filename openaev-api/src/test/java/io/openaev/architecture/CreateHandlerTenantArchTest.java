package io.openaev.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/**
 * Every create handler writes its row in the tenant of the request write scope. See {@link
 * CreateHandlerTenantRules} for what counts and what the rules do not see; {@link
 * CreateHandlerTenantRulesTest} proves they fire on fixtures.
 */
@AnalyzeClasses(packages = "io.openaev", importOptions = ImportOption.DoNotIncludeTests.class)
class CreateHandlerTenantArchTest {

  @ArchTest
  static final ArchRule a_created_row_takes_its_tenant_from_the_write_scope =
      methods()
          .that(CreateHandlerTenantRules.postHandlers())
          .should(
              CreateHandlerTenantRules.takeTheTenantFromTheWriteScope(
                  CreateHandlerTenantCatalog.ENTRIES));

  @ArchTest
  static final ArchRule a_create_names_its_tenant_or_is_refused =
      methods()
          .that(CreateHandlerTenantRules.postHandlers())
          .should(
              CreateHandlerTenantRules.refuseTheDefaultTenantFallback(
                  CreateHandlerTenantCatalog.ENTRIES));
}
