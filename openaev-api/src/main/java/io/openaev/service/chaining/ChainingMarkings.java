package io.openaev.service.chaining;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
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

  /** The marking an input or step-data JSON carries; empty when absent or not a JSON object. */
  public static List<String> fromJson(String json) {
    if (json == null || json.isBlank()) {
      return List.of();
    }
    try {
      JsonElement element = JsonParser.parseString(json);
      if (!element.isJsonObject() || !element.getAsJsonObject().has(KEY)) {
        return List.of();
      }
      JsonElement markings = element.getAsJsonObject().get(KEY);
      if (!markings.isJsonArray()) {
        return List.of();
      }
      return union(
          List.of(
              markings.getAsJsonArray().asList().stream()
                  .filter(JsonElement::isJsonPrimitive)
                  .map(JsonElement::getAsString)
                  .toList()));
    } catch (RuntimeException e) {
      return List.of();
    }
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
}
