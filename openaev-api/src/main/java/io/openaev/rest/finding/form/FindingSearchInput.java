package io.openaev.rest.finding.form;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.utils.pagination.SearchPaginationInput;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Set;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.SuperBuilder;

/** A findings search, which also chooses the deprecated attributes its rows carry. */
@Getter
@Setter
@NoArgsConstructor
@SuperBuilder
@EqualsAndHashCode(callSuper = true)
public class FindingSearchInput extends SearchPaginationInput {

  @Schema(
      description =
          "Deprecated attributes to fill in each row: absent for all of them (what the clients"
              + " that predate this field read), empty for none. This only shapes the rows: it"
              + " never filters or sorts.")
  @ArraySchema(schema = @Schema(implementation = FindingSimpleDeprecatedAttribute.class))
  @JsonProperty("included_attribute_values")
  private Set<FindingSimpleDeprecatedAttribute> includedAttributeValues;
}
