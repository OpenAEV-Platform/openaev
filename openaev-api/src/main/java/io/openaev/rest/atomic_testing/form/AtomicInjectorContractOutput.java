package io.openaev.rest.atomic_testing.form;

import static io.openaev.database.model.InjectorContract.INJECTOR_CONTRACT_CONTENT;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.database.audit.AuditLogIgnore;
import io.openaev.database.converter.ContentConverter;
import io.openaev.database.model.Endpoint;
import io.openaev.rest.payload.output.PayloadSimple;
import jakarta.persistence.Convert;
import jakarta.validation.constraints.NotBlank;
import java.util.*;
import lombok.Builder;
import lombok.Getter;
import lombok.Setter;

@Setter
@Getter
@Builder
public class AtomicInjectorContractOutput {

  @JsonProperty("injector_contract_id")
  @NotBlank
  private String id;

  @JsonProperty(INJECTOR_CONTRACT_CONTENT)
  @NotBlank
  @AuditLogIgnore
  private String content;

  @JsonProperty("convertedContent")
  @Convert(converter = ContentConverter.class)
  @AuditLogIgnore
  private ObjectNode convertedContent;

  @JsonProperty("injector_contract_platforms")
  private Endpoint.PLATFORM_TYPE[] platforms;

  @JsonProperty("injector_contract_payload")
  private PayloadSimple payload;

  @JsonProperty("injector_contract_domains")
  private List<String> domains;

  @Builder.Default
  @JsonProperty("injector_contract_labels")
  @NotBlank
  private Map<String, String> labels = new HashMap<>();
}
