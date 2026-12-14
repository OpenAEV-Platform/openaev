package io.openaev.database.model;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.io.Serial;
import java.io.Serializable;
import lombok.EqualsAndHashCode;
import lombok.Getter;

@Getter
@EqualsAndHashCode
@Embeddable
public class SpringSessionAttributeId implements Serializable {

  @Serial private static final long serialVersionUID = 1L;

  @Column(name = "session_primary_id")
  private String sessionPrimaryId;

  @Column(name = "attribute_name")
  private String attributeName;
}
