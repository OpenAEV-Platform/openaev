package io.openaev.schema;

import static org.springframework.util.StringUtils.hasText;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.annotation.EsQueryable;
import io.openaev.annotation.Indexable;
import io.openaev.annotation.Queryable;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.persistence.Column;
import jakarta.persistence.JoinTable;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public class SchemaUtils {

  private SchemaUtils() {}

  private static final List<Class<?>> REQUIRED_ANNOTATIONS =
      List.of(NotNull.class, NotBlank.class, Email.class);

  private static final String BASE_CLASS_PACKAGE = "io.openaev.database.model";

  private static final ConcurrentHashMap<Class<?>, List<PropertySchema>> cacheMap =
      new ConcurrentHashMap<>();

  private static final ConcurrentHashMap<Class<?>, List<PropertySchema>> withSubtypesCacheMap =
      new ConcurrentHashMap<>();

  // Boolean properties have a closed value set: exposing it lets clients render a
  // select instead of a free-text input (the JPA filter engine already parses
  // "true"/"false" strings for boolean paths).
  private static final List<String> BOOLEAN_AVAILABLE_VALUES = List.of("true", "false");

  private static boolean isBooleanType(Class<?> type) {
    return boolean.class.equals(type) || Boolean.class.equals(type);
  }

  // -- SCHEMA --
  public static List<PropertySchema> schemaWithSubtypes(@NotNull Class<?> clazz)
      throws ClassNotFoundException {
    return withSubtypesCacheMap.computeIfAbsent(clazz, SchemaUtils::computeSchemaWithSubtypes);
  }

  private static List<PropertySchema> computeSchemaWithSubtypes(Class<?> clazz) {
    List<List<PropertySchema>> propertySchemasAll = new ArrayList<>();
    propertySchemasAll.add(schema(clazz));
    propertySchemasAll.addAll(
        SubclassScanner.getSubclasses(BASE_CLASS_PACKAGE, clazz).stream()
            .map(SchemaUtils::schema)
            .toList());

    return propertySchemasAll.stream()
        .flatMap(List::stream)
        .collect(
            Collectors.toMap(
                PropertySchema::getName,
                propertySchema -> propertySchema,
                (existing, replacement) -> existing))
        .values()
        .stream()
        .toList();
  }

  public static List<PropertySchema> schema(@NotNull Class<?> clazz) {
    return cacheMap.computeIfAbsent(clazz, SchemaUtils::computeSchema);
  }

  private static List<PropertySchema> computeSchema(Class<?> clazz) {
    List<PropertySchema> properties = new ArrayList<>();

    while (clazz != null) {
      properties.addAll(computeProperties(clazz, clazz.getDeclaredFields()));
      properties.addAll(computeMethods(clazz, clazz.getDeclaredMethods()));
      clazz = clazz.getSuperclass();
    }

    return properties;
  }

  // -- PROPERTIES --

  private static List<PropertySchema> computeProperties(
      @NotNull Class<?> clazz, @NotNull Field[] fields) {
    return Arrays.stream(fields)
        .map(f -> buildPropertySchemaFromField(clazz, f))
        .collect(Collectors.toList());
  }

  private static PropertySchema buildPropertySchemaFromField(Class<?> clazz, Field field) {
    PropertySchema.PropertySchemaBuilder builder =
        PropertySchema.builder()
            .name(field.getName())
            .type(field.getType())
            .subtype(field.getGenericType())
            .multiple(
                field.getType().isArray() || Collection.class.isAssignableFrom(field.getType()));

    if (field.getType().isEnum()
        || (field.getType().isArray() && field.getType().getComponentType().isEnum())) {
      builder.availableValues(
          getEnumNames(
              field.getType().isArray() ? field.getType().getComponentType() : field.getType()));
    } else if (isBooleanType(field.getType())) {
      builder.availableValues(BOOLEAN_AVAILABLE_VALUES);
    }

    for (Annotation annotation : field.getDeclaredAnnotations()) {
      processAnnotations(clazz, builder, annotation, field);
    }

    return builder.build();
  }

  // -- METHODS --

  private static List<PropertySchema> computeMethods(Class<?> clazz, @NotNull Method[] methods) {
    return Arrays.stream(methods)
        .map(m -> buildPropertySchemaFromMethod(clazz, m))
        .collect(Collectors.toList());
  }

  private static PropertySchema buildPropertySchemaFromMethod(Class<?> clazz, Method method) {
    PropertySchema.PropertySchemaBuilder builder =
        PropertySchema.builder()
            .name(method.getName())
            .type(method.getReturnType())
            .subtype(method.getGenericReturnType())
            .multiple(
                method.getReturnType().isArray()
                    || Collection.class.isAssignableFrom(method.getReturnType()));

    if (method.getReturnType().isEnum()) {
      builder.availableValues(getEnumNames(method.getReturnType()));
    } else if (isBooleanType(method.getReturnType())) {
      builder.availableValues(BOOLEAN_AVAILABLE_VALUES);
    } else if (method.getReturnType().isArray()
        || method.getGenericReturnType() instanceof ParameterizedType) {
      Class enumType = null;
      if (method.getReturnType().isArray()) {
        enumType = method.getReturnType().getComponentType();
      } else {
        Type typeArgument =
            ((ParameterizedType) method.getGenericReturnType()).getActualTypeArguments()[0];
        if (typeArgument instanceof Class<?>) {
          enumType = (Class<?>) typeArgument;
        }
      }
      if (enumType != null && enumType.isEnum()) {
        builder.availableValues(getEnumNames(enumType));
      }
    }

    for (Annotation annotation : method.getDeclaredAnnotations()) {
      processAnnotations(clazz, builder, annotation, method);
    }

    return builder.build();
  }

  private static List<String> getEnumNames(Class<?> enumType) {
    return Arrays.stream(enumType.getEnumConstants())
        .filter(
            constant -> {
              try {
                Field enumField = enumType.getField(((Enum<?>) constant).name());
                return !enumField.isAnnotationPresent(Hidden.class);
              } catch (NoSuchFieldException e) {
                return true;
              }
            })
        .map(Object::toString)
        .toList();
  }

  private static void processAnnotations(
      @NotNull final Class<?> clazz,
      @NotNull final PropertySchema.PropertySchemaBuilder builder,
      @NotNull final Annotation annotation,
      @NotNull final Object member) {

    if (annotation.annotationType().equals(JsonProperty.class)) {
      builder.jsonName(((JsonProperty) annotation).value());
    } else if (annotation.annotationType().equals(Column.class)) {
      builder.unicity(((Column) annotation).unique());
    } else if (REQUIRED_ANNOTATIONS.contains(annotation.annotationType())) {
      builder.mandatory(true);
    } else if (annotation.annotationType().equals(Queryable.class)) {
      Queryable queryable =
          member instanceof Field
              ? ((Field) member).getAnnotation(Queryable.class)
              : ((Method) member).getAnnotation(Queryable.class);
      if (queryable != null) {
        checkPathsHasSeveralElements(clazz, member, queryable);
        String entity =
            clazz.isAnnotationPresent(Indexable.class)
                ? clazz.getAnnotation(Indexable.class).index()
                : clazz.getSimpleName().toLowerCase();
        builder
            .searchable(queryable.searchable())
            .filterable(queryable.filterable())
            .dynamicValues(queryable.dynamicValues())
            .sortable(queryable.sortable())
            .label(queryable.label())
            .entity(entity)
            .path(queryable.path())
            .paths(queryable.paths());
        if (member instanceof Method && queryable.clazz() != Queryable.Unassigned.class) {
          builder.type(queryable.clazz()); // Override
        } else if (hasText(queryable.path()) || queryable.paths().length > 0) {
          builder.type(Queryable.Unassigned.class);
        } else if (!queryable.clazz().equals(Queryable.Unassigned.class)) {
          builder.type(String.class);
        }
        // Enum values from redefinition
        if (!queryable.refEnumClazz().equals(Queryable.Unassigned.class)) {
          builder.availableValues(getEnumNames(queryable.refEnumClazz()));
        }
        if (queryable.overrideOperators() != null) {
          builder.overrideOperators(Arrays.stream(queryable.overrideOperators()).toList());
        }
      }
    } else if (annotation.annotationType().equals(EsQueryable.class)) {
      EsQueryable esQueryable =
          member instanceof Field
              ? ((Field) member).getAnnotation(EsQueryable.class)
              : ((Method) member).getAnnotation(EsQueryable.class);
      if (esQueryable != null) {
        builder.keyword(esQueryable.keyword());
      }
    } else if (annotation.annotationType().equals(JoinTable.class)) {
      builder.joinTable(
          PropertySchema.JoinTable.builder().joinOn(((Field) member).getName()).build());
    }
  }

  /**
   * Refuses a {@code @Queryable} whose {@code paths} holds a single element. The filter and search
   * engines only read {@code paths} when it names two or more JPA paths; with one, they fall back
   * to {@code path} (empty) and then to the member name, so the filter resolves an attribute that
   * does not exist (e.g. {@code getDomains}) and fails at query time. A single path belongs in
   * {@code path}.
   */
  private static void checkPathsHasSeveralElements(
      @NotNull final Class<?> clazz,
      @NotNull final Object member,
      @NotNull final Queryable queryable) {
    if (queryable.paths().length != 1) {
      return;
    }
    String memberName =
        member instanceof Field field ? field.getName() : ((Method) member).getName();
    throw new IllegalStateException(
        "@Queryable on "
            + clazz.getName()
            + "."
            + memberName
            + " declares paths with a single element ("
            + queryable.paths()[0]
            + "): paths is only read with two or more elements, use path = \""
            + queryable.paths()[0]
            + "\" instead");
  }

  public static PropertySchema retrieveProperty(
      List<PropertySchema> propertySchemas, String jsonFieldPath) {
    if (jsonFieldPath.contains(".")) {
      throw new IllegalArgumentException("Deep path is not allowed");
    }

    return propertySchemas.stream()
        .filter(p -> jsonFieldPath.equals(p.getJsonName()))
        .findFirst()
        .orElseThrow(
            () ->
                new IllegalArgumentException(
                    "This path is not handled by Queryable annotation: " + jsonFieldPath));
  }

  public static List<PropertySchema> getSearchableProperties(List<PropertySchema> propertySchemas) {
    return propertySchemas.stream()
        .filter(PropertySchema::isSearchable)
        .collect(Collectors.toList());
  }

  public static List<PropertySchema> getFilterableProperties(List<PropertySchema> propertySchemas) {
    return propertySchemas.stream()
        .filter(PropertySchema::isFilterable)
        .collect(Collectors.toList());
  }

  public static List<PropertySchema> getSortableProperties(List<PropertySchema> propertySchemas) {
    return propertySchemas.stream().filter(PropertySchema::isSortable).collect(Collectors.toList());
  }

  public static boolean isValidClassName(String className) {
    String regex = "^[a-zA-Z_][a-zA-Z0-9_]*$";
    Pattern pattern = Pattern.compile(regex);
    return pattern.matcher(className).matches();
  }
}
