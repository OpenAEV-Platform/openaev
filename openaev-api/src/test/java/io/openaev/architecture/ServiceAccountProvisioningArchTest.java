package io.openaev.architecture;

import static com.tngtech.archunit.base.DescribedPredicate.describe;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaCall;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import io.openaev.database.model.User;
import io.openaev.service.UserService;
import io.openaev.service.account.ServiceAccountPrivilegeService;
import java.util.Set;

/**
 * A service that provisions a service account builds or changes it only through {@code
 * ServiceAccountPrivilegeService#provisionAccount}, so the account is always a service account.
 */
@AnalyzeClasses(packages = "io.openaev", importOptions = ImportOption.DoNotIncludeTests.class)
class ServiceAccountProvisioningArchTest {

  private static final Set<String> ACCOUNT_CREATIONS =
      Set.of("createUser", "createInternalUser", "createInternalServiceAccount");

  private static final Set<String> ACCOUNT_SETTERS =
      Set.of("setType", "setAdmin", "setEmail", "setFirstname", "setLastname");

  private static final DescribedPredicate<JavaCall<?>> BUILDS_OR_CHANGES_AN_ACCOUNT =
      describe(
          "build or change an account",
          call ->
              (call.getTargetOwner().isEquivalentTo(UserService.class)
                      && ACCOUNT_CREATIONS.contains(call.getName()))
                  || (call.getTargetOwner().isEquivalentTo(User.class)
                      && (ACCOUNT_SETTERS.contains(call.getName())
                          || "<init>".equals(call.getName()))));

  @ArchTest
  static final ArchRule subclasses_only_provision_through_the_base_class =
      noClasses()
          .that(assignableTo(ServiceAccountPrivilegeService.class))
          .and()
          .doNotHaveFullyQualifiedName(ServiceAccountPrivilegeService.class.getName())
          .should()
          .callCodeUnitWhere(BUILDS_OR_CHANGES_AN_ACCOUNT)
          .because("provisionAccount is what makes the account a service account");

  @ArchTest
  static final ArchRule only_the_base_class_creates_a_service_account =
      noClasses()
          .that()
          .doNotHaveFullyQualifiedName(ServiceAccountPrivilegeService.class.getName())
          .should()
          .callMethod(
              UserService.class,
              "createInternalServiceAccount",
              String.class,
              String.class,
              String.class,
              String.class);
}
