package io.openaev.database.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;

/**
 * The marking of a chained value or step as paths (ADR-027): a reader sees it when they hold every
 * marking of at least one path. No path means unmarked. Each path is sorted and distinct, and the
 * paths are sorted, so two equal markings are equal objects. Paths are not reduced here: removing
 * the ones another path makes redundant needs the marking definitions.
 */
public record MarkingPaths(List<List<String>> paths) {

  public static final MarkingPaths UNMARKED = new MarkingPaths(List.of());

  private static final Comparator<List<String>> ORDER =
      (left, right) -> {
        int size = Integer.compare(left.size(), right.size());
        if (size != 0) {
          return size;
        }
        for (int index = 0; index < left.size(); index++) {
          int entry = left.get(index).compareTo(right.get(index));
          if (entry != 0) {
            return entry;
          }
        }
        return 0;
      };

  public MarkingPaths {
    paths = List.copyOf(paths);
  }

  /** Normalized paths; a path holding no marking makes the whole marking unmarked. */
  public static MarkingPaths of(Collection<? extends Collection<String>> paths) {
    TreeSet<List<String>> normalized = new TreeSet<>(ORDER);
    for (Collection<String> path : paths) {
      List<String> ids = normalize(path);
      if (ids.isEmpty()) {
        return UNMARKED;
      }
      normalized.add(ids);
    }
    return new MarkingPaths(new ArrayList<>(normalized));
  }

  /** A single path; unmarked when it holds no marking. */
  public static MarkingPaths single(Collection<String> ids) {
    return of(List.of(ids == null ? List.of() : ids));
  }

  public boolean isUnmarked() {
    return paths.isEmpty();
  }

  /**
   * Both markings required: every path of one joined with every path of the other. Equal markings
   * return themselves: each joined path would only add markings to a path already kept.
   */
  public MarkingPaths and(MarkingPaths other) {
    if (isUnmarked()) {
      return other;
    }
    if (other.isUnmarked() || equals(other)) {
      return this;
    }
    List<List<String>> joined = new ArrayList<>();
    for (List<String> path : paths) {
      for (List<String> otherPath : other.paths) {
        List<String> both = new ArrayList<>(path);
        both.addAll(otherPath);
        joined.add(both);
      }
    }
    return of(joined);
  }

  /** Either marking enough: the paths of both; unmarked when one of them is. */
  public MarkingPaths or(MarkingPaths other) {
    if (isUnmarked() || other.isUnmarked()) {
      return UNMARKED;
    }
    List<List<String>> both = new ArrayList<>(paths);
    both.addAll(other.paths);
    return of(both);
  }

  /** Every marking of every path, sorted and distinct. */
  public List<String> ids() {
    TreeSet<String> ids = new TreeSet<>();
    paths.forEach(ids::addAll);
    return List.copyOf(ids);
  }

  private static List<String> normalize(Collection<String> path) {
    TreeSet<String> ids = new TreeSet<>();
    if (path != null) {
      path.stream().filter(id -> id != null && !id.isBlank()).forEach(ids::add);
    }
    return List.copyOf(ids);
  }
}
