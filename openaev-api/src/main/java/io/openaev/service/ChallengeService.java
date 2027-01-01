package io.openaev.service;

import static io.openaev.api.expectations.mapper.InjectExpectationMapper.toOutput;
import static io.openaev.helper.StreamHelper.fromIterable;
import static io.openaev.injectors.challenge.ChallengeContract.CHALLENGE_PUBLISH;
import static io.openaev.utils.challenge.ChallengeAttemptUtils.buildChallengeAttempt;
import static io.openaev.utils.challenge.ChallengeAttemptUtils.buildChallengeAttemptID;
import static io.openaev.utils.challenge.ChallengeExpectationUtils.buildChallengeVerdict;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.database.model.*;
import io.openaev.database.repository.ChallengeRepository;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.database.repository.InjectExpectationRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.injectors.challenge.model.ChallengeContent;
import io.openaev.rest.challenge.form.ChallengeTryInput;
import io.openaev.rest.challenge.form.FlagInput;
import io.openaev.rest.challenge.response.ChallengeInformation;
import io.openaev.rest.challenge.response.ChallengeResult;
import io.openaev.rest.challenge.response.SimulationChallengesReader;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.exception.InputValidationException;
import io.openaev.service.challenge.ChallengeAttemptService;
import io.openaev.service.expectation.ExpectationVerdict;
import jakarta.annotation.Resource;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.*;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.Hibernate;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class ChallengeService {

  public static final String INVALID_REGEXP_MESSAGE = "Invalid regular expression";

  private final ExerciseRepository exerciseRepository;
  private final ChallengeRepository challengeRepository;
  private final InjectRepository injectRepository;
  private final InjectExpectationService injectExpectationService;
  private final InjectExpectationRepository injectExpectationRepository;
  private final ChallengeAttemptService challengeAttemptService;
  @Resource protected ObjectMapper mapper;

  public Challenge enrichChallengeWithExercisesOrScenarios(@NotNull Challenge challenge) {
    List<Inject> injects =
        fromIterable(
            this.injectRepository.findAllById(
                this.injectRepository.findAllIdsForChallengeId("%" + challenge.getId() + "%")));
    List<String> exerciseIds =
        injects.stream()
            .filter(i -> i.getExercise() != null)
            .map(i -> i.getExercise().getId())
            .distinct()
            .toList();
    challenge.setExerciseIds(exerciseIds);
    List<String> scenarioIds =
        injects.stream()
            .filter(i -> i.getScenario() != null)
            .map(i -> i.getScenario().getId())
            .distinct()
            .toList();
    challenge.setScenarioIds(scenarioIds);
    // challenge_documents is a lazy @ManyToMany serialized open-in-view: force it inside this
    // scoped transaction so it does not fail-closed to an empty array once documents is v2-active
    // (the challenge read endpoints return the raw entity). See the tenant isolation guide.
    // Callers enriching several challenges fetch-join the documents, which makes this a no-op
    // instead of one SELECT per challenge.
    Hibernate.initialize(challenge.getDocuments());
    return challenge;
  }

  /**
   * Loads every in-scope challenge with its documents and tags. The challenge read endpoints return
   * the raw entity, serialized open-in-view after the scoped transaction commits: a lazy {@code
   * documents} or {@code tags} load at that point fails closed to an empty array, so both are
   * loaded here, inside the scope.
   */
  public List<Challenge> findAllWithDocumentsAndTags() {
    List<Challenge> challenges = challengeRepository.findAllFetchingDocuments();
    fetchTags(challenges);
    return challenges;
  }

  /**
   * Loads the given challenges with their documents and tags, for the same reason as {@link
   * #findAllWithDocumentsAndTags()}.
   */
  public List<Challenge> findAllByIdWithDocumentsAndTags(@NotNull final List<String> ids) {
    List<Challenge> challenges = challengeRepository.findAllByIdInFetchingDocuments(ids);
    fetchTags(challenges);
    return challenges;
  }

  private void fetchTags(List<Challenge> challenges) {
    if (!challenges.isEmpty()) {
      challengeRepository.findAllByIdInFetchingTags(
          challenges.stream().map(Challenge::getId).toList());
    }
  }

  public Iterable<Challenge> getExerciseChallenges(@NotBlank final String exerciseId) {
    Exercise exercise =
        exerciseRepository
            .findById(exerciseId)
            .orElseThrow(
                () -> new ElementNotFoundException("Exercise not found with id: " + exerciseId));
    return StreamSupport.stream(getInjectsChallenges(exercise.getInjects()).spliterator(), false)
        .map(this::enrichChallengeWithExercisesOrScenarios)
        .toList();
  }

  public Iterable<Challenge> getScenarioChallenges(@NotNull final Scenario scenario) {
    return StreamSupport.stream(getInjectsChallenges(scenario.getInjects()).spliterator(), false)
        .map(this::enrichChallengeWithExercisesOrScenarios)
        .toList();
  }

  public Iterable<Challenge> getInjectsChallenges(@NotNull final List<Inject> injects) {
    return resolveChallenges(injects).toList();
  }

  /**
   * Validate that every REGEXP flag holds a compilable regular expression.
   *
   * @param flags the flag inputs submitted at challenge creation or update
   * @throws InputValidationException when a REGEXP flag value is not a valid pattern
   */
  public void validateFlags(List<FlagInput> flags) throws InputValidationException {
    for (FlagInput flag : flags) {
      if (ChallengeFlag.FLAG_TYPE.REGEXP.name().equals(flag.getType())) {
        // Bean Validation does not cascade into the flag list elements, so the value may be null
        String pattern = flag.getValue();
        if (pattern == null) {
          continue;
        }
        try {
          Pattern.compile(pattern);
        } catch (PatternSyntaxException e) {
          // Stable message (no raw pattern): the frontend translates it and the 400 stays small
          throw new InputValidationException("challenge_flags", INVALID_REGEXP_MESSAGE);
        }
      }
    }
  }

  public ChallengeResult tryChallenge(String challengeId, ChallengeTryInput input) {
    Challenge challenge =
        challengeRepository
            .findById(challengeId)
            .orElseThrow(() -> new ElementNotFoundException("Challenge not found"));
    for (ChallengeFlag flag : challenge.getFlags()) {
      if (checkFlag(flag, input.getValue())) {
        return new ChallengeResult(true);
      }
    }
    return new ChallengeResult(false);
  }

  /**
   * Builds the challenges a player sees in a simulation the caller resolved in its tenant scope.
   */
  public SimulationChallengesReader playerChallenges(Exercise exercise, User user) {
    SimulationChallengesReader reader = new SimulationChallengesReader(exercise);
    List<ChallengeInjectExpectation> distinctExpectations =
        getPlayerChallengeExpectations(exercise, user);

    List<ChallengeInformation> challenges =
        distinctExpectations.stream()
            .map(
                injectExpectation -> {
                  Challenge challenge = injectExpectation.getChallenge();
                  challenge.setVirtualPublication(injectExpectation.getCreatedAt());
                  InjectStatus injectStatus =
                      injectExpectation
                          .getInject()
                          .getStatus()
                          .orElseThrow(() -> new ElementNotFoundException("Status should exist"));
                  ChallengeAttemptId challengeAttemptId =
                      buildChallengeAttemptID(
                          challenge.getId(), injectStatus.getId(), user.getId());
                  ChallengeAttempt challengeAttempt =
                      this.challengeAttemptService
                          .getChallengeAttempt(challengeAttemptId)
                          .orElse(buildChallengeAttempt(challengeAttemptId));
                  return new ChallengeInformation(
                      challenge, toOutput(injectExpectation), challengeAttempt.getAttempt());
                })
            .sorted(Comparator.comparing(o -> o.getChallenge().getVirtualPublication()))
            .toList();
    reader.setExerciseChallenges(challenges);
    return reader;
  }

  /**
   * The challenges published to the player in a simulation the caller resolved in its tenant scope:
   * the challenges the challenge view of the player shows.
   */
  public List<Challenge> getPublishedChallenges(Exercise exercise, User user) {
    return getPlayerChallengeExpectations(exercise, user).stream()
        .map(ChallengeInjectExpectation::getChallenge)
        .toList();
  }

  /**
   * The challenge expectations of the player in the simulation, one per challenge: a challenge
   * inject creates them when it runs, for the players it targets.
   */
  private List<ChallengeInjectExpectation> getPlayerChallengeExpectations(
      Exercise exercise, User user) {
    List<ChallengeInjectExpectation> challengeExpectations =
        injectExpectationRepository.findChallengeExpectationsByExerciseAndUser(
            exercise.getId(), user.getId());

    // Filter expectations by unique challenge
    Set<String> seenChallenges = new HashSet<>();
    List<ChallengeInjectExpectation> distinctExpectations = new ArrayList<>();

    for (ChallengeInjectExpectation expectation : challengeExpectations) {
      String challengeId = expectation.getChallenge().getId();
      if (!seenChallenges.contains(challengeId)) {
        seenChallenges.add(challengeId);
        distinctExpectations.add(expectation);
      }
    }
    return distinctExpectations;
  }

  /** Validates a challenge answer inside a simulation the caller resolved in its tenant scope. */
  public SimulationChallengesReader validateChallenge(
      Exercise exercise, String challengeId, ChallengeTryInput input, User user) {
    String exerciseId = exercise.getId();
    ChallengeResult challengeResult = tryChallenge(challengeId, input);
    if (challengeResult.isResult()) {
      // Success: Find and update the user's expectations and challenge attempt
      List<ChallengeInjectExpectation> playerExpectations =
          injectExpectationRepository.findByUserAndExerciseAndChallenge(
              user.getId(), exerciseId, challengeId);
      playerExpectations.forEach(
          playerExpectation -> {
            InjectStatus injectStatus =
                playerExpectation
                    .getInject()
                    .getStatus()
                    .orElseThrow(() -> new ElementNotFoundException("Status should exist"));
            ChallengeAttemptId challengeAttemptId =
                buildChallengeAttemptID(challengeId, injectStatus.getId(), user.getId());
            ChallengeAttempt challengeAttempt =
                this.challengeAttemptService
                    .getChallengeAttempt(challengeAttemptId)
                    .orElse(buildChallengeAttempt(challengeAttemptId));
            // Adjust the score based on the current attempt number
            double score =
                playerExpectation.getChallenge().getMaxAttempts() == null
                        || challengeAttempt.getAttempt()
                            < playerExpectation.getChallenge().getMaxAttempts()
                    ? playerExpectation.getExpectedScore()
                    : 0;

            this.injectExpectationService.updateInjectExpectation(
                playerExpectation.getId(), buildChallengeVerdict(score));
          });
    } else {
      // Failure: Find and update the user's challenge attempt
      List<ChallengeInjectExpectation> playerExpectations =
          injectExpectationRepository.findByUserAndExerciseAndChallenge(
              user.getId(), exerciseId, challengeId);
      List<String> injectStatusIds =
          playerExpectations.stream()
              .map(
                  e ->
                      e.getInject()
                          .getStatus()
                          .orElseThrow(() -> new ElementNotFoundException("Status should exist"))
                          .getId())
              .toList();
      Map<ChallengeAttemptId, ChallengeInjectExpectation> expectationMap = new HashMap<>();
      List<ChallengeAttemptId> challengeAttemptIds = new ArrayList<>();
      for (int i = 0; i < playerExpectations.size(); i++) {
        ChallengeInjectExpectation expectation = playerExpectations.get(i);
        String injectStatusId = injectStatusIds.get(i);
        ChallengeAttemptId challengeAttemptId =
            buildChallengeAttemptID(challengeId, injectStatusId, user.getId());
        expectationMap.put(challengeAttemptId, expectation);
        challengeAttemptIds.add(challengeAttemptId);
      }
      List<ChallengeAttempt> challengeAttempts =
          challengeAttemptService.getChallengeAttempts(challengeAttemptIds);
      List<ChallengeAttempt> attemptsToSave = new ArrayList<>();
      Map<String, ExpectationVerdict> expectationsToUpdate = new HashMap<>();
      for (ChallengeAttemptId id : challengeAttemptIds) {
        ChallengeInjectExpectation expectation = expectationMap.get(id);
        ChallengeAttempt attempt =
            challengeAttempts.stream()
                .filter(ca -> ca.getCompositeId().equals(id))
                .findFirst()
                .orElse(buildChallengeAttempt(id));

        attempt.setAttempt(attempt.getAttempt() + 1);
        attemptsToSave.add(attempt);

        if (expectation.getChallenge().getMaxAttempts() != null
            && attempt.getAttempt() >= expectation.getChallenge().getMaxAttempts()) {
          expectationsToUpdate.put(expectation.getId(), buildChallengeVerdict(0D));
        }
      }

      challengeAttemptService.saveChallengeAttempts(attemptsToSave);
      expectationsToUpdate.forEach(injectExpectationService::updateInjectExpectation);
    }
    return playerChallenges(exercise, user);
  }

  // -- PRIVATE --
  private Stream<Challenge> resolveChallenges(@NotNull final List<Inject> injects) {
    List<String> challenges =
        injects.stream()
            .filter(
                inject ->
                    inject
                        .getInjectorContract()
                        .map(contract -> contract.getId().equals(CHALLENGE_PUBLISH))
                        .orElse(false))
            .filter(inject -> inject.getContent() != null)
            .flatMap(
                inject -> {
                  try {
                    ChallengeContent content =
                        mapper.treeToValue(inject.getContent(), ChallengeContent.class);
                    return content.getChallenges().stream();
                  } catch (JsonProcessingException e) {
                    return Stream.empty();
                  }
                })
            .distinct()
            .toList();

    if (challenges.isEmpty()) {
      return Stream.empty();
    }
    return this.challengeRepository.findAllByIdInFetchingDocuments(challenges).stream();
  }

  private boolean checkFlag(ChallengeFlag flag, String value) {
    switch (flag.getType()) {
      case VALUE -> {
        return value.equalsIgnoreCase(flag.getValue());
      }
      case VALUE_CASE -> {
        return value.equals(flag.getValue());
      }
      case REGEXP -> {
        // Defensive: bad stored data (pre-validation or imported) must not break answering
        if (flag.getValue() == null) {
          log.warn("Ignoring REGEXP challenge flag with null pattern (flag {})", flag.getId());
          return false;
        }
        try {
          return Pattern.compile(flag.getValue()).matcher(value).matches();
        } catch (PatternSyntaxException e) {
          log.warn(
              "Ignoring invalid REGEXP challenge flag pattern (flag {}): {}",
              flag.getId(),
              flag.getValue());
          return false;
        }
      }
      default -> {
        return false;
      }
    }
  }
}
