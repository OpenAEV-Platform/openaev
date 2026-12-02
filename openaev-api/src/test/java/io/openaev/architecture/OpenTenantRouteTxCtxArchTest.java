package io.openaev.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import java.util.Set;

/**
 * Every open handler under the tenant prefix takes a {@code TxCtx} or carries the marker, and none
 * takes the path tenant as a parameter, bar the named exceptions. See {@link
 * OpenTenantRouteTxCtxRules} for what counts; {@link OpenTenantRouteTxCtxRulesTest} proves the
 * rules fire on fixtures.
 */
@AnalyzeClasses(packages = "io.openaev", importOptions = ImportOption.DoNotIncludeTests.class)
class OpenTenantRouteTxCtxArchTest {

  /**
   * The stream has no scope of its own and runs outside a transaction, so it declares no {@code
   * TxCtx}: it carries the marker and answers a caller of no tenant with the ping alone, which
   * {@code StreamApiZeroMembershipTest} pins.
   */
  static final Set<String> HANDLERS_ANSWERING_A_CALLER_OF_NO_TENANT =
      Set.of("StreamApi#streamFlux");

  @ArchTest
  static final ArchRule an_open_handler_under_the_tenant_prefix_declares_a_tx_ctx_or_the_marker =
      methods()
          .that(OpenTenantRouteTxCtxRules.openHandlersUnderTheTenantPrefix())
          .should(OpenTenantRouteTxCtxRules.declareATxCtxOrCarryTheMarker());

  @ArchTest
  static final ArchRule only_the_named_handlers_carry_the_marker =
      methods()
          .that(OpenTenantRouteTxCtxRules.carryingTheMarker())
          .should(
              OpenTenantRouteTxCtxRules.beNamedToCarryTheMarker(
                  HANDLERS_ANSWERING_A_CALLER_OF_NO_TENANT));

  @ArchTest
  static final ArchRule a_named_handler_needs_the_marker =
      methods()
          .that(OpenTenantRouteTxCtxRules.namedExceptions(HANDLERS_ANSWERING_A_CALLER_OF_NO_TENANT))
          .should(OpenTenantRouteTxCtxRules.needTheMarker());

  /**
   * The first two take the path tenant and check that the scope of the caller holds it before
   * reading configuration, which no scoped table bounds; each is pinned by a test. The stream has
   * no scope: {@code TenantInterceptor} checks the membership of the route, and the handler sends a
   * caller of no tenant the ping alone, which {@code StreamApiZeroMembershipTest} pins.
   */
  static final Set<String> PATH_TENANT_EXCEPTIONS =
      Set.of(
          "TenantSettingsApi#findSettings",
          "CounterpartApi#connections",
          "StreamApi#streamFlux",
          // The five name the tenant of the URL only to describe the caller: for an empty scope
          // PermissionService#describedIn reads no tenant, which MeApiZeroMembershipTest pins.
          "MeApi#me",
          "MeApi#updateProfile",
          "MeApi#updateInformation",
          "MeApi#updatePassword",
          "MeApi#updateEmail");

  @ArchTest
  static final ArchRule an_open_handler_under_the_tenant_prefix_does_not_take_the_path_tenant =
      methods()
          .that(OpenTenantRouteTxCtxRules.openHandlersUnderTheTenantPrefix())
          .should(OpenTenantRouteTxCtxRules.notReadThePathTenant(PATH_TENANT_EXCEPTIONS));

  @ArchTest
  static final ArchRule a_path_tenant_exception_is_still_an_open_handler_that_takes_it =
      methods()
          .that(OpenTenantRouteTxCtxRules.namedExceptions(PATH_TENANT_EXCEPTIONS))
          .should(OpenTenantRouteTxCtxRules.stillReadThePathTenant());
}
