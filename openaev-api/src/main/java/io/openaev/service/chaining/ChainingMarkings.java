package io.openaev.service.chaining;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.openaev.database.model.MarkingDefinition;
import io.openaev.database.model.MarkingPaths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The marking a chained step inherits from the data it consumed, as {@link MarkingPaths}.
 *
 * <p>A step requires the marking of everything it consumed, so its paths join one path of each
 * consumed value; a value found by several producers keeps every path no other path makes redundant
 * (ADR-027). The paths travel in the step input and in the step data under {@link #KEY}.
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
   * Whether a reader holding {@code holder} sees a row marked with {@code required}: it covers at
   * least one of its paths. Unmarked is seen by everyone.
   *
   * @param definitions the definitions of the ids involved, by id
   */
  public static boolean covers(
      Map<String, MarkingDefinition> definitions,
      Collection<String> holder,
      MarkingPaths required) {
    return required.isUnmarked()
        || required.paths().stream().anyMatch(path -> covers(definitions, holder, path));
  }

  /**
   * The paths without the ones another path makes redundant: a path is dropped when another one is
   * lower or equal on every type, since whoever holds it also holds the other one. Of two paths
   * each covering the other, the one with the fewest ids, then the first by ids, is kept.
   *
   * @param definitions the definitions of the ids involved, by id
   */
  public static MarkingPaths reduce(
      Map<String, MarkingDefinition> definitions, MarkingPaths paths) {
    List<List<String>> all = paths.paths();
    return MarkingPaths.of(
        all.stream()
            .filter(
                path ->
                    all.stream()
                        .noneMatch(
                            other -> other != path && makesRedundant(definitions, other, path)))
            .toList());
  }

  /**
   * {@code other} makes {@code path} redundant; the paths come sorted, as {@link #reduce} keeps.
   */
  private static boolean makesRedundant(
      Map<String, MarkingDefinition> definitions, List<String> other, List<String> path) {
    if (!covers(definitions, path, other)) {
      return false;
    }
    if (!covers(definitions, other, path)) {
      return true;
    }
    return other.size() < path.size()
        || (other.size() == path.size()
            && String.join(",", other).compareTo(String.join(",", path)) < 0);
  }

  /**
   * The marking a stored one takes when the same data comes back under {@code added} (ADR-027): a
   * lower path replaces the higher ones, an incomparable one is added, a higher one changes
   * nothing.
   *
   * @param definitions the definitions of the ids involved, by id
   */
  public static MarkingPaths merge(
      Map<String, MarkingDefinition> definitions, MarkingPaths stored, MarkingPaths added) {
    return reduce(definitions, stored.or(added));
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
   * The paths frozen as levels, one list of {@code TYPE:ORDER} per path ({@link #levelsOf}), the
   * form a simulation result keeps. Empty when unmarked, or when a path keeps no level (its
   * definitions were all deleted): a path anyone holds leaves the row unmarked.
   *
   * @param definitions the definitions of the ids involved, by id; an id with none adds no level
   */
  public static List<List<String>> levelPathsOf(
      Map<String, MarkingDefinition> definitions, MarkingPaths paths) {
    List<List<String>> levels = new ArrayList<>();
    for (List<String> path : paths.paths()) {
      String[] pathLevels =
          levelsOf(path.stream().map(definitions::get).filter(Objects::nonNull).toList());
      if (pathLevels.length == 0) {
        return List.of();
      }
      levels.add(List.of(pathLevels));
    }
    return MarkingPaths.of(levels).paths();
  }

  /**
   * The marking an input or step-data JSON carries; unmarked when it carries none. A flat list of
   * ids, written before markings had paths, is one path.
   *
   * @throws IllegalStateException when the JSON holds a marking that cannot be read: reading it as
   *     unmarked would show the step and what it produced to every reader
   */
  public static MarkingPaths fromJson(String json) {
    if (json == null || json.isBlank()) {
      return MarkingPaths.UNMARKED;
    }
    JsonElement element;
    try {
      element = JsonParser.parseString(json);
    } catch (RuntimeException e) {
      if (json.contains(KEY)) {
        throw new IllegalStateException("Unreadable " + KEY + ": the JSON does not parse", e);
      }
      return MarkingPaths.UNMARKED;
    }
    if (!element.isJsonObject() || !element.getAsJsonObject().has(KEY)) {
      return MarkingPaths.UNMARKED;
    }
    JsonElement markings = element.getAsJsonObject().get(KEY);
    if (markings.isJsonNull()) {
      throw new IllegalStateException("Unreadable " + KEY + ": null");
    }
    return fromJsonArray(markings);
  }

  /**
   * The paths a JSON value holds: a list of paths, or a flat list of ids (one path). Unmarked when
   * the value is null.
   *
   * @throws IllegalStateException when it is neither, or holds an empty list, an empty path or a
   *     blank id: unmarked is always stored as null, and {@code marking_level_paths_allowed} hides
   *     such a row
   */
  public static MarkingPaths fromJsonArray(String json) {
    return json == null ? MarkingPaths.UNMARKED : fromJsonArray(JsonParser.parseString(json));
  }

  /** Same as {@link #fromJsonArray(String)} for paths already read from a jsonb column. */
  public static MarkingPaths fromStoredPaths(List<List<String>> paths) {
    return paths == null ? MarkingPaths.UNMARKED : checked(paths);
  }

  private static MarkingPaths fromJsonArray(JsonElement markings) {
    if (markings == null || markings.isJsonNull()) {
      return MarkingPaths.UNMARKED;
    }
    if (!markings.isJsonArray()) {
      throw new IllegalStateException("Unreadable " + KEY + ": not an array");
    }
    List<JsonElement> elements = markings.getAsJsonArray().asList();
    if (!elements.isEmpty() && elements.stream().allMatch(JsonElement::isJsonPrimitive)) {
      return checked(List.of(elements.stream().map(JsonElement::getAsString).toList()));
    }
    List<List<String>> paths = new ArrayList<>();
    for (JsonElement path : elements) {
      if (!path.isJsonArray()
          || !path.getAsJsonArray().asList().stream().allMatch(JsonElement::isJsonPrimitive)) {
        throw new IllegalStateException("Unreadable " + KEY + ": not a list of paths");
      }
      paths.add(path.getAsJsonArray().asList().stream().map(JsonElement::getAsString).toList());
    }
    return checked(paths);
  }

  /** The paths, refused when one of them could read as "no marking required". */
  private static MarkingPaths checked(List<List<String>> paths) {
    if (paths.isEmpty()) {
      throw new IllegalStateException("Unreadable " + KEY + ": no path");
    }
    for (List<String> path : paths) {
      if (path.isEmpty() || path.stream().anyMatch(id -> id == null || id.isBlank())) {
        throw new IllegalStateException("Unreadable " + KEY + ": a path with no marking");
      }
    }
    return MarkingPaths.of(paths);
  }

  /** The paths as a JSON list of lists; null when unmarked, so nothing empty is ever stored. */
  public static String toJsonArray(MarkingPaths paths) {
    return paths.isUnmarked() ? null : toJsonElement(paths.paths()).toString();
  }

  /** Frozen levels as a JSON list of lists; null when unmarked. */
  public static String levelsToJsonArray(List<List<String>> levelPaths) {
    return levelPaths.isEmpty() ? null : toJsonElement(levelPaths).toString();
  }

  private static JsonArray toJsonElement(List<List<String>> paths) {
    JsonArray array = new JsonArray();
    for (List<String> path : paths) {
      JsonArray ids = new JsonArray();
      path.forEach(ids::add);
      array.add(ids);
    }
    return array;
  }

  /**
   * The JSON with {@code markings} required on top of the marking it already carries. Unchanged
   * when there is nothing to add, so an unmarked step keeps the exact input it had before markings
   * existed.
   */
  public static String addToJson(String json, Collection<String> markings) {
    return addToJson(json, MarkingPaths.single(markings));
  }

  /** Same as {@link #addToJson(String, Collection)} with a marking that has paths. */
  public static String addToJson(String json, MarkingPaths markings) {
    if (markings.isUnmarked()) {
      return json;
    }
    JsonObject object =
        json == null || json.isBlank()
            ? new JsonObject()
            : JsonParser.parseString(json).getAsJsonObject();
    object.add(KEY, toJsonElement(fromJson(object.toString()).and(markings).paths()));
    return object.toString();
  }

  /** The JSON object with its marking set to {@code markings}; removed when unmarked. */
  public static String replaceInJson(String json, MarkingPaths markings) {
    JsonObject object =
        json == null || json.isBlank()
            ? new JsonObject()
            : JsonParser.parseString(json).getAsJsonObject();
    if (markings.isUnmarked()) {
      object.remove(KEY);
    } else {
      object.add(KEY, toJsonElement(markings.paths()));
    }
    return object.toString();
  }
}
