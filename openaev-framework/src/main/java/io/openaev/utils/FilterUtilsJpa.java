package io.openaev.utils;

import static io.openaev.database.model.Filters.FilterMode.and;
import static io.openaev.database.model.Filters.FilterMode.or;
import static io.openaev.schema.SchemaUtils.getFilterableProperties;
import static io.openaev.schema.SchemaUtils.retrieveProperty;
import static io.openaev.utils.JpaUtils.toPath;
import static io.openaev.utils.OperationUtilsJpa.*;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.openaev.database.model.Base;
import io.openaev.database.model.Filters.Filter;
import io.openaev.database.model.Filters.FilterGroup;
import io.openaev.database.model.Filters.FilterMode;
import io.openaev.database.model.Filters.FilterOperator;
import io.openaev.schema.PropertySchema;
import io.openaev.schema.SchemaUtils;
import jakarta.annotation.Nullable;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.*;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.springframework.data.jpa.domain.Specification;

/**
 * Utility class for building JPA Specifications from filter groups.
 *
 * <p>This class provides methods to convert filter definitions into JPA Specifications that can be
 * used with Spring Data repositories for dynamic querying.
 *
 * <p>Supported filter operators:
 *
 * <ul>
 *   <li>{@code eq} - Equals
 *   <li>{@code not_eq} - Not equals
 *   <li>{@code contains} - Contains substring
 *   <li>{@code not_contains} - Does not contain substring
 *   <li>{@code starts_with} - Starts with prefix
 *   <li>{@code not_starts_with} - Does not start with prefix
 *   <li>{@code ends_with} - Ends with suffix
 *   <li>{@code not_ends_with} - Does not end with suffix
 *   <li>{@code empty} - Is null or empty
 *   <li>{@code not_empty} - Is not null or empty
 *   <li>{@code gt}, {@code gte}, {@code lt}, {@code lte} - Date/time and numeric comparisons
 * </ul>
 */
public final class FilterUtilsJpa {

  private FilterUtilsJpa() {
    // Utility class - prevent instantiation
  }

  /** Default page number for pagination. */
  public static final int PAGE_NUMBER_OPTION = 0;

  /** Default page size for pagination. */
  public static final int PAGE_SIZE_OPTION = 100;

  /**
   * Represents a selectable option with an ID and display label.
   *
   * @param id the option identifier
   * @param label the display label
   */
  public record Option(String id, String label) {}

  /** Empty specification that matches all records. */
  public static final Specification<?> EMPTY_SPECIFICATION = (root, query, cb) -> cb.conjunction();

  /**
   * Computes a JPA Specification from a filter group.
   *
   * @param filterGroup the filter group to convert (may be null)
   * @param <T> the entity type
   * @return a Specification representing the filter group, or an empty specification if null
   */
  public static <T> Specification<T> computeFilterGroupJpa(
      @Nullable final FilterGroup filterGroup) {
    return computeFilterGroupJpa(filterGroup, new HashMap<>());
  }

  /**
   * Computes a JPA Specification from a filter group with existing joins.
   *
   * @param filterGroup the filter group to convert (may be null)
   * @param joinMap map of existing joins to reuse
   * @param <T> the entity type
   * @return a Specification representing the filter group, or an empty specification if null
   */
  @SuppressWarnings("unchecked")
  public static <T> Specification<T> computeFilterGroupJpa(
      @Nullable final FilterGroup filterGroup, Map<String, Join<Base, Base>> joinMap) {
    if (filterGroup == null) {
      return (Specification<T>) EMPTY_SPECIFICATION;
    }

    List<Filter> filters = Optional.ofNullable(filterGroup.getFilters()).orElse(List.of());
    if (filters.isEmpty()) {
      return (Specification<T>) EMPTY_SPECIFICATION;
    }

    FilterMode mode = Optional.ofNullable(filterGroup.getMode()).orElse(and);
    List<Specification<T>> specifications =
        filters.stream()
            .map(
                (Function<? super Filter, Specification<T>>)
                    f -> FilterUtilsJpa.computeFilter(f, joinMap))
            .toList();

    return combineSpecifications(specifications, mode);
  }

  /**
   * Combines multiple specifications using the specified mode.
   *
   * @param specifications the specifications to combine
   * @param mode the combination mode (AND or OR)
   * @param <T> the entity type
   * @return the combined specification
   */
  @SuppressWarnings("unchecked")
  private static <T> Specification<T> combineSpecifications(
      List<Specification<T>> specifications, FilterMode mode) {
    if (specifications.isEmpty()) {
      return (Specification<T>) EMPTY_SPECIFICATION;
    }

    Specification<T> result = specifications.getFirst();
    for (int i = 1; i < specifications.size(); i++) {
      Specification<T> current = specifications.get(i);
      result = or.equals(mode) ? result.or(current) : result.and(current);
    }
    return result;
  }

  @SuppressWarnings("unchecked")
  private static <T, U> Specification<T> computeFilter(
      @Nullable final Filter filter, Map<String, Join<Base, Base>> joinMap) {
    if (filter == null) {
      return (Specification<T>) EMPTY_SPECIFICATION;
    }
    String filterKey = filter.getKey();

    return (root, query, cb) -> {
      List<PropertySchema> propertySchemas;
      try {
        propertySchemas = SchemaUtils.schemaWithSubtypes(root.getJavaType());
      } catch (ClassNotFoundException e) {
        throw new IllegalStateException("Failed to resolve entity schema for filtering", e);
      }
      List<PropertySchema> filterableProperties = getFilterableProperties(propertySchemas);
      PropertySchema filterableProperty = retrieveProperty(filterableProperties, filterKey);

      // multiple paths case
      if (filterableProperty.getPaths().length > 1) {
        List<Predicate> predicates = new ArrayList<>();
        for (String path : filterableProperty.getPaths()) {
          PropertySchema singlePathPropertySchema =
              PropertySchema.builder()
                  .name(filterableProperty.getName())
                  .type(filterableProperty.getType())
                  .path(path)
                  .build();
          Expression<U> paths = toPath(singlePathPropertySchema, root, joinMap);
          predicates.add(
              toPredicate(
                  root,
                  query,
                  paths,
                  filter,
                  cb,
                  filterableProperty,
                  filterableProperty.getJoinTable() != null
                      ? String.class
                      : filterableProperty.getType()));
        }
        if (filter.getOperator().equals(FilterOperator.not_contains)
            || filter.getOperator().equals(FilterOperator.not_eq)
            || filter.getOperator().equals(FilterOperator.not_starts_with)
            || filter.getOperator().equals(FilterOperator.not_ends_with)
            || filter.getOperator().equals(FilterOperator.empty)) {
          return cb.and(predicates.toArray(Predicate[]::new));
        } else {
          return cb.or(predicates.toArray(Predicate[]::new));
        }
      }

      // Single path or no path case
      Expression<U> paths = toPath(filterableProperty, root, joinMap);
      // In case of join table, we will use ID so type is String
      return toPredicate(
          root,
          query,
          paths,
          filter,
          cb,
          filterableProperty,
          filterableProperty.getJoinTable() != null ? String.class : filterableProperty.getType());
    };
  }

  public static <T, U> Predicate toPredicate(
      @NotNull final Root<T> root,
      @NotNull final CriteriaQuery<?> query,
      @NotNull final Expression<U> paths,
      @NotNull final Filter filter,
      @NotNull final CriteriaBuilder cb,
      @NotNull final PropertySchema propertySchema,
      @NotNull final Class<?> type) {
    FilterOperator operator = filter.getOperator();
    if (operator == null) {
      operator = FilterOperator.eq;
    }
    BiFunction<Expression<U>, List<String>, Predicate> operation =
        computeOperation(operator, cb, type, filter, root, query, propertySchema);
    return operation.apply(paths, toEnumConstantNames(type, filter.getValues()));
  }

  /**
   * The values of a filter on an enum column, as the column stores them. An {@code
   * Enumerated(EnumType.STRING)} column holds the constant name ({@code PortsScan}), while clients
   * send the JSON value the API serializes ({@code portscan}); the comparison is case-insensitive
   * but cannot reconcile the two when they differ by more than case (#10415). A value matching a
   * constant's name or its {@link JsonProperty} value is replaced by the constant name; any other
   * value (a partial text for {@code contains}) is kept as sent.
   */
  static List<String> toEnumConstantNames(Class<?> type, List<String> values) {
    if (type == null || !type.isEnum() || values == null || values.isEmpty()) {
      return values;
    }
    return values.stream().map(value -> enumConstantName(type, value)).toList();
  }

  private static String enumConstantName(Class<?> type, String value) {
    if (value == null) {
      return null;
    }
    for (Object constant : type.getEnumConstants()) {
      String name = ((Enum<?>) constant).name();
      if (name.equalsIgnoreCase(value) || value.equalsIgnoreCase(jsonValueOf(type, name))) {
        return name;
      }
    }
    return value;
  }

  private static String jsonValueOf(Class<?> type, String constantName) {
    try {
      JsonProperty property = type.getField(constantName).getAnnotation(JsonProperty.class);
      return property == null ? null : property.value();
    } catch (NoSuchFieldException e) {
      return null;
    }
  }

  // -- OPERATOR --

  @SuppressWarnings("unchecked")
  private static <T, U> BiFunction<Expression<U>, List<String>, Predicate> computeOperation(
      @NotNull final FilterOperator operator,
      @NotNull final CriteriaBuilder cb,
      @NotNull final Class<?> type,
      @NotNull final Filter filter,
      @NotNull final Root<T> root,
      @NotNull final CriteriaQuery<?> query,
      @NotNull final PropertySchema propertySchema) {

    FilterMode mode = Optional.ofNullable(filter.getMode()).orElse(FilterMode.or);
    // Negative operators always combine values with AND, regardless of filter.mode:
    // "!= A OR != B" is a tautology whenever A != B, the intent behind a multi-value
    // negative filter is always "none of these" (NOT IN) — matching the runtime
    // engine (OperationUtilsRuntime) and the ES engine's mustNot semantics.
    String joinRelation =
        propertySchema.getJoinTable() != null ? propertySchema.getJoinTable().getJoinOn() : null;

    return switch (operator) {
      case not_contains ->
          (paths, texts) ->
              joinRelation == null
                  ? notContainsTexts((Expression<String>) paths, cb, texts, type)
                  : notContainsTexts(root, query, cb, joinRelation, "id", texts);
      case contains ->
          (paths, texts) ->
              joinRelation == null
                  ? containsTexts((Expression<String>) paths, cb, texts, type, mode)
                  : containsTextsOnJoinRelation(root, query, cb, joinRelation, "id", texts, mode);
      case not_starts_with ->
          (paths, texts) -> notStartWithTexts((Expression<String>) paths, cb, texts, type);
      case starts_with ->
          (paths, texts) -> startWithTexts((Expression<String>) paths, cb, texts, type);
      case not_ends_with ->
          (paths, texts) -> notEndWithTexts((Expression<String>) paths, cb, texts, type);
      case ends_with -> (paths, texts) -> endWithTexts((Expression<String>) paths, cb, texts, type);
      case empty -> (paths, texts) -> empty((Expression<String>) paths, cb, type);
      case not_empty -> (paths, texts) -> notEmpty((Expression<String>) paths, cb, type);
      case gt ->
          isNumericType(type)
              ? (paths, texts) ->
                  greaterThanNumbers((Expression<? extends Number>) paths, cb, texts, type)
              : (paths, texts) -> greaterThanTexts((Expression<Instant>) paths, cb, texts);
      case gte ->
          isNumericType(type)
              ? (paths, texts) ->
                  greaterThanOrEqualNumbers((Expression<? extends Number>) paths, cb, texts, type)
              : (paths, texts) -> greaterThanOrEqualTexts((Expression<Instant>) paths, cb, texts);
      case lt ->
          isNumericType(type)
              ? (paths, texts) ->
                  lessThanNumbers((Expression<? extends Number>) paths, cb, texts, type)
              : (paths, texts) -> lessThanTexts((Expression<Instant>) paths, cb, texts);
      case lte ->
          isNumericType(type)
              ? (paths, texts) ->
                  lessThanOrEqualNumbers((Expression<? extends Number>) paths, cb, texts, type)
              : (paths, texts) -> lessThanOrEqualTexts((Expression<Instant>) paths, cb, texts);
      case not_eq ->
          (paths, texts) ->
              joinRelation == null
                  ? (isNumericType(type)
                      ? notEqualsNumbers((Expression<? extends Number>) paths, cb, texts, type)
                      : notEqualsTexts((Expression<String>) paths, cb, texts, type))
                  : notEqualsTextsOnJoinRelation(root, query, cb, joinRelation, "id", texts);
      default ->
          (paths, texts) ->
              joinRelation == null
                  ? (isNumericType(type)
                      ? equalsNumbers((Expression<? extends Number>) paths, cb, texts, type, mode)
                      : equalsTexts((Expression<String>) paths, cb, texts, type, mode))
                  : equalsTextsOnJoinRelation(root, query, cb, joinRelation, "id", texts, mode);
    };
  }

  private static <T> Predicate containsTextsOnJoinRelation(
      Root<T> root,
      CriteriaQuery<?> query,
      CriteriaBuilder cb,
      String joinRelation,
      String labelPath,
      List<String> texts,
      FilterMode mode) {
    if (texts == null || texts.isEmpty()) {
      return cb.conjunction();
    }

    Predicate[] predicates =
        texts.stream()
            .map(text -> containsTextOnJoinRelation(root, query, cb, joinRelation, labelPath, text))
            .toArray(Predicate[]::new);

    return FilterMode.and.equals(mode) ? cb.and(predicates) : cb.or(predicates);
  }

  private static <T, U> Predicate containsTextOnJoinRelation(
      Root<T> root,
      CriteriaQuery<?> query,
      CriteriaBuilder cb,
      String joinRelation,
      String labelPath,
      String text) {
    if (text == null || text.isBlank()) {
      return cb.conjunction();
    }

    String pattern = "%" + OperationUtilsJpa.escapeLike(text.toLowerCase()) + "%";

    Subquery<Integer> subquery = query.subquery(Integer.class);
    Root<T> subRoot = subquery.correlate(root);
    Join<T, U> join = subRoot.join(joinRelation);

    subquery
        .select(cb.literal(1))
        .where(
            cb.like(
                cb.lower(join.get(labelPath).as(String.class)),
                pattern,
                OperationUtilsJpa.LIKE_ESCAPE));

    return cb.exists(subquery);
  }

  /**
   * "Any of these values" (mode or) is ONE correlated EXISTS with an {@code IN} list, never one
   * EXISTS per value: a filter carrying hundreds of ids (the members of an asset group, #10346)
   * otherwise builds hundreds of correlated subqueries, evaluated per row, in the count and the
   * page query. "Every one of these values" (mode and) needs one EXISTS per value.
   */
  private static <T> Predicate equalsTextsOnJoinRelation(
      Root<T> root,
      CriteriaQuery<?> query,
      CriteriaBuilder cb,
      String joinRelation,
      String labelPath,
      List<String> texts,
      FilterMode mode) {
    if (texts == null || texts.isEmpty()) {
      return cb.conjunction();
    }

    if (!FilterMode.and.equals(mode)) {
      // A blank value matches everything, as its own term did in the OR it was part of.
      if (texts.stream().anyMatch(text -> text == null || text.isBlank())) {
        return cb.conjunction();
      }
      List<String> values = loweredNonBlank(texts);
      return cb.exists(inSubqueryOnJoinRelation(root, query, cb, joinRelation, labelPath, values));
    }

    Predicate[] predicates =
        texts.stream()
            .map(text -> equalsTextOnJoinRelation(root, query, cb, joinRelation, labelPath, text))
            .toArray(Predicate[]::new);

    return FilterMode.and.equals(mode) ? cb.and(predicates) : cb.or(predicates);
  }

  private static <T, U> Predicate equalsTextOnJoinRelation(
      Root<T> root,
      CriteriaQuery<?> query,
      CriteriaBuilder cb,
      String joinRelation,
      String labelPath,
      String text) {
    if (text == null || text.isBlank()) {
      return cb.conjunction();
    }

    String expectedValue = text.toLowerCase();

    Subquery<Integer> subquery = query.subquery(Integer.class);
    Root<T> subRoot = subquery.correlate(root);
    Join<T, U> join = subRoot.join(joinRelation);

    subquery
        .select(cb.literal(1))
        .where(cb.equal(cb.lower(join.get(labelPath).as(String.class)), expectedValue));

    return cb.exists(subquery);
  }

  // -- NUMBER --

  private static Predicate greaterThanNumbers(
      Expression<? extends Number> paths, CriteriaBuilder cb, List<String> texts, Class<?> type) {
    if (texts == null || texts.isEmpty()) {
      return cb.conjunction();
    }

    Predicate[] predicates =
        texts.stream()
            .map(value -> greaterThanNumber(paths, cb, value, type))
            .toArray(Predicate[]::new);

    return cb.or(predicates);
  }

  private static Predicate greaterThanNumber(
      Expression<? extends Number> paths, CriteriaBuilder cb, String text, Class<?> type) {
    if (text == null || text.isBlank()) {
      return cb.conjunction();
    }

    return cb.gt(paths, parseNumericValue(text, type));
  }

  private static Predicate greaterThanOrEqualNumbers(
      Expression<? extends Number> paths, CriteriaBuilder cb, List<String> texts, Class<?> type) {
    if (texts == null || texts.isEmpty()) {
      return cb.conjunction();
    }

    Predicate[] predicates =
        texts.stream()
            .map(value -> greaterThanOrEqualNumber(paths, cb, value, type))
            .toArray(Predicate[]::new);

    return cb.or(predicates);
  }

  private static Predicate greaterThanOrEqualNumber(
      Expression<? extends Number> paths, CriteriaBuilder cb, String text, Class<?> type) {
    if (text == null || text.isBlank()) {
      return cb.conjunction();
    }

    return cb.ge(paths, parseNumericValue(text, type));
  }

  private static Predicate lessThanNumbers(
      Expression<? extends Number> paths, CriteriaBuilder cb, List<String> texts, Class<?> type) {
    if (texts == null || texts.isEmpty()) {
      return cb.conjunction();
    }

    Predicate[] predicates =
        texts.stream()
            .map(value -> lessThanNumber(paths, cb, value, type))
            .toArray(Predicate[]::new);

    return cb.or(predicates);
  }

  private static Predicate lessThanNumber(
      Expression<? extends Number> paths, CriteriaBuilder cb, String text, Class<?> type) {
    if (text == null || text.isBlank()) {
      return cb.conjunction();
    }

    return cb.lt(paths, parseNumericValue(text, type));
  }

  private static Predicate lessThanOrEqualNumbers(
      Expression<? extends Number> paths, CriteriaBuilder cb, List<String> texts, Class<?> type) {
    if (texts == null || texts.isEmpty()) {
      return cb.conjunction();
    }

    Predicate[] predicates =
        texts.stream()
            .map(value -> lessThanOrEqualNumber(paths, cb, value, type))
            .toArray(Predicate[]::new);

    return cb.or(predicates);
  }

  private static Predicate lessThanOrEqualNumber(
      Expression<? extends Number> paths, CriteriaBuilder cb, String text, Class<?> type) {
    if (text == null || text.isBlank()) {
      return cb.conjunction();
    }

    return cb.le(paths, parseNumericValue(text, type));
  }

  private static Predicate equalsNumbers(
      Expression<? extends Number> paths,
      CriteriaBuilder cb,
      List<String> texts,
      Class<?> type,
      FilterMode mode) {
    if (texts == null || texts.isEmpty()) {
      return cb.conjunction();
    }

    Predicate[] predicates =
        texts.stream().map(value -> equalsNumber(paths, cb, value, type)).toArray(Predicate[]::new);

    return FilterMode.and.equals(mode) ? cb.and(predicates) : cb.or(predicates);
  }

  private static Predicate equalsNumber(
      Expression<? extends Number> paths, CriteriaBuilder cb, String text, Class<?> type) {
    if (text == null || text.isBlank()) {
      return cb.conjunction();
    }

    return cb.equal(paths, parseNumericValue(text, type));
  }

  private static Predicate notEqualsNumbers(
      Expression<? extends Number> paths, CriteriaBuilder cb, List<String> texts, Class<?> type) {
    if (texts == null || texts.isEmpty()) {
      return cb.conjunction();
    }

    Predicate[] predicates =
        texts.stream()
            .map(value -> notEqualsNumber(paths, cb, value, type))
            .toArray(Predicate[]::new);

    return cb.and(predicates);
  }

  private static Predicate notEqualsNumber(
      Expression<? extends Number> paths, CriteriaBuilder cb, String text, Class<?> type) {
    if (text == null || text.isBlank()) {
      return cb.conjunction();
    }

    return cb.notEqual(paths, parseNumericValue(text, type));
  }

  static boolean isNumericType(Class<?> type) {
    return type != null
        && (Number.class.isAssignableFrom(type)
            || type == int.class
            || type == long.class
            || type == double.class
            || type == float.class
            || type == short.class
            || type == byte.class
            || type == BigDecimal.class
            || type == BigInteger.class);
  }

  static Number parseNumericValue(String text, Class<?> type) {
    if (type == Integer.class || type == int.class) {
      return Integer.valueOf(text);
    }
    if (type == Long.class || type == long.class) {
      return Long.valueOf(text);
    }
    if (type == Double.class || type == double.class) {
      return Double.valueOf(text);
    }
    if (type == Float.class || type == float.class) {
      return Float.valueOf(text);
    }
    if (type == Short.class || type == short.class) {
      return Short.valueOf(text);
    }
    if (type == Byte.class || type == byte.class) {
      return Byte.valueOf(text);
    }
    if (type == BigDecimal.class) {
      return new BigDecimal(text);
    }
    if (type == BigInteger.class) {
      return new BigInteger(text);
    }
    throw new IllegalArgumentException("Unsupported numeric filter type: " + type.getName());
  }

  /**
   * Negative operators combine values with AND (NOT IN semantics): see {@link
   * OperationUtilsJpa#notEqualsTexts(Expression, CriteriaBuilder, List, Class)}. "None of these
   * values" is ONE correlated NOT EXISTS with an {@code IN} list (#10346).
   */
  private static <T> Predicate notEqualsTextsOnJoinRelation(
      Root<T> root,
      CriteriaQuery<?> query,
      CriteriaBuilder cb,
      String joinRelation,
      String labelPath,
      List<String> texts) {
    if (texts == null || texts.isEmpty()) {
      return cb.conjunction();
    }

    List<String> values = loweredNonBlank(texts);
    if (values.isEmpty()) {
      return cb.conjunction();
    }
    return cb.not(
        cb.exists(inSubqueryOnJoinRelation(root, query, cb, joinRelation, labelPath, values)));
  }

  /** Largest {@code IN} list of one predicate; longer lists are OR'd chunks of this size. */
  static final int IN_LIST_CHUNK = 1000;

  /**
   * {@code select 1 from <root> join <relation> where lower(<label>) in (<values>)}, correlated to
   * the root, the values already lower-cased; a list over {@link #IN_LIST_CHUNK} is split in OR'd
   * {@code IN} chunks inside the same subquery.
   */
  private static <T, U> Subquery<Integer> inSubqueryOnJoinRelation(
      Root<T> root,
      CriteriaQuery<?> query,
      CriteriaBuilder cb,
      String joinRelation,
      String labelPath,
      List<String> loweredValues) {
    Subquery<Integer> subquery = query.subquery(Integer.class);
    Root<T> subRoot = subquery.correlate(root);
    Join<T, U> join = subRoot.join(joinRelation);
    Expression<String> label = cb.lower(join.get(labelPath).as(String.class));

    List<Predicate> chunks = new ArrayList<>();
    for (int from = 0; from < loweredValues.size(); from += IN_LIST_CHUNK) {
      List<String> chunk =
          loweredValues.subList(from, Math.min(from + IN_LIST_CHUNK, loweredValues.size()));
      chunks.add(label.in(chunk));
    }
    subquery
        .select(cb.literal(1))
        .where(chunks.size() == 1 ? chunks.getFirst() : cb.or(chunks.toArray(Predicate[]::new)));
    return subquery;
  }

  /** The non-blank values, lower-cased, without duplicates, in their first order. */
  static List<String> loweredNonBlank(final List<String> texts) {
    return texts.stream()
        .filter(text -> text != null && !text.isBlank())
        .map(String::toLowerCase)
        .distinct()
        .toList();
  }
}
