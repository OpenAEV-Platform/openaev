package io.openaev.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.EvaluationResult;
import io.openaev.architecture.fixture.OpenTenantRouteFixtures;
import io.openaev.architecture.fixture.OpenTenantRouteFixtures.CarriesTheMarker;
import io.openaev.architecture.fixture.OpenTenantRouteFixtures.NamesThePathTenantOtherWays;
import io.openaev.architecture.fixture.OpenTenantRouteFixtures.ReadsThePathTenant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** Proves the rules of {@link OpenTenantRouteTxCtxArchTest} select and flag the right handlers. */
@DisplayName("Open tenant route rules: only named handlers are open to a caller of no tenant")
class OpenTenantRouteTxCtxRulesTest {

  private static final JavaClasses FIXTURES =
      new ClassFileImporter()
          .importClasses(
              OpenTenantRouteFixtures.PrefixedByTheClass.class,
              OpenTenantRouteFixtures.NotPrefixed.class,
              OpenTenantRouteFixtures.PrefixedByTheMethod.class);

  private static String key(Class<?> owner, String method) {
    return owner.getName() + "#" + method;
  }

  @Test
  @DisplayName("given the fixtures, should select the open handlers mapped under the prefix only")
  void given_fixtures_should_selectTheOpenHandlersUnderThePrefixOnly() {
    // Act
    List<String> selected =
        FIXTURES.stream()
            .flatMap(javaClass -> javaClass.getMethods().stream())
            .filter(OpenTenantRouteTxCtxRules::isOpenHandlerUnderTheTenantPrefix)
            .map(JavaMethod::getName)
            .sorted()
            .toList();

    // Assert
    assertThat(selected)
        .containsExactly("openOnTwoRoutesWithNoScope", "openWithAScope", "openWithNoScope");
  }

  @Nested
  @DisplayName("The marker")
  class TheMarker {

    private final JavaClasses markerFixtures =
        new ClassFileImporter().importClasses(OpenTenantRouteFixtures.CarriesTheMarker.class);

    @Test
    @DisplayName("given the fixtures, should flag a marked handler that is not named")
    void given_fixtures_should_flagAMarkedHandlerThatIsNotNamed() {
      // Act
      EvaluationResult result =
          methods()
              .that(OpenTenantRouteTxCtxRules.carryingTheMarker())
              .should(
                  OpenTenantRouteTxCtxRules.beNamedToCarryTheMarker(
                      Set.of(key(CarriesTheMarker.class, "openMarked"))))
              .evaluate(markerFixtures);

      // Assert
      assertThat(result.getFailureReport().getDetails())
          .hasSize(2)
          .anyMatch(detail -> detail.contains(key(CarriesTheMarker.class, "openMarkedWithAScope")))
          .anyMatch(detail -> detail.contains(key(CarriesTheMarker.class, "guardedMarked")));
    }

    @Test
    @DisplayName("given a named handler, should accept it and flag it once it loses the marker")
    void given_aNamedHandler_should_acceptItAndFlagItOnceItLosesTheMarker() {
      // Act
      EvaluationResult needed =
          methods()
              .that(
                  OpenTenantRouteTxCtxRules.namedExceptions(
                      Set.of(key(CarriesTheMarker.class, "openMarked"))))
              .should(OpenTenantRouteTxCtxRules.needTheMarker())
              .evaluate(markerFixtures);
      EvaluationResult withAScope =
          methods()
              .that(
                  OpenTenantRouteTxCtxRules.namedExceptions(
                      Set.of(key(CarriesTheMarker.class, "openMarkedWithAScope"))))
              .should(OpenTenantRouteTxCtxRules.needTheMarker())
              .evaluate(markerFixtures);
      EvaluationResult guarded =
          methods()
              .that(
                  OpenTenantRouteTxCtxRules.namedExceptions(
                      Set.of(key(CarriesTheMarker.class, "guardedMarked"))))
              .should(OpenTenantRouteTxCtxRules.needTheMarker())
              .evaluate(markerFixtures);
      EvaluationResult unmarked =
          methods()
              .that(
                  OpenTenantRouteTxCtxRules.namedExceptions(
                      Set.of(key(CarriesTheMarker.class, "openUnmarked"))))
              .should(OpenTenantRouteTxCtxRules.needTheMarker())
              .evaluate(markerFixtures);

      // Assert
      assertThat(needed.hasViolation()).isFalse();
      assertThat(withAScope.hasViolation()).isFalse();
      assertThat(guarded.hasViolation()).isTrue();
      assertThat(unmarked.hasViolation()).isTrue();
    }

    @Test
    @DisplayName(
        "given a marked handler with no TxCtx, should flag it unless it is named with none")
    void given_aMarkedHandlerWithNoTxCtx_should_flagItUnlessItIsNamedWithNone() {
      // Act
      EvaluationResult unnamed =
          methods()
              .that(OpenTenantRouteTxCtxRules.carryingTheMarker())
              .should(OpenTenantRouteTxCtxRules.declareATxCtxUnless(Set.of()))
              .evaluate(markerFixtures);
      EvaluationResult named =
          methods()
              .that(OpenTenantRouteTxCtxRules.carryingTheMarker())
              .should(
                  OpenTenantRouteTxCtxRules.declareATxCtxUnless(
                      Set.of(
                          key(CarriesTheMarker.class, "openMarked"),
                          key(CarriesTheMarker.class, "guardedMarked"))))
              .evaluate(markerFixtures);

      // Assert
      assertThat(unnamed.getFailureReport().getDetails())
          .hasSize(2)
          .anyMatch(detail -> detail.contains(key(CarriesTheMarker.class, "openMarked") + " "))
          .anyMatch(detail -> detail.contains(key(CarriesTheMarker.class, "guardedMarked")));
      assertThat(named.hasViolation()).isFalse();
    }
  }

  @Nested
  @DisplayName("The path tenant")
  class ThePathTenant {

    private final JavaClasses pathFixtures =
        new ClassFileImporter().importClasses(OpenTenantRouteFixtures.ReadsThePathTenant.class);

    @Test
    @DisplayName("given the fixtures, should flag the open handlers bound to the tenantId segment")
    void given_fixtures_should_flagTheOpenHandlersBoundToTheTenantIdSegment() {
      // Act
      EvaluationResult result =
          methods()
              .that(OpenTenantRouteTxCtxRules.openHandlersUnderTheTenantPrefix())
              .should(OpenTenantRouteTxCtxRules.notReadThePathTenant(Set.of()))
              .evaluate(pathFixtures);

      // Assert
      assertThat(result.getFailureReport().getDetails())
          .hasSize(3)
          .anyMatch(detail -> detail.contains(key(ReadsThePathTenant.class, "openByParameterName")))
          .anyMatch(
              detail -> detail.contains(key(ReadsThePathTenant.class, "openByAnnotationValue")))
          .anyMatch(
              detail -> detail.contains(key(ReadsThePathTenant.class, "openByAnnotationName")));
    }

    @Test
    @DisplayName("given a named exception, should accept it and flag it once it stops taking it")
    void given_aNamedException_should_acceptItAndFlagItOnceItStopsTakingIt() {
      // Act
      EvaluationResult accepted =
          methods()
              .that(OpenTenantRouteTxCtxRules.openHandlersUnderTheTenantPrefix())
              .should(
                  OpenTenantRouteTxCtxRules.notReadThePathTenant(
                      Set.of(
                          key(ReadsThePathTenant.class, "openByParameterName"),
                          key(ReadsThePathTenant.class, "openByAnnotationValue"),
                          key(ReadsThePathTenant.class, "openByAnnotationName"))))
              .evaluate(pathFixtures);
      EvaluationResult stale =
          methods()
              .that(
                  OpenTenantRouteTxCtxRules.namedExceptions(
                      Set.of(key(ReadsThePathTenant.class, "openThroughTheScope"))))
              .should(OpenTenantRouteTxCtxRules.beAnOpenHandlerThatReadsThePathTenant())
              .evaluate(pathFixtures);
      EvaluationResult guardedIsStale =
          methods()
              .that(
                  OpenTenantRouteTxCtxRules.namedExceptions(
                      Set.of(key(ReadsThePathTenant.class, "guardedByTheName"))))
              .should(OpenTenantRouteTxCtxRules.beAnOpenHandlerThatReadsThePathTenant())
              .evaluate(pathFixtures);

      // Assert
      assertThat(accepted.hasViolation()).isFalse();
      assertThat(stale.hasViolation()).isTrue();
      assertThat(guardedIsStale.hasViolation()).isTrue();
    }
  }

  @Nested
  @DisplayName("The tenant named by the request")
  class TheTenantNamedByTheRequest {

    private final JavaClasses namedFixtures =
        new ClassFileImporter()
            .importClasses(OpenTenantRouteFixtures.NamesThePathTenantOtherWays.class);

    @Test
    @DisplayName(
        "given the fixtures, should flag the open handlers that name the tenant of the URL")
    void given_fixtures_should_flagTheOpenHandlersThatNameTheTenantOfTheUrl() {
      // Act
      EvaluationResult result =
          methods()
              .that(OpenTenantRouteTxCtxRules.openHandlersUnderTheTenantPrefix())
              .should(OpenTenantRouteTxCtxRules.notReadThePathTenant(Set.of()))
              .evaluate(namedFixtures);

      // Assert
      assertThat(result.getFailureReport().getDetails())
          .hasSize(4)
          .anyMatch(
              detail ->
                  detail.contains(key(NamesThePathTenantOtherWays.class, "openByVariablesMap")))
          .anyMatch(
              detail ->
                  detail.contains(key(NamesThePathTenantOtherWays.class, "openByTheRequest") + " "))
          .anyMatch(
              detail ->
                  detail.contains(key(NamesThePathTenantOtherWays.class, "openByTheRequestUrl")))
          .anyMatch(
              detail ->
                  detail.contains(key(NamesThePathTenantOtherWays.class, "openThroughAHelper")));
    }

    @Test
    @DisplayName("given a named exception, should flag it once it names no tenant of the URL")
    void given_aNamedException_should_flagItOnceItNamesNoTenantOfTheUrl() {
      // Act
      EvaluationResult named =
          methods()
              .that(
                  OpenTenantRouteTxCtxRules.namedExceptions(
                      Set.of(key(NamesThePathTenantOtherWays.class, "openThroughAHelper"))))
              .should(OpenTenantRouteTxCtxRules.beAnOpenHandlerThatReadsThePathTenant())
              .evaluate(namedFixtures);
      EvaluationResult stale =
          methods()
              .that(
                  OpenTenantRouteTxCtxRules.namedExceptions(
                      Set.of(
                          key(NamesThePathTenantOtherWays.class, "openWithARequestItDoesNotRead"),
                          key(NamesThePathTenantOtherWays.class, "openOnAMapOfNoPathVariable"),
                          key(NamesThePathTenantOtherWays.class, "guardedByTheRequest"))))
              .should(OpenTenantRouteTxCtxRules.beAnOpenHandlerThatReadsThePathTenant())
              .evaluate(namedFixtures);

      // Assert
      assertThat(named.hasViolation()).isFalse();
      assertThat(stale.getFailureReport().getDetails()).hasSize(3);
    }
  }

  @Nested
  @DisplayName("The name of a handler")
  class TheNameOfAHandler {

    private final JavaClasses sameNameFixtures =
        new ClassFileImporter()
            .importClasses(io.openaev.architecture.fixture.samename.ReadsThePathTenant.class);

    private JavaMethod method(String name) {
      return sameNameFixtures
          .get(io.openaev.architecture.fixture.samename.ReadsThePathTenant.class)
          .getMethods()
          .stream()
          .filter(candidate -> candidate.getName().equals(name))
          .findFirst()
          .orElseThrow();
    }

    @Test
    @DisplayName(
        "given a class of the same simple name in another package, should not inherit the exception")
    void given_aClassOfTheSameSimpleNameInAnotherPackage_should_notInheritTheException() {
      // Arrange
      Set<String> exceptions = Set.of(key(ReadsThePathTenant.class, "openByParameterName"));

      // Act
      EvaluationResult result =
          methods()
              .that(OpenTenantRouteTxCtxRules.openHandlersUnderTheTenantPrefix())
              .should(OpenTenantRouteTxCtxRules.notReadThePathTenant(exceptions))
              .evaluate(sameNameFixtures);
      boolean selected =
          OpenTenantRouteTxCtxRules.namedExceptions(exceptions).test(method("openByParameterName"));

      // Assert
      assertThat(result.hasViolation()).isTrue();
      assertThat(selected).isFalse();
    }

    @Test
    @DisplayName(
        "given a method that is not a handler, should select it neither by name nor by marker")
    void given_aMethodThatIsNotAHandler_should_selectItNeitherByNameNorByMarker() {
      // Arrange
      Set<String> named =
          Set.of(key(io.openaev.architecture.fixture.samename.ReadsThePathTenant.class, "helper"));

      // Act
      boolean byName = OpenTenantRouteTxCtxRules.namedExceptions(named).test(method("helper"));
      boolean byMarker = OpenTenantRouteTxCtxRules.carryingTheMarker().test(method("helper"));

      // Assert
      assertThat(byName).isFalse();
      assertThat(byMarker).isFalse();
    }
  }
}
