package io.openaev.search;

import io.openaev.database.model.Base;
import io.openaev.database.model.Capability;
import io.openaev.database.model.TenantBase;
import io.openaev.database.specification.TenantSpecification;
import java.util.List;
import java.util.Set;
import javax.annotation.Nullable;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

// nameAttribute is both searched and displayed as the result name
record SearchableClass<T extends Base>(
    Class<T> clazz,
    JpaSpecificationExecutor<T> repository,
    Capability capability,
    String nameAttribute,
    @Nullable String descriptionAttribute,
    Set<Class<? extends T>> exposedSubclasses,
    @Nullable SearchScope<T> scope) {

  SearchableClass(
      Class<T> clazz,
      JpaSpecificationExecutor<T> repository,
      Capability capability,
      String nameAttribute,
      @Nullable String descriptionAttribute) {
    this(clazz, repository, capability, nameAttribute, descriptionAttribute, Set.of());
  }

  SearchableClass(
      Class<T> clazz,
      JpaSpecificationExecutor<T> repository,
      Capability capability,
      String nameAttribute,
      @Nullable String descriptionAttribute,
      Set<Class<? extends T>> exposedSubclasses) {
    this(
        clazz,
        repository,
        capability,
        nameAttribute,
        descriptionAttribute,
        exposedSubclasses,
        tenantColumnScope(clazz));
  }

  /**
   * The rows of a class with a tenant column belong to their tenant. A class without one has no
   * scope unless its registration names one, and the search answers nothing for it.
   */
  @Nullable
  private static <T extends Base> SearchScope<T> tenantColumnScope(Class<T> clazz) {
    return TenantBase.class.isAssignableFrom(clazz) ? TenantSpecification::fromTenant : null;
  }

  static final String ID = "id";
  static final String TAGS = "tags";
  static final String NAME = "name";
  static final String DESCRIPTION = "description";
  static final String EMAIL = "email";

  List<String> searchAttributes() {
    return List.of(nameAttribute, ID);
  }

  // Exposed subclasses keep their own name in results, others take the searched class name
  String resultClass(Class<?> type) {
    return exposedSubclasses.contains(type) ? type.getSimpleName() : clazz.getSimpleName();
  }
}
