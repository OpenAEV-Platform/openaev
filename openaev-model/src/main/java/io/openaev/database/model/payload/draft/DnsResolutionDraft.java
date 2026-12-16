package io.openaev.database.model.payload.draft;

import io.openaev.database.model.DnsResolution;
import jakarta.persistence.Column;
import jakarta.persistence.DiscriminatorValue;
import jakarta.persistence.Entity;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Entity
@DiscriminatorValue(DnsResolution.DNS_RESOLUTION_TYPE)
public class DnsResolutionDraft extends PayloadDraft {

  @Column(name = "dns_resolution_hostname")
  @NotNull
  private String hostname;
}
