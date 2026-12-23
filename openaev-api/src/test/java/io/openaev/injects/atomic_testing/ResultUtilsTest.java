package io.openaev.injects.atomic_testing;

import static io.openaev.expectation.ExpectationType.DETECTION;
import static io.openaev.expectation.ExpectationType.HUMAN_RESPONSE;
import static io.openaev.expectation.ExpectationType.PREVENTION;
import static io.openaev.expectation.ExpectationType.VULNERABILITY;
import static io.openaev.utils.fixtures.ExpectationResultByTypeFixture.createDefaultExpectationResultsByType;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.IntegrationTest;
import io.openaev.database.model.AssetGroup;
import io.openaev.database.model.BaseInjectExpectation;
import io.openaev.database.model.DetectionInjectExpectation;
import io.openaev.database.model.InjectExpectationResult;
import io.openaev.database.model.SecurityPlatform;
import io.openaev.database.repository.InjectExpectationRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.utils.InjectExpectationResultUtils.ExpectationResultsByType;
import io.openaev.utils.InjectUtils;
import io.openaev.utils.ResultUtils;
import io.openaev.utils.fixtures.InjectExpectationFixture;
import io.openaev.utils.fixtures.SecurityPlatformFixture;
import io.openaev.utils.mapper.InjectExpectationMapper;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ResultUtilsTest extends IntegrationTest {

  @Mock private InjectExpectationRepository injectExpectationRepository;
  @Mock private InjectRepository injectRepository;
  @Mock private ObjectMapper objectMapper;
  @Mock private InjectUtils injectUtils;

  private InjectExpectationMapper injectExpectationMapper;
  private ResultUtils resultUtils;

  @BeforeEach
  void before() {
    injectExpectationMapper =
        new InjectExpectationMapper(injectRepository, objectMapper, injectUtils);
    resultUtils = new ResultUtils(injectExpectationRepository, injectExpectationMapper);
  }

  @Test
  @DisplayName("Should get calculated global scores for injects")
  void getExercisesGlobalScores() {
    String injectId1 = "103da74a-055b-40e2-a934-9605cd3e4191";
    String injectId2 = "1838c23d-3bbe-4d8e-ba40-aa8b5fd1614d";

    Set<String> injectIds = Set.of(injectId1, injectId2);
    List<BaseInjectExpectation> expectations2 =
        List.of(
            InjectExpectationFixture.createExpectationForTypeAndScoreAndExpectedScore(
                BaseInjectExpectation.EXPECTATION_TYPE.PREVENTION, 100.0, 100.0),
            InjectExpectationFixture.createExpectationForTypeAndScoreAndExpectedScore(
                BaseInjectExpectation.EXPECTATION_TYPE.DETECTION, 100.0, 100.0),
            InjectExpectationFixture.createExpectationForTypeAndScoreAndExpectedScore(
                BaseInjectExpectation.EXPECTATION_TYPE.VULNERABILITY, 100.0, 100.0),
            InjectExpectationFixture.createExpectationForTypeAndScoreAndExpectedScore(
                BaseInjectExpectation.EXPECTATION_TYPE.MANUAL, 0.0, 100.0),
            InjectExpectationFixture.createExpectationForTypeAndScoreAndExpectedScore(
                BaseInjectExpectation.EXPECTATION_TYPE.PREVENTION, 50.0, 100.0),
            InjectExpectationFixture.createExpectationForTypeAndScoreAndExpectedScore(
                BaseInjectExpectation.EXPECTATION_TYPE.DETECTION, 100.0, 100.0),
            InjectExpectationFixture.createExpectationForTypeAndScoreAndExpectedScore(
                BaseInjectExpectation.EXPECTATION_TYPE.VULNERABILITY, 100.0, 100.0),
            InjectExpectationFixture.createExpectationForTypeAndScoreAndExpectedScore(
                BaseInjectExpectation.EXPECTATION_TYPE.MANUAL, 0.0, 100.0),
            InjectExpectationFixture.createExpectationForTypeAndScoreAndExpectedScore(
                BaseInjectExpectation.EXPECTATION_TYPE.PREVENTION, 0.0, 100.0),
            InjectExpectationFixture.createExpectationForTypeAndScoreAndExpectedScore(
                BaseInjectExpectation.EXPECTATION_TYPE.DETECTION, 100.0, 100.0),
            InjectExpectationFixture.createExpectationForTypeAndScoreAndExpectedScore(
                BaseInjectExpectation.EXPECTATION_TYPE.VULNERABILITY, 100.0, 100.0),
            InjectExpectationFixture.createExpectationForTypeAndScoreAndExpectedScore(
                BaseInjectExpectation.EXPECTATION_TYPE.MANUAL, 0.0, 100.0));
    when(injectExpectationRepository.forComputeGlobalByInjectIds(injectIds))
        .thenReturn(expectations2);

    var result = resultUtils.computeGlobalExpectationResults(injectIds);

    ExpectationResultsByType expectedPreventionResult =
        createDefaultExpectationResultsByType(
            PREVENTION, BaseInjectExpectation.EXPECTATION_STATUS.PARTIAL, 1, 0, 1, 1);
    ExpectationResultsByType expectedDetectionResult =
        createDefaultExpectationResultsByType(
            DETECTION, BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS, 3, 0, 0, 0);
    ExpectationResultsByType expectedVulnerabilityResult =
        createDefaultExpectationResultsByType(
            VULNERABILITY, BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS, 3, 0, 0, 0);
    ExpectationResultsByType expectedHumanResponseResult =
        createDefaultExpectationResultsByType(
            HUMAN_RESPONSE, BaseInjectExpectation.EXPECTATION_STATUS.FAILED, 0, 0, 0, 3);

    List<ExpectationResultsByType> expectedPreventionResult1 =
        List.of(
            expectedPreventionResult,
            expectedDetectionResult,
            expectedVulnerabilityResult,
            expectedHumanResponseResult);

    assertEquals(expectedPreventionResult1, result);
  }

  @Test
  @DisplayName("Platform results of an asset group follow the selected platform, not all of them")
  void given_assetGroupRow_should_followSelectedPlatformOnly() {
    String injectId = "103da74a-055b-40e2-a934-9605cd3e4191";
    SecurityPlatform answering = platform("platform-answering");
    SecurityPlatform silent = platform("platform-silent");
    when(injectExpectationRepository.findAllForGlobalScoreByInjects(Set.of(injectId)))
        .thenAnswer(invocation -> List.of(assetGroupRowAnsweredBy(answering)));

    var answeringResults =
        resultUtils.computeGlobalExpectationResultsForPlatform(Set.of(injectId), answering);
    var silentResults =
        resultUtils.computeGlobalExpectationResultsForPlatform(Set.of(injectId), silent);

    assertEquals(
        BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS, answeringResults.get(0).avgResult());
    assertEquals(
        BaseInjectExpectation.EXPECTATION_STATUS.PENDING, silentResults.get(0).avgResult());
  }

  private static SecurityPlatform platform(String id) {
    SecurityPlatform securityPlatform = SecurityPlatformFixture.createDefault(id, "EDR");
    securityPlatform.setId(id);
    return securityPlatform;
  }

  /** The group score is rolled up from every platform: 100, whatever platform is read. */
  private static DetectionInjectExpectation assetGroupRowAnsweredBy(SecurityPlatform answering) {
    DetectionInjectExpectation groupRow =
        InjectExpectationFixture.createDefaultDetectionInjectExpectation();
    groupRow.setAssetGroup(new AssetGroup());
    groupRow.setScore(100.0);
    groupRow.setVisibleScore(100.0);
    InjectExpectationResult result = new InjectExpectationResult();
    result.setSourceId(answering.getId());
    result.setScore(100.0);
    groupRow.setResults(List.of(result));
    return groupRow;
  }
}
