package io.openaev.database.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayName("MarkingPaths")
class MarkingPathsTest {

  @Nested
  @DisplayName("and")
  class And {

    @Test
    void given_equal_markings_should_return_the_same_paths() {
      // GIVEN
      MarkingPaths marking =
          MarkingPaths.of(List.of(List.of("tlp-red"), List.of("pap-high", "tlp-amber")));
      MarkingPaths same =
          MarkingPaths.of(List.of(List.of("tlp-red"), List.of("pap-high", "tlp-amber")));

      // WHEN
      MarkingPaths joined = marking.and(same);

      // THEN
      assertThat(joined).isEqualTo(marking);
    }

    @Test
    void given_different_markings_should_join_every_path() {
      // GIVEN
      MarkingPaths first = MarkingPaths.of(List.of(List.of("a"), List.of("b")));
      MarkingPaths second = MarkingPaths.of(List.of(List.of("c")));

      // WHEN
      MarkingPaths joined = first.and(second);

      // THEN
      assertThat(joined.paths()).containsExactly(List.of("a", "c"), List.of("b", "c"));
    }

    @Test
    void given_unmarked_should_return_the_other_marking() {
      // GIVEN
      MarkingPaths marking = MarkingPaths.single(List.of("a"));

      // WHEN / THEN
      assertThat(MarkingPaths.UNMARKED.and(marking)).isEqualTo(marking);
      assertThat(marking.and(MarkingPaths.UNMARKED)).isEqualTo(marking);
    }
  }
}
