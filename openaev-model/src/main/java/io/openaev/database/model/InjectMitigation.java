package io.openaev.database.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;

/**
 * A mitigation written for one inject, by a person or the AI, usually for an expectation that was
 * not prevented. When it names an asset, a user without clearance for that asset sees neither the
 * mitigation nor its id (the mitigations table follows its asset's marking).
 */
@Getter
@Setter
@Entity
@DiscriminatorValue(InjectMitigation.TYPE)
public class InjectMitigation extends Mitigation {

  public static final String TYPE = "INJECT";

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "mitigation_inject_id", updatable = false)
  @JsonIgnore
  @NotNull
  private Inject inject;

  // The host the mitigation is about; empty when it is about the whole inject.
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "mitigation_asset_id")
  @JsonIgnore
  private Asset asset;

  // Not sent on the live stream: the stream would skip the license and preview feature checks
  // that hide an inject mitigation in the API.
  @Override
  @JsonIgnore
  public boolean isListened() {
    return false;
  }
}
