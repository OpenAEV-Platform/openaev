package io.openaev.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.openaev.database.model.Asset;
import io.openaev.database.model.AssetGroup;
import io.openaev.database.model.BaseInjectExpectation;
import io.openaev.database.model.DetectionInjectExpectation;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectExpectationResult;
import io.openaev.database.model.TechnicalInjectExpectation;
import io.openaev.database.model.VulnerabilityInjectExpectation;
import io.openaev.database.raw.RawInjectExpectationIndexing;
import io.openaev.utils.fixtures.AssetFixture;
import io.openaev.utils.fixtures.AssetGroupFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.RawInjectExpectationFixture;
import java.lang.reflect.Method;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Covers the marking-aware read-time recompute that issue #8551 (epic #8171, ADR-016) requires: a
 * group's stored score is rolled up from every member at write time, so without this recompute a
 * lower-clearance viewer's visible members would still be scored against a restricted member they
 * cannot see.
 */
@DisplayName("InjectExpectationUtils - marking-aware score recompute")
class InjectExpectationUtilsTest {

  private static final double EXPECTED_SCORE = 100.0;

  private static DetectionInjectExpectation groupExpectation(
      Inject inject, AssetGroup assetGroup, boolean expectationGroup) {
    DetectionInjectExpectation expectation = new DetectionInjectExpectation();
    expectation.setInject(inject);
    expectation.setAssetGroup(assetGroup);
    expectation.setExpectedScore(EXPECTED_SCORE);
    expectation.setExpectationGroup(expectationGroup);
    return expectation;
  }

  private static DetectionInjectExpectation assetChild(
      Inject inject, AssetGroup assetGroup, Asset asset, double score) {
    DetectionInjectExpectation expectation = new DetectionInjectExpectation();
    expectation.setInject(inject);
    expectation.setAssetGroup(assetGroup);
    expectation.setAsset(asset);
    expectation.setExpectedScore(EXPECTED_SCORE);
    expectation.setScore(score);
    return expectation;
  }

  @Nested
  @DisplayName("recomputeGroupScoreFromVisibleChildren")
  class RecomputeGroupScoreFromVisibleChildren {

    @Test
    @DisplayName(
        "given_allAssetsMode_whenOnlyVisibleMemberSucceeded_should_notLeakRestrictedMembersFailure")
    void
        given_allAssetsMode_whenOnlyVisibleMemberSucceeded_should_notLeakRestrictedMembersFailure() {
      // Arrange: "all assets" validation mode (expectationGroup = false). The restricted member
      // that failed is simply never passed in: the caller's own read already excluded it.
      Inject inject = InjectFixture.getDefaultInject();
      AssetGroup assetGroup = AssetGroupFixture.createDefaultAssetGroup("group");
      DetectionInjectExpectation group = groupExpectation(inject, assetGroup, false);
      Asset visibleAsset = AssetFixture.createDefaultAsset("visible-clear-asset");
      TechnicalInjectExpectation visibleChild =
          assetChild(inject, assetGroup, visibleAsset, EXPECTED_SCORE);

      // Act
      BaseInjectExpectation recomputed =
          InjectExpectationUtils.recomputeGroupScoreFromVisibleChildren(
              group, List.of(visibleChild));

      // Assert: the restricted failing member is invisible to this viewer, so the only member
      // they can see succeeded, and the group must read as a success.
      assertThat(recomputed.getScore()).isEqualTo(EXPECTED_SCORE);
      assertThat(recomputed).isNotSameAs(group);
    }

    @Test
    @DisplayName(
        "given_atLeastOneMode_whenOnlyVisibleMemberFailed_should_notLeakRestrictedMembersSuccess")
    void given_atLeastOneMode_whenOnlyVisibleMemberFailed_should_notLeakRestrictedMembersSuccess() {
      // Arrange: "at least one asset" validation mode (expectationGroup = true). The restricted
      // member that succeeded is never passed in.
      Inject inject = InjectFixture.getDefaultInject();
      AssetGroup assetGroup = AssetGroupFixture.createDefaultAssetGroup("group");
      DetectionInjectExpectation group = groupExpectation(inject, assetGroup, true);
      Asset visibleAsset = AssetFixture.createDefaultAsset("visible-clear-asset");
      TechnicalInjectExpectation visibleChild = assetChild(inject, assetGroup, visibleAsset, 0.0);

      // Act
      BaseInjectExpectation recomputed =
          InjectExpectationUtils.recomputeGroupScoreFromVisibleChildren(
              group, List.of(visibleChild));

      // Assert: the restricted succeeding member is invisible to this viewer, so the only member
      // they can see failed, and the group must read as a failure.
      assertThat(recomputed.getScore()).isEqualTo(InjectExpectationUtils.FAILED_SCORE_VALUE);
    }

    @Test
    @DisplayName("given_noVisibleChildren_should_hideVerdictInsteadOfStoredScore")
    void given_noVisibleChildren_should_hideVerdictInsteadOfStoredScore() {
      // Arrange: every member of the group is restricted for this viewer.
      Inject inject = InjectFixture.getDefaultInject();
      AssetGroup assetGroup = AssetGroupFixture.createDefaultAssetGroup("group");
      DetectionInjectExpectation group = groupExpectation(inject, assetGroup, false);
      group.setScore(EXPECTED_SCORE); // the stored, full-visibility verdict

      // Act
      BaseInjectExpectation recomputed =
          InjectExpectationUtils.recomputeGroupScoreFromVisibleChildren(group, List.of());

      // Assert: no visible member justifies any verdict, so the viewer sees none - never the
      // stored score computed from members they cannot see.
      assertThat(recomputed.getScore()).isNull();
    }

    @Test
    @DisplayName(
        "given_noVisibleChildrenButDirectVulnerableVerdict_should_preserveAuthorizedVerdict")
    void given_noVisibleChildrenButDirectVulnerableVerdict_should_preserveAuthorizedVerdict() {
      // Arrange: a legacy assessment injector (e.g. Nuclei) answered the group row itself, with no
      // asset-level children at all - not a clearance restriction, just older data. This direct
      // verdict must survive for every viewer, including one with no restricted members to hide.
      Inject inject = InjectFixture.getDefaultInject();
      AssetGroup assetGroup = AssetGroupFixture.createDefaultAssetGroup("group");
      VulnerabilityInjectExpectation group = new VulnerabilityInjectExpectation();
      group.setInject(inject);
      group.setAssetGroup(assetGroup);
      group.setExpectedScore(EXPECTED_SCORE);
      group.addResult(
          InjectExpectationResult.builder()
              .sourceId("legacy-assessment-injector")
              .result("Vulnerable")
              .score(InjectExpectationUtils.FAILED_SCORE_VALUE)
              .build());

      // Act
      BaseInjectExpectation recomputed =
          InjectExpectationUtils.recomputeGroupScoreFromVisibleChildren(group, List.of());

      // Assert: the direct verdict is preserved, not hidden behind the "no visible children"
      // default.
      assertThat(recomputed.getScore()).isEqualTo(InjectExpectationUtils.FAILED_SCORE_VALUE);
    }
  }

  @Nested
  @DisplayName("recomputeGroupScoresFromVisibleChildren")
  class RecomputeGroupScoresFromVisibleChildren {

    @Test
    @DisplayName(
        "given_severalGroupsAcrossInjects_should_recomputeEachFromItsOwnVisibleChildrenOnly")
    void given_severalGroupsAcrossInjects_should_recomputeEachFromItsOwnVisibleChildrenOnly() {
      // Arrange: two different (inject, group) pairs, each with one visible member of a different
      // outcome, plus a groupless asset row that is not scoring input for any group.
      Inject injectA = InjectFixture.getDefaultInject();
      injectA.setId("inject-a");
      Inject injectB = InjectFixture.getDefaultInject();
      injectB.setId("inject-b");
      AssetGroup groupA = AssetGroupFixture.createDefaultAssetGroup("group-a");
      groupA.setId("group-a");
      AssetGroup groupB = AssetGroupFixture.createDefaultAssetGroup("group-b");
      groupB.setId("group-b");

      DetectionInjectExpectation groupExpectationA = groupExpectation(injectA, groupA, false);
      DetectionInjectExpectation groupExpectationB = groupExpectation(injectB, groupB, false);

      Asset assetA = AssetFixture.createDefaultAsset("asset-a");
      Asset assetB = AssetFixture.createDefaultAsset("asset-b");
      TechnicalInjectExpectation childA = assetChild(injectA, groupA, assetA, EXPECTED_SCORE);
      TechnicalInjectExpectation childB = assetChild(injectB, groupB, assetB, 0.0);

      DetectionInjectExpectation directAsset = new DetectionInjectExpectation();
      directAsset.setInject(injectA);
      directAsset.setAsset(assetA);
      directAsset.setExpectedScore(EXPECTED_SCORE);
      directAsset.setScore(0.0);

      // Act
      List<BaseInjectExpectation> recomputed =
          InjectExpectationUtils.recomputeGroupScoresFromVisibleChildren(
              List.of(groupExpectationA, groupExpectationB), List.of(childA, childB, directAsset));

      // Assert: each group's score comes only from its own children, in the same order - the
      // groupless direct-asset row never gets attributed to either group.
      assertThat(recomputed.get(0).getScore()).isEqualTo(EXPECTED_SCORE);
      assertThat(recomputed.get(1).getScore()).isEqualTo(InjectExpectationUtils.FAILED_SCORE_VALUE);
    }
  }

  @Nested
  @DisplayName("recomputeRawGroupScoreFromVisibleChildren")
  class RecomputeRawGroupScoreFromVisibleChildren {

    @Test
    @DisplayName(
        "given_allAssetsMode_whenOneSuccessAndOneUntestedChild_should_notTreatGroupAsPending")
    void given_allAssetsMode_whenOneSuccessAndOneUntestedChild_should_notTreatGroupAsPending() {
      // Arrange: "all assets" mode. One visible child succeeded, the other was closed as untested
      // (no proof a test ever completed on its target) - its null score is not a real signal and
      // must not drag the group down to PENDING, unlike the detail (entity) view.
      RawInjectExpectationIndexing group =
          RawInjectExpectationFixture.createDefaultInjectExpectation(
              "DETECTION", null, EXPECTED_SCORE);
      RawInjectExpectationIndexing successChild =
          RawInjectExpectationFixture.createDefaultInjectExpectation(
              "DETECTION", EXPECTED_SCORE, EXPECTED_SCORE);
      RawInjectExpectationIndexing untestedChild =
          RawInjectExpectationFixture.createUntestedChildExpectation("DETECTION");

      // Act
      RawInjectExpectationIndexing recomputed =
          InjectExpectationUtils.recomputeRawGroupScoreFromVisibleChildren(
              group, List.of(successChild, untestedChild));

      // Assert
      assertThat(recomputed.getInject_expectation_score()).isEqualTo(EXPECTED_SCORE);
    }

    @Test
    @DisplayName("given_allAssetsMode_whenOneSuccessAndOneGenuinelyPendingChild_should_stayPending")
    void given_allAssetsMode_whenOneSuccessAndOneGenuinelyPendingChild_should_stayPending() {
      // Arrange: unlike an untested child, a genuinely pending one (no score yet, no "Untested"
      // closure) may still be answered, so it must keep the group at PENDING rather than being
      // excluded from the computation.
      RawInjectExpectationIndexing group =
          RawInjectExpectationFixture.createDefaultInjectExpectation(
              "DETECTION", null, EXPECTED_SCORE);
      RawInjectExpectationIndexing successChild =
          RawInjectExpectationFixture.createDefaultInjectExpectation(
              "DETECTION", EXPECTED_SCORE, EXPECTED_SCORE);
      RawInjectExpectationIndexing pendingChild =
          RawInjectExpectationFixture.createDefaultInjectExpectation(
              "DETECTION", null, EXPECTED_SCORE);

      // Act
      RawInjectExpectationIndexing recomputed =
          InjectExpectationUtils.recomputeRawGroupScoreFromVisibleChildren(
              group, List.of(successChild, pendingChild));

      // Assert
      assertThat(recomputed.getInject_expectation_score()).isNull();
    }

    @Test
    @DisplayName(
        "given_noVisibleChildrenButDirectVulnerableVerdict_should_preserveAuthorizedVerdict")
    void given_noVisibleChildrenButDirectVulnerableVerdict_should_preserveAuthorizedVerdict() {
      // Arrange: same legacy-data case as the entity-path test above, replicated on the raw/
      // list-view path: the direct verdict is precomputed by the query (see
      // InjectExpectationRepository#DIRECT_VULNERABLE_SCORE) and must survive here too.
      RawInjectExpectationIndexing group =
          RawInjectExpectationFixture.createGroupExpectationWithDirectVulnerableScore(
              EXPECTED_SCORE, InjectExpectationUtils.FAILED_SCORE_VALUE);

      // Act
      RawInjectExpectationIndexing recomputed =
          InjectExpectationUtils.recomputeRawGroupScoreFromVisibleChildren(group, List.of());

      // Assert
      assertThat(recomputed.getInject_expectation_score())
          .isEqualTo(InjectExpectationUtils.FAILED_SCORE_VALUE);
    }

    @Test
    @DisplayName("given_recomputedRow_should_overrideOnlyTheScoreAndDelegateEveryOtherGetter")
    void given_recomputedRow_should_overrideOnlyTheScoreAndDelegateEveryOtherGetter()
        throws Exception {
      // Arrange
      RawInjectExpectationIndexing group = mock(RawInjectExpectationIndexing.class);
      when(group.getInject_expectation_expected_score()).thenReturn(EXPECTED_SCORE);
      when(group.getInject_expectation_direct_vulnerable_score())
          .thenReturn(InjectExpectationUtils.FAILED_SCORE_VALUE);

      // Act
      RawInjectExpectationIndexing recomputed =
          InjectExpectationUtils.recomputeRawGroupScoreFromVisibleChildren(group, List.of());

      // Assert: any getter added to the projection later is checked too
      assertThat(recomputed.getInject_expectation_score())
          .isEqualTo(InjectExpectationUtils.FAILED_SCORE_VALUE);
      for (Method getter : RawInjectExpectationIndexing.class.getMethods()) {
        if (getter.getParameterCount() != 0
            || getter.getName().equals("getInject_expectation_score")) {
          continue;
        }
        clearInvocations(group);
        getter.invoke(recomputed);
        getter.invoke(verify(group));
      }
    }
  }
}
