package io.openaev.database.model;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

/**
 * A serialized attribute of a session, as Spring Session stores it. Read only, with its session row
 * deleted by the database cascade.
 */
@Entity
@Immutable
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "spring_session_attributes")
public class SpringSessionAttribute {

  @EmbeddedId private SpringSessionAttributeId id;

  @Column(name = "attribute_bytes")
  private byte[] bytes;
}
