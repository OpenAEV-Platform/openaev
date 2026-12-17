package io.openaev.utilstest;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.AssertionsForClassTypes.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.annotation.Queryable;
import io.openaev.database.model.Filters;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectorContract;
import io.openaev.schema.PropertySchema;
import io.openaev.schema.SchemaUtils;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.metamodel.EntityType;
import java.util.List;
import java.util.Set;
import lombok.Getter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

@Transactional
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Schema Utils tests")
public class SchemaUtilsTest extends IntegrationTest {
  @Test
  @DisplayName(
      "When override operators are set on Queryable, PropertySchema has these operators set")
  public void WhenOverrideOperatorsAreSetOnQueryable_PropertySchemaHasTheseOperatorsSet() {
    List<Filters.FilterOperator> expectedOperators =
        List.of(Filters.FilterOperator.eq, Filters.FilterOperator.contains);

    @Getter
    class TestClass {
      @Queryable(
          filterable = true,
          overrideOperators = {Filters.FilterOperator.eq, Filters.FilterOperator.contains})
      private String stringAttribute;

      @Queryable(filterable = true)
      private boolean booleanAttribute;
    }

    List<PropertySchema> propertySchemas = SchemaUtils.schema(TestClass.class);

    PropertySchema stringAttribute =
        propertySchemas.stream()
            .filter(ps -> ps.getName().equals("stringAttribute"))
            .findFirst()
            .get();
    assertThat(stringAttribute.getOverrideOperators()).isEqualTo(expectedOperators);

    PropertySchema booleanAttribute =
        propertySchemas.stream()
            .filter(ps -> ps.getName().equals("booleanAttribute"))
            .findFirst()
            .get();
    assertThat(booleanAttribute.getOverrideOperators()).isEqualTo(List.of());
  }

  @Test
  @DisplayName(
      "When clazz is NOT set on queryable method returning array-like, PropertySchema has correct type")
  public void wheClazzIsNotSetOnQueryableMethodReturningArrayLike_PropertySchemaHasCorrectType() {
    Class<?> expectedType = Set.class;

    @Getter
    class TestClass {
      @Queryable(filterable = true)
      private Set<String> getStrings() {
        return Set.of();
      }
    }

    List<PropertySchema> propertySchemas = SchemaUtils.schema(TestClass.class);

    PropertySchema stringAttribute =
        propertySchemas.stream().filter(ps -> ps.getName().equals("getStrings")).findFirst().get();
    assertThat(stringAttribute.getType()).isEqualTo(expectedType);
  }

  @Test
  @DisplayName(
      "When clazz is set on queryable method returning array-like, PropertySchema has correct type")
  public void wheClazzIsSetOnQueryableMethodReturningArrayLike_PropertySchemaHasCorrectType() {
    Class<?> expectedType = String[].class;

    @Getter
    class TestClass {
      @Queryable(filterable = true, clazz = String[].class)
      private Set<String> getStrings() {
        return Set.of();
      }
    }

    List<PropertySchema> propertySchemas = SchemaUtils.schema(TestClass.class);

    PropertySchema stringAttribute =
        propertySchemas.stream().filter(ps -> ps.getName().equals("getStrings")).findFirst().get();
    assertThat(stringAttribute.getType()).isEqualTo(expectedType);
  }

  @Test
  @DisplayName(
      "When refEnumClazz is NOT set on queryable method returning array-like, PropertySchema has correct type")
  public void
      wheRefEnumClazzIsNotSetOnQueryableMethodReturningArrayLike_PropertySchemaHasCorrectType() {
    @Getter
    class TestClass {
      @Queryable(filterable = true)
      private Set<String> getOptions() {
        return Set.of();
      }
    }

    List<PropertySchema> propertySchemas = SchemaUtils.schema(TestClass.class);

    PropertySchema stringAttribute =
        propertySchemas.stream().filter(ps -> ps.getName().equals("getOptions")).findFirst().get();
    assertThat(stringAttribute.getAvailableValues()).isNull();
  }

  @Test
  @DisplayName(
      "When refEnumClazz is set on queryable method returning array-like, PropertySchema has correct type")
  public void
      wheRefEnumClazzIsSetOnQueryableMethodReturningArrayLike_PropertySchemaHasCorrectType() {
    List<String> expectedAvailableValues = List.of("A", "B", "C");

    enum TestEnum {
      A,
      B,
      C
    }
    @Getter
    class TestClass {
      @Queryable(filterable = true, refEnumClazz = TestEnum.class)
      private Set<String> getOptions() {
        return Set.of();
      }
    }

    List<PropertySchema> propertySchemas = SchemaUtils.schema(TestClass.class);

    PropertySchema stringAttribute =
        propertySchemas.stream().filter(ps -> ps.getName().equals("getOptions")).findFirst().get();
    assertThat(stringAttribute.getAvailableValues()).isEqualTo(expectedAvailableValues);
  }

  @Test
  @DisplayName("InjectorContract schema exposes payload status as a filterable enum")
  public void injectorContractSchema_ExposesPayloadStatusFilter() throws ClassNotFoundException {
    PropertySchema payloadStatusProperty =
        SchemaUtils.schemaWithSubtypes(InjectorContract.class).stream()
            .filter(ps -> "injector_contract_payload_status".equals(ps.getJsonName()))
            .findFirst()
            .orElseThrow();

    assertThat(payloadStatusProperty.isFilterable()).isTrue();
    assertThat(payloadStatusProperty.getAvailableValues())
        .isEqualTo(List.of("UNVERIFIED", "VERIFIED", "DEPRECATED"));
  }

  @Nested
  @DisplayName("Queryable paths")
  class QueryablePaths {

    @Autowired private EntityManagerFactory entityManagerFactory;

    @Test
    @DisplayName("Given paths with a single element on a field, should refuse the schema")
    void given_singleElementPathsOnField_should_refuseTheSchema() {
      @Getter
      class TestClass {
        @Queryable(filterable = true, paths = "relation.id")
        private String attribute;
      }

      assertThatThrownBy(() -> SchemaUtils.schema(TestClass.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(TestClass.class.getName() + ".attribute")
          .hasMessageContaining("use path = \"relation.id\"");
    }

    @Test
    @DisplayName("Given paths with a single element on a method, should refuse the schema")
    void given_singleElementPathsOnMethod_should_refuseTheSchema() {
      class TestClass {
        @Queryable(
            filterable = true,
            paths = {"relation.ids"},
            clazz = String[].class)
        private Set<String> getIds() {
          return Set.of();
        }
      }

      assertThatThrownBy(() -> SchemaUtils.schema(TestClass.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(TestClass.class.getName() + ".getIds")
          .hasMessageContaining("use path = \"relation.ids\"");
    }

    @Test
    @DisplayName("Given a single path or several paths, should build the schema with them")
    void given_pathOrSeveralPaths_should_buildTheSchema() {
      @Getter
      class TestClass {
        @Queryable(filterable = true, path = "relation.id")
        private String singlePath;

        @Queryable(
            filterable = true,
            paths = {"first.id", "second.id"})
        private String severalPaths;
      }

      List<PropertySchema> propertySchemas = SchemaUtils.schema(TestClass.class);

      PropertySchema singlePath =
          propertySchemas.stream()
              .filter(ps -> ps.getName().equals("singlePath"))
              .findFirst()
              .orElseThrow();
      assertThat(singlePath.getPath()).isEqualTo("relation.id");
      PropertySchema severalPaths =
          propertySchemas.stream()
              .filter(ps -> ps.getName().equals("severalPaths"))
              .findFirst()
              .orElseThrow();
      assertThat(severalPaths.getPaths()).isEqualTo(new String[] {"first.id", "second.id"});
    }

    @Test
    @DisplayName(
        "Given the domains filters of an inject and a contract, should resolve them on path")
    void given_domainsFilters_should_resolveThemOnPath() throws ClassNotFoundException {
      PropertySchema injectDomains =
          SchemaUtils.schemaWithSubtypes(Inject.class).stream()
              .filter(ps -> "inject_contract_domains".equals(ps.getJsonName()))
              .findFirst()
              .orElseThrow();
      assertThat(injectDomains.getPath()).isEqualTo("injectorContract.domains.id");

      PropertySchema contractDomains =
          SchemaUtils.schemaWithSubtypes(InjectorContract.class).stream()
              .filter(ps -> "injector_contract_domains".equals(ps.getJsonName()))
              .findFirst()
              .orElseThrow();
      assertThat(contractDomains.getPath()).isEqualTo("domains.id");
    }

    @Test
    @DisplayName("Given every JPA entity, should build its schema without an invalid Queryable")
    void given_everyEntity_should_buildItsSchema() {
      for (EntityType<?> entity : entityManagerFactory.getMetamodel().getEntities()) {
        assertThatCode(() -> SchemaUtils.schema(entity.getJavaType()))
            .as(entity.getJavaType().getName())
            .doesNotThrowAnyException();
      }
    }
  }
}
