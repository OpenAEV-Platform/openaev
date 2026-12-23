package io.openaev.database.formula;

import io.openaev.database.model.BaseInjectExpectation;

/** SQL of {@code visibleScore}: the group score from the visible assets. */
public final class AssetGroupScoreFormula {

  private static final String GROUP_ASSET_ROWS_FROM =
      """
      FROM injects_expectations c
      WHERE c.inject_id = inject_id
        AND c.asset_group_id = asset_group_id
        AND c.inject_expectation_type = inject_expectation_type
        AND c.asset_id IS NOT NULL AND c.agent_id IS NULL
      """;

  private static final String UNTESTED_ASSET_CONDITION =
      """
      c.inject_expectation_score IS NULL AND EXISTS (
        SELECT 1 FROM inject_expectation_results r
        WHERE r.inject_expectation_result_inject_expectation_id = c.inject_expectation_id
          AND r.inject_expectation_result_result LIKE '"""
          + BaseInjectExpectation.UNTESTED_RESULT_PREFIX
          + "%')";

  private static final String TESTED_ASSET_COUNT = "count(c.inject_expectation_id)";

  private static final String SUCCEEDED_ASSET_COUNT =
      "sum(CASE WHEN c.inject_expectation_score >= inject_expectation_expected_score"
          + " THEN 1 ELSE 0 END)";

  private static final String FAILED_ASSET_COUNT =
      "sum(CASE WHEN c.inject_expectation_score < inject_expectation_expected_score"
          + " THEN 1 ELSE 0 END)";

  private static final String SCORE_WHEN_ANY_ASSET_SUCCEEDS =
      "CASE WHEN "
          + SUCCEEDED_ASSET_COUNT
          + " > 0 THEN inject_expectation_expected_score"
          + " WHEN "
          + FAILED_ASSET_COUNT
          + " = "
          + TESTED_ASSET_COUNT
          + " THEN 0 END";

  private static final String SCORE_WHEN_ALL_ASSETS_SUCCEED =
      "CASE WHEN "
          + SUCCEEDED_ASSET_COUNT
          + " = "
          + TESTED_ASSET_COUNT
          + " THEN inject_expectation_expected_score"
          + " WHEN "
          + FAILED_ASSET_COUNT
          + " > 0 THEN 0 END";

  private static final String GROUP_SCORE_SUBQUERY =
      "SELECT CASE WHEN "
          + TESTED_ASSET_COUNT
          + " = 0 THEN NULL"
          + " WHEN inject_expectation_group THEN "
          + SCORE_WHEN_ANY_ASSET_SUCCEEDS
          + " ELSE "
          + SCORE_WHEN_ALL_ASSETS_SUCCEED
          + " END "
          + GROUP_ASSET_ROWS_FROM
          + " AND NOT ("
          + UNTESTED_ASSET_CONDITION
          + ")";

  private static final String ASSET_GROUP_ROW_CONDITION =
      "asset_group_id IS NOT NULL AND asset_id IS NULL AND agent_id IS NULL"
          + " AND inject_expectation_expected_score IS NOT NULL";

  public static final String VISIBLE_SCORE =
      "(CASE WHEN "
          + ASSET_GROUP_ROW_CONDITION
          + " THEN ("
          + GROUP_SCORE_SUBQUERY
          + ") ELSE inject_expectation_score END)";

  private AssetGroupScoreFormula() {}
}
