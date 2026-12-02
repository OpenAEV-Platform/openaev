package io.openaev.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.EvaluationResult;
import io.openaev.architecture.fixture.OpenTenantRouteFixtures;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** Proves the rules of {@link OpenTenantRouteTxCtxArchTest} select and flag the right handlers. */
@DisplayName("Open tenant route rules: an open handler under the tenant prefix takes a TxCtx")
class OpenTenantRouteTxCtxRulesTest {

  private static final JavaClasses FIXTURES =
      new ClassFileImporter()
          .importClasses(
              OpenTenantRouteFixtures.PrefixedByTheClass.class,
              OpenTenantRouteFixtures.NotPrefixed.class,
              OpenTenantRouteFixtures.PrefixedByTheMethod.class);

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

  @Test
  @DisplayName(
      "given the fixtures, should flag the selected handlers with no TxCtx and no marker only")
  void given_fixtures_should_flagTheSelectedHandlersWithNoTxCtxOnly() {
    // Act
    EvaluationResult result =
        methods()
            .that(OpenTenantRouteTxCtxRules.openHandlersUnderTheTenantPrefix())
            .should(OpenTenantRouteTxCtxRules.declareATxCtxOrCarryTheMarker())
            .evaluate(FIXTURES);

    // Assert
    assertThat(result.getFailureReport().getDetails())
        .hasSize(2)
        .anyMatch(detail -> detail.contains("PrefixedByTheClass#openWithNoScope"))
        .anyMatch(detail -> detail.contains("PrefixedByTheMethod#openOnTwoRoutesWithNoScope"));
  }

  @Nested
  @DisplayName("The marker")
  class TheMarker {

    private final JavaClasses markerFixtures =
        new ClassFileImporter().importClasses(OpenTenantRouteFixtures.CarriesTheMarker.class);

    @Test
    @DisplayName("given the fixtures, should accept a marked handler and flag the unmarked one")
    void given_fixtures_should_acceptAMarkedHandlerAndFlagTheUnmarkedOne() {
      // Act
      EvaluationResult result =
          methods()
              .that(OpenTenantRouteTxCtxRules.openHandlersUnderTheTenantPrefix())
              .should(OpenTenantRouteTxCtxRules.declareATxCtxOrCarryTheMarker())
              .evaluate(markerFixtures);

      // Assert
      assertThat(result.getFailureReport().getDetails())
          .hasSize(1)
          .anyMatch(detail -> detail.contains("CarriesTheMarker#openUnmarked"));
    }

    @Test
    @DisplayName("given the fixtures, should flag a marked handler that is not named")
    void given_fixtures_should_flagAMarkedHandlerThatIsNotNamed() {
      // Act
      EvaluationResult result =
          methods()
              .that(OpenTenantRouteTxCtxRules.carryingTheMarker())
              .should(
                  OpenTenantRouteTxCtxRules.beNamedToCarryTheMarker(
                      Set.of("CarriesTheMarker#openMarked")))
              .evaluate(markerFixtures);

      // Assert
      assertThat(result.getFailureReport().getDetails())
          .hasSize(2)
          .anyMatch(detail -> detail.contains("CarriesTheMarker#openMarkedWithAScope"))
          .anyMatch(detail -> detail.contains("CarriesTheMarker#guardedMarked"));
    }

    @Test
    @DisplayName("given a named handler, should accept it and flag it once it needs no marker")
    void given_aNamedHandler_should_acceptItAndFlagItOnceItNeedsNoMarker() {
      // Act
      EvaluationResult needed =
          methods()
              .that(
                  OpenTenantRouteTxCtxRules.namedExceptions(Set.of("CarriesTheMarker#openMarked")))
              .should(OpenTenantRouteTxCtxRules.needTheMarker())
              .evaluate(markerFixtures);
      EvaluationResult withAScope =
          methods()
              .that(
                  OpenTenantRouteTxCtxRules.namedExceptions(
                      Set.of("CarriesTheMarker#openMarkedWithAScope")))
              .should(OpenTenantRouteTxCtxRules.needTheMarker())
              .evaluate(markerFixtures);
      EvaluationResult guarded =
          methods()
              .that(
                  OpenTenantRouteTxCtxRules.namedExceptions(
                      Set.of("CarriesTheMarker#guardedMarked")))
              .should(OpenTenantRouteTxCtxRules.needTheMarker())
              .evaluate(markerFixtures);
      EvaluationResult unmarked =
          methods()
              .that(
                  OpenTenantRouteTxCtxRules.namedExceptions(
                      Set.of("CarriesTheMarker#openUnmarked")))
              .should(OpenTenantRouteTxCtxRules.needTheMarker())
              .evaluate(markerFixtures);

      // Assert
      assertThat(needed.hasViolation()).isFalse();
      assertThat(withAScope.hasViolation()).isTrue();
      assertThat(guarded.hasViolation()).isTrue();
      assertThat(unmarked.hasViolation()).isTrue();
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
          .anyMatch(detail -> detail.contains("ReadsThePathTenant#openByParameterName"))
          .anyMatch(detail -> detail.contains("ReadsThePathTenant#openByAnnotationValue"))
          .anyMatch(detail -> detail.contains("ReadsThePathTenant#openByAnnotationName"));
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
                          "ReadsThePathTenant#openByParameterName",
                          "ReadsThePathTenant#openByAnnotationValue",
                          "ReadsThePathTenant#openByAnnotationName")))
              .evaluate(pathFixtures);
      EvaluationResult stale =
          methods()
              .that(
                  OpenTenantRouteTxCtxRules.namedExceptions(
                      Set.of("ReadsThePathTenant#openThroughTheScope")))
              .should(OpenTenantRouteTxCtxRules.stillReadThePathTenant())
              .evaluate(pathFixtures);
      EvaluationResult guardedIsStale =
          methods()
              .that(
                  OpenTenantRouteTxCtxRules.namedExceptions(
                      Set.of("ReadsThePathTenant#guardedByTheName")))
              .should(OpenTenantRouteTxCtxRules.stillReadThePathTenant())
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
          .anyMatch(detail -> detail.contains("NamesThePathTenantOtherWays#openByVariablesMap"))
          .anyMatch(detail -> detail.contains("NamesThePathTenantOtherWays#openByTheRequest "))
          .anyMatch(detail -> detail.contains("NamesThePathTenantOtherWays#openByTheRequestUrl"))
          .anyMatch(detail -> detail.contains("NamesThePathTenantOtherWays#openThroughAHelper"));
    }

    @Test
    @DisplayName("given a named exception, should flag it once it names no tenant of the URL")
    void given_aNamedException_should_flagItOnceItNamesNoTenantOfTheUrl() {
      // Act
      EvaluationResult named =
          methods()
              .that(
                  OpenTenantRouteTxCtxRules.namedExceptions(
                      Set.of("NamesThePathTenantOtherWays#openThroughAHelper")))
              .should(OpenTenantRouteTxCtxRules.stillReadThePathTenant())
              .evaluate(namedFixtures);
      EvaluationResult stale =
          methods()
              .that(
                  OpenTenantRouteTxCtxRules.namedExceptions(
                      Set.of(
                          "NamesThePathTenantOtherWays#openWithARequestItDoesNotRead",
                          "NamesThePathTenantOtherWays#openOnAMapOfNoPathVariable",
                          "NamesThePathTenantOtherWays#guardedByTheRequest")))
              .should(OpenTenantRouteTxCtxRules.stillReadThePathTenant())
              .evaluate(namedFixtures);

      // Assert
      assertThat(named.hasViolation()).isFalse();
      assertThat(stale.getFailureReport().getDetails()).hasSize(3);
    }
  }
}
