package io.openaev.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import java.util.Set;

/**
 * A caller of no tenant is admitted only on the handlers named here, the open routes the app shell
 * calls at startup, and none of them takes the path tenant as a parameter bar the named exceptions.
 * See {@link OpenTenantRouteTxCtxRules} for what counts; {@link OpenTenantRouteTxCtxRulesTest}
 * proves the rules fire on fixtures.
 */
@AnalyzeClasses(packages = "io.openaev", importOptions = ImportOption.DoNotIncludeTests.class)
class OpenTenantRouteTxCtxArchTest {

  /**
   * Each handler is called by the shell for a signed-in caller of no tenant (a platform admin) and
   * answers it with nothing a tenant owns; the pinning test is in brackets.
   *
   * <ul>
   *   <li>{@code MeApi#me}: the user, described with no right of the path tenant ({@code
   *       MeApiZeroMembershipTest}); called by {@code root.tsx} through {@code fetchMe}
   *   <li>{@code TenantSettingsApi#findSettings}: platform fallback settings, no connection of the
   *       tenant ({@code TenantAccessZeroMembershipTest}); called by {@code root.tsx}
   *   <li>{@code NotificationApi#unreadNotificationsCount}: 0, the notifications are tenant rows
   *       ({@code TenantAccessZeroMembershipTest}); called by {@code TopBarNotifications.tsx}
   *   <li>{@code BulkOperationApi#bulkOperations}: an empty list ({@code
   *       TenantAccessZeroMembershipTest}); called by {@code BulkOperationsIndicator.tsx}
   *   <li>{@code StreamApi#streamFlux}: the ping alone ({@code StreamApiZeroMembershipTest});
   *       opened by {@code useDataLoader.js}
   * </ul>
   */
  static final Set<String> HANDLERS_OPEN_TO_A_CALLER_OF_NO_TENANT =
      Set.of(
          "io.openaev.rest.user.MeApi#me",
          "io.openaev.rest.settings.TenantSettingsApi#findSettings",
          "io.openaev.api.notification.NotificationApi#unreadNotificationsCount",
          "io.openaev.api.bulk_operation.BulkOperationApi#bulkOperations",
          "io.openaev.rest.stream.StreamApi#streamFlux");

  /** The stream runs outside a transaction and has no scope: it sends the ping alone. */
  static final Set<String> HANDLERS_WITH_NO_TX_CTX =
      Set.of("io.openaev.rest.stream.StreamApi#streamFlux");

  @ArchTest
  static final ArchRule only_the_named_handlers_carry_the_marker =
      methods()
          .that(OpenTenantRouteTxCtxRules.carryingTheMarker())
          .should(
              OpenTenantRouteTxCtxRules.beNamedToCarryTheMarker(
                  HANDLERS_OPEN_TO_A_CALLER_OF_NO_TENANT));

  @ArchTest
  static final ArchRule a_named_handler_needs_the_marker =
      methods()
          .that(OpenTenantRouteTxCtxRules.namedExceptions(HANDLERS_OPEN_TO_A_CALLER_OF_NO_TENANT))
          .should(OpenTenantRouteTxCtxRules.needTheMarker());

  @ArchTest
  static final ArchRule a_handler_open_to_a_caller_of_no_tenant_declares_a_tx_ctx =
      methods()
          .that(OpenTenantRouteTxCtxRules.carryingTheMarker())
          .should(OpenTenantRouteTxCtxRules.declareATxCtxUnless(HANDLERS_WITH_NO_TX_CTX));

  /**
   * The first takes the path tenant and checks that the scope of the caller holds it before reading
   * configuration, which no scoped table bounds. The stream has no scope: it sends a caller of no
   * tenant the ping alone. The others name the tenant of the URL only to describe the caller or to
   * read configuration of that tenant, and a caller of no tenant is refused on them. The XTM Hub
   * JWKS route is public: it reads the platform {@code tenants} table alone, to refuse an unknown
   * or deleted tenant, and answers the tenant's public key, derived and never stored ({@code
   * XtmHubJwksApiTest}).
   */
  static final Set<String> PATH_TENANT_EXCEPTIONS =
      Set.of(
          "io.openaev.rest.settings.TenantSettingsApi#findSettings",
          "io.openaev.rest.stream.StreamApi#streamFlux",
          "io.openaev.rest.user.MeApi#me",
          "io.openaev.xtm.counterpart.CounterpartApi#connections",
          "io.openaev.rest.user.MeApi#updateProfile",
          "io.openaev.rest.user.MeApi#updateInformation",
          "io.openaev.rest.user.MeApi#updatePassword",
          "io.openaev.rest.user.MeApi#updateEmail",
          "io.openaev.api.xtmhub.XtmHubApi#jwks");

  @ArchTest
  static final ArchRule an_open_handler_under_the_tenant_prefix_does_not_take_the_path_tenant =
      methods()
          .that(OpenTenantRouteTxCtxRules.openHandlersUnderTheTenantPrefix())
          .should(OpenTenantRouteTxCtxRules.notReadThePathTenant(PATH_TENANT_EXCEPTIONS));

  @ArchTest
  static final ArchRule a_path_tenant_exception_is_an_open_handler_that_takes_it =
      methods()
          .that(OpenTenantRouteTxCtxRules.namedExceptions(PATH_TENANT_EXCEPTIONS))
          .should(OpenTenantRouteTxCtxRules.beAnOpenHandlerThatReadsThePathTenant());
}
