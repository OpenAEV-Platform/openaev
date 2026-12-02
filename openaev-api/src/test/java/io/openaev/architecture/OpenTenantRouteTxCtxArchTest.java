package io.openaev.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import java.util.Set;

/**
 * Every open handler under the tenant prefix takes a {@code TxCtx}. See {@link
 * OpenTenantRouteTxCtxRules} for what counts; {@link OpenTenantRouteTxCtxRulesTest} proves the
 * rules fire on fixtures.
 */
@AnalyzeClasses(packages = "io.openaev", importOptions = ImportOption.DoNotIncludeTests.class)
class OpenTenantRouteTxCtxArchTest {

  /**
   * The stream has no scope of its own and runs outside a transaction, so it declares no {@code
   * TxCtx}: a caller of no tenant is refused on it, and the front retries its connection with a
   * growing delay without raising an alert.
   */
  static final Set<String> NAMED_EXCEPTIONS = Set.of("StreamApi#streamFlux");

  @ArchTest
  static final ArchRule an_open_handler_under_the_tenant_prefix_declares_a_tx_ctx =
      methods()
          .that(OpenTenantRouteTxCtxRules.openHandlersUnderTheTenantPrefix())
          .should(OpenTenantRouteTxCtxRules.declareATxCtx(NAMED_EXCEPTIONS));

  @ArchTest
  static final ArchRule a_named_exception_is_still_an_open_handler_with_no_tx_ctx =
      methods()
          .that(OpenTenantRouteTxCtxRules.namedExceptions(NAMED_EXCEPTIONS))
          .should(OpenTenantRouteTxCtxRules.stillNeedTheException());
}
