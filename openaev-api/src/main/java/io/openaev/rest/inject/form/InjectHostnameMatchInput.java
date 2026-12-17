package io.openaev.rest.inject.form;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;

/** Host names an injector scanned for an inject, to be matched to the assets of the inventory. */
@Setter
@Getter
public class InjectHostnameMatchInput {

  /** Upper bound of the host names one call may ask about. */
  public static final int MAX_HOSTNAMES = 1000;

  @Schema(description = "Host names to match, compared to the asset hostname case-insensitively")
  @JsonProperty("hostnames")
  @NotNull
  @Size(max = MAX_HOSTNAMES)
  private List<String> hostnames = new ArrayList<>();
}
