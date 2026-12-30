package io.openaev.database.model;

import static java.time.Instant.now;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import io.hypersistence.utils.hibernate.type.json.JsonType;
import io.openaev.database.audit.ModelBaseListener;
import io.openaev.helper.MonoIdSerializer;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.*;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.Map;
import lombok.Data;
import org.hibernate.annotations.Type;
import org.hibernate.annotations.UuidGenerator;

@Data
@Entity
@Table(name = "injects_expectations_traces")
@EntityListeners(ModelBaseListener.class)
public class InjectExpectationTrace implements Base {

  @Id
  @NotBlank
  @GeneratedValue(generator = "UUID")
  @UuidGenerator
  @Column(name = "inject_expectation_trace_id")
  @JsonProperty("inject_expectation_trace_id")
  private String id;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "inject_expectation_trace_expectation")
  @JsonSerialize(using = MonoIdSerializer.class)
  @JsonProperty("inject_expectation_trace_expectation")
  @Schema(implementation = String.class)
  private BaseInjectExpectation injectExpectation;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "inject_expectation_trace_source_id")
  @JsonSerialize(using = MonoIdSerializer.class)
  @JsonProperty("inject_expectation_trace_source_id")
  @Schema(implementation = String.class)
  private SecurityPlatform securityPlatform;

  @Column(name = "inject_expectation_trace_alert_name")
  @JsonProperty("inject_expectation_trace_alert_name")
  private String alertName;

  @Column(name = "inject_expectation_trace_alert_link")
  @JsonProperty("inject_expectation_trace_alert_link")
  private String alertLink;

  @JsonProperty("inject_expectation_trace_date")
  @Column(name = "inject_expectation_trace_date")
  private Instant alertDate;

  /** How a Logging trace matched the attack. Null for Detection and Prevention traces. */
  @Column(name = "inject_expectation_trace_match_type")
  @JsonProperty("inject_expectation_trace_match_type")
  @Enumerated(EnumType.STRING)
  private LOGGING_MATCH_TYPE matchType;

  public enum LOGGING_MATCH_TYPE {
    /** The event carries the implant marker of the execution: strong evidence. */
    MARKER,
    /**
     * The event only carries an IP of the source host within the execution window: weak evidence.
     */
    SOURCE_IP,
    /** The event only carries the target IP within the execution window: weak evidence. */
    TARGET_IP
  }

  /**
   * Details the collector gives about the event or alert behind the trace, such as {@code event_id}
   * or {@code host}. The platform reads them here instead of from the collector's link. Null when
   * the collector sends none.
   */
  @Type(JsonType.class)
  @Column(name = "inject_expectation_trace_metadata", columnDefinition = "jsonb")
  @JsonProperty("inject_expectation_trace_metadata")
  private Map<String, Object> metadata;

  /** Whether the collector dropped events of this expectation beyond the number it sends. */
  @JsonIgnore
  public boolean isTruncated() {
    return metadata != null && "true".equals(metadata.get("truncated"));
  }

  @Column(name = "inject_expectation_trace_created_at")
  @JsonProperty("inject_expectation_trace_created_at")
  @NotNull
  private Instant createdAt = now();

  @Column(name = "inject_expectation_trace_updated_at")
  @JsonProperty("inject_expectation_trace_updated_at")
  @NotNull
  private Instant updatedAt = now();
}
