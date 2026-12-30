package io.openaev.engine.security;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.annotation.Indexable;
import io.openaev.config.MarkedTable;
import io.openaev.config.MarkingDerivedTables;
import io.openaev.engine.model.EsBase;
import io.openaev.engine.model.finding.EsFinding;
import io.openaev.engine.model.injectexpectation.EsInjectExpectation;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;

/**
 * The registry must describe every indexed type, and only with fields that exist: a type missing
 * from it is unreadable by any restricted reader, and a misspelled field silently filters nothing.
 */
@DisplayName("Engine security registry")
class EngineSecurityRegistryTest {

  /** The tables derived from assets (SQL) whose rows an indexed type carries, and that type. */
  private static final Map<String, Class<? extends EsBase>> INDEXED_DERIVED_TABLES =
      Map.of(
          "injects_expectations", EsInjectExpectation.class,
          "findings", EsFinding.class);

  /**
   * The tables derived from assets that no indexed type stands for: their rows reach the engine
   * only through the types above, or not at all.
   */
  private static final Set<String> NOT_INDEXED_DERIVED_TABLES =
      Set.of(
          "injects_assets",
          "asset_groups_assets",
          "assets_links",
          "finding_locations",
          "finding_occurrences",
          "agents",
          "execution_traces",
          "mitigations",
          "assets_owners");

  static Map<String, Class<?>> indexedTypes() throws ClassNotFoundException {
    ClassPathScanningCandidateComponentProvider scanner =
        new ClassPathScanningCandidateComponentProvider(false);
    scanner.addIncludeFilter(new AnnotationTypeFilter(Indexable.class));
    Map<String, Class<?>> types = new java.util.HashMap<>();
    for (BeanDefinition definition : scanner.findCandidateComponents("io.openaev.engine.model")) {
      Class<?> type = Class.forName(definition.getBeanClassName());
      if (EsBase.class.isAssignableFrom(type)) {
        types.put(type.getAnnotation(Indexable.class).index(), type);
      }
    }
    return types;
  }

  static Set<String> fieldNames(Class<?> type) {
    List<Field> fields = new ArrayList<>();
    for (Class<?> current = type; current != null; current = current.getSuperclass()) {
      fields.addAll(List.of(current.getDeclaredFields()));
    }
    return fields.stream().map(Field::getName).collect(Collectors.toSet());
  }

  @Test
  @DisplayName("given every indexed type, should be registered")
  void given_everyIndexedType_should_beRegistered() throws ClassNotFoundException {
    // -- ACT --
    Set<String> indexed = indexedTypes().keySet();

    // -- ASSERT --
    assertThat(EngineSecurityRegistry.entities().keySet()).containsAll(indexed);
  }

  @Test
  @DisplayName("given a registered type, should only name fields of its document")
  void given_registeredType_should_onlyNameExistingFields() throws ClassNotFoundException {
    // -- ARRANGE --
    Map<String, Class<?>> types = indexedTypes();

    // -- ACT / ASSERT --
    EngineSecurityRegistry.entities()
        .forEach(
            (entity, security) -> {
              Set<String> fields = fieldNames(types.get(entity));
              assertThat(fields).as(entity + " asset fields").containsAll(security.assetFields());
              assertThat(fields)
                  .as(entity + " linked asset fields")
                  .containsAll(security.linkedAssetFields());
              assertThat(fields)
                  .as(entity + " grant keys")
                  .containsAll(
                      security.grantKeys().stream()
                          .map(EngineSecurityRegistry.GrantKeyField::field)
                          .toList());
            });
  }

  @Test
  @DisplayName("given a table derived from assets, should say whether the engine indexes it")
  void given_derivedTable_should_beClassifiedAsIndexedOrNot() {
    // -- ARRANGE --
    Set<String> derived =
        MarkingDerivedTables.ALL.stream().map(MarkedTable::table).collect(Collectors.toSet());
    Set<String> classified = new HashSet<>(INDEXED_DERIVED_TABLES.keySet());
    classified.addAll(NOT_INDEXED_DERIVED_TABLES);

    // -- ASSERT --
    // A new derived table must be classified here: when an indexed type carries its rows, the
    // registry must hide that type's documents with their asset, as the SQL hides the rows.
    assertThat(derived).containsExactlyInAnyOrderElementsOf(classified);
  }

  @Test
  @DisplayName(
      "given an indexed type of a table derived from assets, should hide it with its asset")
  void given_indexedDerivedType_should_declareItsAssetFields() {
    INDEXED_DERIVED_TABLES.forEach(
        (table, type) -> {
          // -- ACT --
          EngineSecurityRegistry.EntitySecurity security =
              EngineSecurityRegistry.get(type.getAnnotation(Indexable.class).index());

          // -- ASSERT --
          assertThat(security).as(table + " is indexed as " + type.getSimpleName()).isNotNull();
          assertThat(
                  Stream.concat(
                          security.assetFields().stream(), security.linkedAssetFields().stream())
                      .toList())
              .as(type.getSimpleName() + " hidden with its asset, like " + table + " in SQL")
              .isNotEmpty();
        });
  }
}
