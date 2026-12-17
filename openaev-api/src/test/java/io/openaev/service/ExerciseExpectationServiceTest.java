package io.openaev.service;

import static io.openaev.database.model.ExerciseStatus.SCHEDULED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import io.openaev.IntegrationTest;
import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.database.repository.*;
import io.openaev.service.expectation.ExpectationVerdict;
import io.openaev.utils.InjectUtils;
import io.openaev.utils.fixtures.InjectExpectationFixture;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.TeamFixture;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
public class ExerciseExpectationServiceTest extends IntegrationTest {

  public static final String EXPECTATION_NAME =
      "The animation team can validate the audience reaction";
  @Autowired private ExerciseExpectationService exerciseExpectationService;
  @Autowired private InjectExpectationService injectExpectationService;
  @Autowired private ExerciseRepository exerciseRepository;
  @Autowired private InjectRepository injectRepository;
  @Autowired private TeamRepository teamRepository;
  @Autowired private InjectExpectationRepository injectExpectationRepository;
  @Autowired private InjectorContractFixture injectorContractFixture;
  @Autowired private InjectorContractRepository injectorContractRepository;

  private static final TxCtx DEFAULT_SCOPE = TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID);

  static String EXERCISE_ID;

  @BeforeEach
  void beforeEach() {
    Exercise exerciseCreated = getExercise();
    EXERCISE_ID = exerciseCreated.getId();
    Team teamCreated = getTeam();
    Inject injectCreated = getInject(exerciseCreated);
    getInjectExpectation(injectCreated, teamCreated, exerciseCreated);
  }

  @DisplayName("Retrieve inject expectations")
  @Test
  void retrieveInjectExpectations() {
    List<BaseInjectExpectation> expectations =
        this.exerciseExpectationService.injectExpectations(DEFAULT_SCOPE, EXERCISE_ID);
    assertNotNull(expectations);

    assertEquals(EXPECTATION_NAME, expectations.getFirst().getName());
  }

  @DisplayName("Update inject expectation")
  @Test
  void updateInjectExpectation() {
    // -- PREPARE --
    List<BaseInjectExpectation> expectations =
        this.exerciseExpectationService.injectExpectations(DEFAULT_SCOPE, EXERCISE_ID);
    assertNotNull(expectations);
    String id = expectations.getFirst().getId();

    // -- EXECUTE --
    ExpectationVerdict input =
        ExpectationVerdict.builder()
            .sourceId(UUID.randomUUID().toString())
            .sourceType("unit-test")
            .sourceName("Unit tests")
            .sourcePlatform("test-harness")
            .score(7.0)
            .build();
    BaseInjectExpectation expectation =
        this.injectExpectationService.updateInjectExpectation(id, input);

    // -- ASSERT --
    assertNotNull(expectation);
    assertEquals(7, expectation.getScore());
  }

  protected Exercise getExercise() {
    Exercise exercise = new Exercise();
    exercise.setName("Exercise name");
    exercise.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    exercise.setStatus(SCHEDULED);
    exercise.setReplyTos(List.of("test@test.com"));
    exercise.setStart(Instant.now());
    return this.exerciseRepository.save(exercise);
  }

  private Team getTeam() {
    Team team = TeamFixture.getEmptyTeam();
    team.setName("test");
    return this.teamRepository.save(team);
  }

  private Inject getInject(Exercise exerciseCreated) {
    Inject inject = new Inject();
    inject.setTitle("test");
    inject.setInjectorContract(injectorContractFixture.getWellKnownSingleEmailContract());
    InjectUtils.attachToExercise(inject, exerciseCreated);
    inject.setDependsDuration(0L);
    return this.injectRepository.save(inject);
  }

  private void getInjectExpectation(
      Inject injectCreated, Team teamCreated, Exercise exerciseCreated) {
    this.injectExpectationRepository.save(
        InjectExpectationFixture.createManualInjectExpectationWithExercise(
            teamCreated, injectCreated, exerciseCreated, EXPECTATION_NAME));
  }
}
