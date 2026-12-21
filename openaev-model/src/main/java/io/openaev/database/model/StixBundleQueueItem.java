package io.openaev.database.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import io.openaev.database.audit.ModelBaseListener;
import io.openaev.helper.MonoIdSerializer;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.*;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.annotations.UuidGenerator;

@Entity
@Table(name = "stix_bundle_queue_items")
@EntityListeners(ModelBaseListener.class)
@Getter
@Setter
public class StixBundleQueueItem implements TenantBase {
  @Id
  @Column(name = "stix_bundle_queue_item_id")
  @GeneratedValue(generator = "UUID")
  @UuidGenerator
  @JsonProperty("stix_bundle_queue_item_id")
  @NotBlank
  @Schema(description = "Unique identifier of the STIX bundle queue item")
  private String id;

  @Column(name = "stix_bundle_queue_item_contents")
  @JsonProperty("stix_bundle_queue_item_contents")
  @Schema(description = "Contents of the STIX bundle queue item")
  @NotBlank
  private String contents;

  @Column(name = "stix_bundle_queue_item_processing_status")
  @Enumerated(EnumType.STRING)
  @NotNull
  @JsonProperty("stix_bundle_queue_item_processing_status")
  @Schema(description = "Processing status of the STIX bundle queue item")
  private StixBundleQueueItemProcessingStatus processingStatus;

  @Column(name = "stix_bundle_queue_item_last_processed_at")
  @JsonProperty("stix_bundle_queue_item_last_processed_at")
  private Instant lastProcessedAt;

  @CreationTimestamp
  @Column(name = "stix_bundle_queue_item_created_at", updatable = false)
  @JsonProperty("stix_bundle_queue_item_created_at")
  private Instant createdAt;

  @UpdateTimestamp
  @Column(name = "stix_bundle_queue_item_updated_at")
  @JsonProperty("stix_bundle_queue_item_updated_at")
  private Instant updatedAt;

  @ManyToOne
  @JoinColumn(name = "stix_bundle_queue_item_user")
  @JsonSerialize(using = MonoIdSerializer.class)
  @Schema(type = "string")
  @NotNull
  @JsonProperty("stix_bundle_queue_item_user")
  private User user;

  @ManyToOne
  @JoinColumn(name = "tenant_id", updatable = false, nullable = false)
  @JsonIgnore
  private Tenant tenant;

  /** Engine internals: not broadcast, so that the queue cleanup can delete them in bulk. */
  @Override
  @JsonIgnore
  public boolean isListened() {
    return false;
  }
}
