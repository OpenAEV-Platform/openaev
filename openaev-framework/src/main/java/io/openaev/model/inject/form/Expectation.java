package io.openaev.model.inject.form;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.database.model.BaseInjectExpectation;
import io.openaev.database.model.SecurityPlatform;
import java.util.ArrayList;
import java.util.List;
import lombok.Data;

/**
 * Form model representing expectation configuration from user input.
 *
 * <p>This class captures expectation parameters as provided by users through the injection form. It
 * is used as input to create the appropriate expectation instances (Detection, Prevention, Manual,
 * etc.).
 *
 * <p>This is a data transfer object (DTO) that is deserialized from JSON form submissions and then
 * used to construct domain expectation objects.
 */
@Data
@JsonAutoDetect(
    getterVisibility = JsonAutoDetect.Visibility.NONE,
    isGetterVisibility = JsonAutoDetect.Visibility.NONE)
public class Expectation {

  /** The type of expectation to create. */
  @JsonProperty("expectation_type")
  private BaseInjectExpectation.EXPECTATION_TYPE type;

  /** Display name for this expectation. */
  @JsonProperty("expectation_name")
  private String name;

  /** Detailed description of the expectation. */
  @JsonProperty("expectation_description")
  private String description;

  /** The score value when this expectation is fulfilled (0-100). */
  @JsonProperty("expectation_score")
  private Double score;

  /** Whether this expectation should be evaluated as part of a group. */
  @JsonProperty("expectation_expectation_group")
  private boolean expectationGroup;

  /** Time in seconds after which this expectation automatically expires. */
  @JsonProperty("expectation_expiration_time")
  private Long expirationTime;

  /**
   * Whether this expectation type is limited to one selection per inject.
   *
   * <p>Only relevant for available expectations exposed in the injector contract. MANUAL
   * expectations are not limited (can be added multiple times); all other types are limited to a
   * single selection.
   */
  @JsonProperty("expectation_is_multi_selectable")
  private boolean multiSelectable;

  @JsonProperty("expectation_is_predefined")
  private boolean predefined;

  /**
   * Optional display order of this expectation within its inject, ascending. Lets a contract
   * declare the logical sequence of its expectations (e.g. a phishing action orders its human steps
   * email {@literal ->} link {@literal ->} submission) instead of relying on an incidental
   * alphabetical sort. {@code null} means unordered - the reader then falls back to name / id, so
   * every other contract is unaffected.
   */
  @JsonProperty("expectation_order")
  private Integer order;

  /**
   * Security platform types expected to fulfil this expectation.
   *
   * <p>When non-empty, the platform focuses the detection/prevention result on collectors of those
   * types only (instead of every connected security platform). An empty list means "any security
   * platform" (unchanged behaviour), and is typical for MANUAL expectations.
   */
  @JsonProperty("expectation_expected_security_platform_types")
  private List<SecurityPlatform.SECURITY_PLATFORM_TYPE> expectedSecurityPlatformTypes =
      new ArrayList<>();

  /**
   * Ids of the teams evaluated on this (human) expectation. Empty means every team of the inject,
   * as before. All the teams of the inject still receive the inject: the selection only decides
   * which teams get an expectation. Ignored by technical expectations.
   */
  @JsonProperty("expectation_team_ids")
  private List<String> teamIds = new ArrayList<>();
}
