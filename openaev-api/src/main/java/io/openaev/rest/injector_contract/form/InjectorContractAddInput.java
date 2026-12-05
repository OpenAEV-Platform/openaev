package io.openaev.rest.injector_contract.form;

import static io.openaev.config.AppConfig.MANDATORY_MESSAGE;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class InjectorContractAddInput {

  @NotBlank(message = MANDATORY_MESSAGE)
  @JsonProperty("contract_id")
  private String id;

  @JsonProperty("external_contract_id")
  private String externalId;

  @NotBlank(message = MANDATORY_MESSAGE)
  @JsonProperty("injector_id")
  private String injectorId;

  @JsonProperty("contract_manual")
  private boolean manual = false;

  @JsonProperty("contract_labels")
  private Map<String, String> labels;

  @JsonProperty("contract_attack_patterns_ids")
  private List<String> attackPatternsIds = new ArrayList<>();

  @JsonProperty("contract_attack_patterns_external_ids")
  private List<String> attackPatternsExternalIds = new ArrayList<>();

  @JsonProperty("contract_vulnerability_ids")
  private List<String> vulnerabilityIds = new ArrayList<>();

  @JsonProperty("contract_vulnerability_external_ids")
  private List<String> vulnerabilityExternalIds = new ArrayList<>();

  @NotBlank(message = MANDATORY_MESSAGE)
  @JsonProperty("contract_content")
  private String content;

  // Indicates whether this contract can be used to create an atomic testing inject.
  // Fixes a bug due to a new version of jackson and lombok
  // cf: https://github.com/projectlombok/lombok/issues/3978
  @Getter(onMethod_ = @JsonProperty("is_atomic_testing"))
  @JsonProperty("is_atomic_testing")
  private boolean isAtomicTesting = true;

  @JsonProperty("contract_platforms")
  private String[] platforms = new String[0];

  @NotNull(message = MANDATORY_MESSAGE)
  @JsonProperty("contract_domains")
  private Set<InjectorContractDomainDTO> domains;

  // Default execution threshold of the contract's injects, in minutes; null uses the platform's.
  @Min(value = 1L, message = "The value must be between 1 and 1440")
  @Max(value = 1440L, message = "The value must be between 1 and 1440")
  @JsonProperty("contract_execution_threshold_minutes")
  private Integer executionThresholdMinutes;
}
