package io.openaev.database.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.hypersistence.utils.hibernate.type.array.StringArrayType;
import io.openaev.database.audit.ModelBaseListener;
import io.openaev.xtmhub.XtmHubCommercialModel;
import io.openaev.xtmhub.XtmHubRegistrationStatus;
import jakarta.persistence.*;
import java.time.LocalDateTime;
import java.util.Objects;
import lombok.Data;
import lombok.Getter;
import org.hibernate.annotations.Type;
import org.hibernate.annotations.UuidGenerator;

@Data
@Entity
@Table(name = "tenant_xtmhub_registrations")
@EntityListeners({ModelBaseListener.class})
// tenant_xtmhub_registrations is fully on v2 tenant isolation (TenantStatementInspector +
// can_access_tenant). Do NOT restore the v1 @Filter or TenantBaseListener: reads are scoped by the
// inspector and writes are attributed explicitly by TenantWriteScopeResolver in XtmHubService.
public class TenantXtmHubRegistration implements TenantBase {

  public static final int ORGANIZATION_NAME_MAX_LENGTH = 255;

  @Id
  @Column(name = "registration_id")
  @GeneratedValue(generator = "UUID")
  @UuidGenerator
  @JsonProperty("registration_id")
  private String id;

  @Column(name = "registration_token")
  @JsonProperty("registration_token")
  private String token;

  @Column(name = "registration_date")
  @JsonProperty("registration_date")
  private LocalDateTime registrationDate;

  @Enumerated(EnumType.STRING)
  @Column(name = "registration_status")
  @JsonProperty("registration_status")
  private XtmHubRegistrationStatus registrationStatus;

  @Column(name = "registration_user_id")
  @JsonProperty("registration_user_id")
  private String registrationUserId;

  @Column(name = "registration_user_name")
  @JsonProperty("registration_user_name")
  private String registrationUserName;

  @Column(name = "registration_last_connectivity_check")
  @JsonProperty("registration_last_connectivity_check")
  private LocalDateTime lastConnectivityCheck;

  @Column(name = "registration_connectivity_email_eligible")
  @JsonProperty("registration_connectivity_email_eligible")
  private boolean connectivityEmailEligible = true;

  @Enumerated(EnumType.STRING)
  @Column(name = "registration_commercial_model")
  @JsonProperty("registration_commercial_model")
  private XtmHubCommercialModel commercialModel;

  @Column(name = "registration_organization_name", length = ORGANIZATION_NAME_MAX_LENGTH)
  @JsonProperty("registration_organization_name")
  private String organizationName;

  // The news feed types XTM Hub provisions, as it sent them: stored raw so a type this version does
  // not know yet is kept for the next one.
  @Type(StringArrayType.class)
  @Column(name = "registration_available_news_feed_types", columnDefinition = "text[]")
  @JsonProperty("registration_available_news_feed_types")
  private String[] availableNewsFeedTypes = new String[0];

    @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "tenant_id", updatable = false, nullable = false)
  @JsonIgnore
  private Tenant tenant;

  @Getter(onMethod_ = @JsonIgnore)
  @Transient
  private final ResourceType resourceType = ResourceType.XTM_HUB_REGISTRATION;

  @Override
  public boolean equals(Object o) {
    if (this == o) return true;
    if (o == null || !Base.class.isAssignableFrom(o.getClass())) return false;
    Base base = (Base) o;
    return id != null && id.equals(base.getId());
  }

  @Override
  public int hashCode() {
    return Objects.hash(id);
  }
}
