package io.openaev.service.chaining;

import static io.openaev.utils.fixtures.MarkingDefinitionFixture.createMarkingDefinition;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("ChainingMarkings")
class ChainingMarkingsTest {

  @Nested
  @DisplayName("union")
  class Union {

    @Test
    @DisplayName("merges the sets, sorted and without duplicates")
    void given_overlappingSets_should_returnSortedDistinctIds() {
      // Act
      List<String> union =
          ChainingMarkings.union(List.of("red", "amber"), List.of("amber", "black"));

      // Assert
      assertThat(union).containsExactly("amber", "black", "red");
    }

    @Test
    @DisplayName("treats null and empty sets as unmarked")
    void given_nullAndEmptySets_should_returnNothing() {
      // Arrange
      List<List<String>> sets = new ArrayList<>(Arrays.asList(null, List.of()));

      // Act / Assert
      assertThat(ChainingMarkings.union(sets)).isEmpty();
      assertThat(ChainingMarkings.union(null, List.of("red"))).containsExactly("red");
    }

    @Test
    @DisplayName("skips null and blank ids")
    void given_nullAndBlankIds_should_skipThem() {
      // Arrange
      List<String> ids = new ArrayList<>(Arrays.asList("red", null, " "));

      // Act / Assert
      assertThat(ChainingMarkings.union(ids, List.of())).containsExactly("red");
    }
  }

  @Nested
  @DisplayName("levelsOf")
  class LevelsOf {

    @Test
    @DisplayName("keeps the highest order of each type, sorted by type")
    void given_definitionsOfTwoTypes_should_keepTheHighestOrderOfEach() {
      // Arrange
      var definitions =
          List.of(
              createMarkingDefinition("TLP", "TLP:AMBER", 2, "#ffc000"),
              createMarkingDefinition("TLP", "TLP:RED", 4, "#ff2b2b"),
              createMarkingDefinition("PAP", "PAP:GREEN", 1, "#2e7d32"));

      // Act / Assert
      assertThat(ChainingMarkings.levelsOf(definitions)).containsExactly("PAP:1", "TLP:4");
      assertThat(ChainingMarkings.levelsOf(List.of())).isEmpty();
    }
  }

  @Nested
  @DisplayName("fromJson")
  class FromJson {

    @Test
    @DisplayName("reads the marking of an input or step data")
    void given_jsonWithMarkings_should_returnThem() {
      // Arrange
      String json = "{\"Port\":\"445\",\"_chaining_markings\":[\"b\",\"a\"]}";

      // Act / Assert
      assertThat(ChainingMarkings.fromJson(json)).containsExactly("a", "b");
    }

    @Test
    @DisplayName("is empty when there is no marking, no JSON or invalid JSON")
    void given_noMarking_should_returnNothing() {
      assertThat(ChainingMarkings.fromJson(null)).isEmpty();
      assertThat(ChainingMarkings.fromJson(" ")).isEmpty();
      assertThat(ChainingMarkings.fromJson("{\"Port\":\"445\"}")).isEmpty();
      assertThat(ChainingMarkings.fromJson("not json")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "{\"_chaining_markings\":\"red\"}",
          "{\"_chaining_markings\":null}",
          "{\"_chaining_markings\":[{\"id\":\"red\"}]}",
          "{\"_chaining_markings\":[\"red\"",
        })
    @DisplayName("refuses a marking it cannot read rather than reading it as unmarked")
    void given_unreadableMarking_should_throw(String json) {
      assertThatThrownBy(() -> ChainingMarkings.fromJson(json))
          .isInstanceOf(IllegalStateException.class);
    }
  }

  @Nested
  @DisplayName("addToJson")
  class AddToJson {

    @Test
    @DisplayName("leaves the JSON untouched when there is nothing to add")
    void given_noMarking_should_returnTheSameJson() {
      assertThat(ChainingMarkings.addToJson("{\"Port\":\"445\"}", List.of()))
          .isEqualTo("{\"Port\":\"445\"}");
      assertThat(ChainingMarkings.addToJson(null, null)).isNull();
    }

    @Test
    @DisplayName("adds to the marking the JSON already carries")
    void given_existingMarking_should_unionIt() {
      // Act
      String json =
          ChainingMarkings.addToJson(
              "{\"Port\":\"445\",\"_chaining_markings\":[\"red\"]}", List.of("amber"));

      // Assert
      assertThat(ChainingMarkings.fromJson(json)).containsExactly("amber", "red");
      assertThat(json).contains("\"Port\":\"445\"");
    }

    @Test
    @DisplayName("builds the JSON when there is no input yet")
    void given_noInput_should_createTheJson() {
      assertThat(ChainingMarkings.fromJson(ChainingMarkings.addToJson(null, List.of("red"))))
          .containsExactly("red");
    }
  }
}
