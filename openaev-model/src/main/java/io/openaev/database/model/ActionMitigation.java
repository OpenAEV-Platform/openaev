package io.openaev.database.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.JoinColumnOrFormula;
import org.hibernate.annotations.JoinColumnsOrFormulas;
import org.hibernate.annotations.JoinFormula;

/**
 * A mitigation template written on an action, by a person or the AI. Every inject of the action
 * shows it, after the mitigations written for the inject itself.
 */
@Getter
@Setter
@Entity
@DiscriminatorValue(ActionMitigation.TYPE)
public class ActionMitigation extends Mitigation {

  public static final String TYPE = "ACTION";

  // The contract key is (id, tenant): the tenant side comes from this row's own tenant column.
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumnsOrFormulas({
    @JoinColumnOrFormula(
        column =
            @JoinColumn(
                name = "mitigation_injector_contract_id",
                referencedColumnName = "injector_contract_id",
                updatable = false)),
    @JoinColumnOrFormula(
        formula = @JoinFormula(value = "tenant_id", referencedColumnName = "tenant_id"))
  })
  @JsonIgnore
  @NotNull
  private InjectorContract injectorContract;

  // Not sent on the live stream: the stream would skip the license and preview feature checks
  // that hide an action mitigation in the API.
  @Override
  @JsonIgnore
  public boolean isListened() {
    return false;
  }
}
