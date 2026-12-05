package io.openaev.rest.inject.form;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.api.chaining.DataInputStep;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Injector;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.Tenant;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import lombok.Getter;
import lombok.Setter;

@Setter
@Getter
public class InjectInput implements DataInputStep {

  @NotBlank
  @JsonProperty("inject_title")
  private String title;

  @JsonProperty("inject_description")
  private String description;

  @JsonProperty("inject_injector_contract")
  private String injectorContract;

  @JsonProperty("inject_injector")
  private String injectorId;

  @JsonProperty("inject_content")
  private ObjectNode content;

  @JsonProperty("inject_depends_on")
  private List<InjectDependencyInput> dependsOn = new ArrayList<>();

  @Min(value = 0L, message = "The value must be positive")
  @JsonProperty("inject_depends_duration")
  private Long dependsDuration;

  @Min(value = 1L, message = "The value must be between 1 and 1440")
  @Max(value = 1440L, message = "The value must be between 1 and 1440")
  @JsonProperty("inject_execution_threshold_minutes")
  private Integer executionThresholdMinutes;

  @JsonProperty("inject_teams")
  private List<String> teams = new ArrayList<>();

  @JsonProperty("inject_assets")
  private List<String> assets = new ArrayList<>();

  @JsonProperty("inject_asset_groups")
  private List<String> assetGroups = new ArrayList<>();

  @JsonProperty("inject_secret_references")
  private List<String> secretReferences = new ArrayList<>();

  @JsonProperty("inject_documents")
  private List<InjectDocumentInput> documents = new ArrayList<>();

  @JsonProperty("inject_all_teams")
  private boolean allTeams = false;

  @JsonProperty("inject_country")
  private String country;

  @JsonProperty("inject_city")
  private String city;

  @JsonProperty("inject_tags")
  private List<String> tagIds = new ArrayList<>();

  @JsonProperty("inject_enabled")
  private boolean enabled = true;

  public Inject toInject(
      @NotNull final Tenant tenant,
      @NotNull final InjectorContract injectorContract,
      @NotNull final Injector injector) {
    Inject inject = new Inject();
    inject.setTenant(Objects.requireNonNull(tenant, "an inject names the tenant of its parent"));
    inject.setTitle(getTitle());
    inject.setDescription(getDescription());
    inject.setContent(getContent());
    inject.setInjectorContract(injectorContract);
    inject.setInjector(injector);
    inject.setDependsDuration(getDependsDuration());
    inject.setExecutionThresholdMinutes(getExecutionThresholdMinutes());
    inject.setAllTeams(isAllTeams());
    inject.setCountry(getCountry());
    inject.setCity(getCity());
    inject.setEnabled(isEnabled());
    return inject;
  }
}
