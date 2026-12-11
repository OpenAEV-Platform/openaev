package io.openaev.service.chaining;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.openaev.database.model.MarkingDefinition;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The marking a chained step inherits from the data it consumed, as a set of marking ids.
 *
 * <p>A row is visible to a reader who holds every one of its ids, so the marking of a step is the
 * union of the markings of what it consumed: it only grows along the path. {@code null} and empty
 * both mean unmarked. The set travels in the step input and in the step data under {@link #KEY}.
 */
public final class ChainingMarkings {

  /** Key of the marking in the step input and in the step data, next to {@code _target}. */
  public static final String KEY = "_chaining_markings";

  private ChainingMarkings() {}

  /** The sorted, distinct ids of all the given sets; {@code null} sets and ids are skipped. */
  public static List<String> union(Collection<? extends Collection<String>> markingSets) {
    TreeSet<String> merged = new TreeSet<>();
    for (Collection<String> markings : markingSets) {
      if (markings != null) {
        markings.stream().filter(id -> id != null && !id.isBlank()).forEach(merged::add);
      }
    }
    return List.copyOf(merged);
  }

  public static List<String> union(Collection<String> first, Collection<String> second) {
    return union(Arrays.asList(first, second));
  }

  /**
   * Whether a reader holding {@code holder} sees a row marked {@code required}: each required id is
   * held, or a held id of the same type has an order at least as high. This is how a clearance
   * expands ({@code MarkingScopeResolver}) and what {@code marking_set_covers} computes. An id with
   * no definition (deleted) only covers itself.
   *
   * @param definitions the definitions of the ids involved, by id
   */
  public static boolean covers(
      Map<String, MarkingDefinition> definitions,
      Collection<String> holder,
      Collection<String> required) {
    for (String id : required) {
      if (!holder.contains(id) && !coveredByType(definitions, holder, definitions.get(id))) {
        return false;
      }
    }
    return true;
  }

  private static boolean coveredByType(
      Map<String, MarkingDefinition> definitions,
      Collection<String> holder,
      MarkingDefinition required) {
    return required != null
        && holder.stream()
            .map(definitions::get)
            .filter(Objects::nonNull)
            .anyMatch(
                held ->
                    Objects.equals(held.getType(), required.getType())
                        && held.getOrder() >= required.getOrder());
  }

  /**
   * The least restrictive of the given levels: one that no other level is strictly below. Levels of
   * unrelated markings are below one another in neither direction; among them the one with the
   * fewest ids, then the first by ids, is kept, so the choice does not depend on the input order.
   *
   * @param definitions the definitions of the ids involved, by id
   * @param levels the candidate levels, at least one
   * @return the sorted ids of the chosen level
   */
  public static List<String> lowest(
      Map<String, MarkingDefinition> definitions, Collection<? extends Collection<String>> levels) {
    return levels.stream()
        .filter(
            level -> levels.stream().noneMatch(other -> isStrictlyBelow(definitions, other, level)))
        .map(level -> union(List.of(level)))
        .min(
            Comparator.<List<String>>comparingInt(List::size)
                .thenComparing(level -> String.join(",", level)))
        .orElseThrow();
  }

  /**
   * Whether {@code candidate} is strictly less restrictive than {@code stored}: every reader of
   * {@code stored} sees {@code candidate}, and not the other way round. An incomparable or equal
   * marking is not.
   *
   * @param definitions the definitions of the ids involved, by id
   */
  public static boolean isStrictlyBelow(
      Map<String, MarkingDefinition> definitions,
      Collection<String> candidate,
      Collection<String> stored) {
    return covers(definitions, stored, candidate) && !covers(definitions, candidate, stored);
  }

  /**
   * The given definitions frozen as {@code TYPE:ORDER} levels, the form a simulation result keeps:
   * the highest order of each type, sorted by type. Two definitions of one type need the higher one
   * only, as a reader holding it holds the lower; definitions of different types are all needed.
   * Empty when there is no definition.
   */
  public static String[] levelsOf(Collection<MarkingDefinition> definitions) {
    TreeMap<String, Integer> highest = new TreeMap<>();
    definitions.forEach(
        definition -> highest.merge(definition.getType(), definition.getOrder(), Math::max));
    return highest.entrySet().stream()
        .map(level -> level.getKey() + ":" + level.getValue())
        .toArray(String[]::new);
  }

  /**
   * The marking an input or step-data JSON carries; empty when it carries none.
   *
   * @throws IllegalStateException when the JSON holds a marking that cannot be read: reading it as
   *     unmarked would show the step and what it produced to every reader
   */
  public static List<String> fromJson(String json) {
    if (json == null || json.isBlank()) {
      return List.of();
    }
    JsonElement element;
    try {
      element = JsonParser.parseString(json);
    } catch (RuntimeException e) {
      if (json.contains(KEY)) {
        throw new IllegalStateException("Unreadable " + KEY + ": the JSON does not parse", e);
      }
      return List.of();
    }
    if (!element.isJsonObject() || !element.getAsJsonObject().has(KEY)) {
      return List.of();
    }
    JsonElement markings = element.getAsJsonObject().get(KEY);
    if (!markings.isJsonArray()
        || !markings.getAsJsonArray().asList().stream().allMatch(JsonElement::isJsonPrimitive)) {
      throw new IllegalStateException("Unreadable " + KEY + ": not an array of marking ids");
    }
    return union(
        List.of(
            markings.getAsJsonArray().asList().stream().map(JsonElement::getAsString).toList()));
  }

  /**
   * The JSON with {@code markings} added to the marking it already carries. Unchanged when there is
   * nothing to add, so an unmarked step keeps the exact input it had before markings existed.
   */
  public static String addToJson(String json, Collection<String> markings) {
    if (markings == null || markings.stream().noneMatch(id -> id != null && !id.isBlank())) {
      return json;
    }
    JsonObject object =
        json == null || json.isBlank()
            ? new JsonObject()
            : JsonParser.parseString(json).getAsJsonObject();
    JsonArray merged = new JsonArray();
    union(fromJson(object.toString()), markings).forEach(merged::add);
    object.add(KEY, merged);
    return object.toString();
  }

  /** The JSON object with its marking set to {@code markings}; removed when they are empty. */
  public static String replaceInJson(String json, Collection<String> markings) {
    JsonObject object =
        json == null || json.isBlank()
            ? new JsonObject()
            : JsonParser.parseString(json).getAsJsonObject();
    List<String> ids = union(Collections.singletonList(markings));
    if (ids.isEmpty()) {
      object.remove(KEY);
    } else {
      JsonArray array = new JsonArray();
      ids.forEach(array::add);
      object.add(KEY, array);
    }
    return object.toString();
  }
}
