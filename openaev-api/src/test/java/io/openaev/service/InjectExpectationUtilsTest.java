package io.openaev.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.database.model.Asset;
import io.openaev.database.model.AssetGroup;
import io.openaev.database.model.BaseInjectExpectation;
import io.openaev.database.model.DetectionInjectExpectation;
import io.openaev.database.model.Inject;
import io.openaev.database.model.TechnicalInjectExpectation;
import io.openaev.utils.fixtures.AssetFixture;
import io.openaev.utils.fixtures.AssetGroupFixture;
import io.openaev.utils.fixtures.InjectFixture;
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
}
