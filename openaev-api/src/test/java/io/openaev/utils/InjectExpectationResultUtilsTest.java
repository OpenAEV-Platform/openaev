package io.openaev.utils;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.database.model.BaseInjectExpectation;
import io.openaev.database.model.BaseInjectExpectation.EXPECTATION_TYPE;
import io.openaev.database.model.ManualInjectExpectation;
import io.openaev.database.model.Team;
import io.openaev.utils.fixtures.InjectExpectationFixture;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayName("InjectExpectationResultUtils scores")
class InjectExpectationResultUtilsTest {

  private static final List<EXPECTATION_TYPE> DETECTION = List.of(EXPECTATION_TYPE.DETECTION);
  private static final List<EXPECTATION_TYPE> MANUAL = List.of(EXPECTATION_TYPE.MANUAL);

  @Nested
  @DisplayName("technical expectation")
  class Technical {

    @Test
    @DisplayName("no score is pending")
    void given_noScore_should_bePending() {
      assertThat(scoreOf(null)).containsExactly((Double) null);
    }

    @Test
    @DisplayName("expected score is a success")
    void given_expectedScore_should_beSuccess() {
      assertThat(scoreOf(100.0)).containsExactly(1.0);
    }

    @Test
    @DisplayName("zero is a failure")
    void given_zero_should_beFailure() {
      assertThat(scoreOf(0.0)).containsExactly(0.0);
    }

    @Test
    @DisplayName("between zero and expected is partial")
    void given_inBetween_should_bePartial() {
      assertThat(scoreOf(50.0)).containsExactly(0.5);
    }

    private List<Double> scoreOf(Double score) {
      BaseInjectExpectation expectation =
          InjectExpectationFixture.createExpectationForTypeAndScoreAndExpectedScore(
              EXPECTATION_TYPE.DETECTION, score, 100.0);
      return InjectExpectationResultUtils.getScores(DETECTION, List.of(expectation));
    }
  }

  @Nested
  @DisplayName("team expectation")
  class ForTeam {

    @Test
    @DisplayName("expected score is a success")
    void given_expectedScore_should_beSuccess() {
      assertThat(scoreOf(100.0)).containsExactly(1.0);
    }

    @Test
    @DisplayName("below expected is a failure, never partial")
    void given_belowExpected_should_beFailure() {
      assertThat(scoreOf(50.0)).containsExactly(0.0);
    }

    private List<Double> scoreOf(Double score) {
      ManualInjectExpectation expectation =
          InjectExpectationFixture.createManualInjectExpectation(new Team(), null);
      expectation.setScore(score);
      return InjectExpectationResultUtils.getScores(MANUAL, List.of(expectation));
    }
  }

  @Test
  @DisplayName("other types are left out")
  void given_otherType_should_beLeftOut() {
    BaseInjectExpectation expectation =
        InjectExpectationFixture.createExpectationForTypeAndScoreAndExpectedScore(
            EXPECTATION_TYPE.PREVENTION, 100.0, 100.0);

    assertThat(InjectExpectationResultUtils.getScores(DETECTION, List.of(expectation))).isEmpty();
  }
}
