package io.openaev.service.chaining;

import static io.openaev.utils.fixtures.MarkingDefinitionFixture.createMarkingDefinition;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.openaev.database.model.MarkingDefinition;
import io.openaev.database.model.MarkingPaths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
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
    @DisplayName("reads a flat list of ids, written before paths existed, as one path")
    void given_flatList_should_returnOnePath() {
      // Arrange
      String json = "{\"Port\":\"445\",\"_chaining_markings\":[\"b\",\"a\"]}";

      // Act / Assert
      assertThat(ChainingMarkings.fromJson(json).paths()).containsExactly(List.of("a", "b"));
    }

    @Test
    @DisplayName("reads a list of paths, each sorted, shortest first")
    void given_listOfPaths_should_returnThemSorted() {
      // Arrange
      String json = "{\"_chaining_markings\":[[\"tlp-red\",\"pap-green\"],[\"tlp-amber\"]]}";

      // Act / Assert
      assertThat(ChainingMarkings.fromJson(json).paths())
          .containsExactly(List.of("tlp-amber"), List.of("pap-green", "tlp-red"));
    }

    @Test
    @DisplayName("is unmarked when there is no marking, no JSON or invalid JSON")
    void given_noMarking_should_returnUnmarked() {
      assertThat(ChainingMarkings.fromJson(null).isUnmarked()).isTrue();
      assertThat(ChainingMarkings.fromJson(" ").isUnmarked()).isTrue();
      assertThat(ChainingMarkings.fromJson("{\"Port\":\"445\"}").isUnmarked()).isTrue();
      assertThat(ChainingMarkings.fromJson("not json").isUnmarked()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "{\"_chaining_markings\":\"red\"}",
          "{\"_chaining_markings\":null}",
          "{\"_chaining_markings\":[]}",
          "{\"_chaining_markings\":[[]]}",
          "{\"_chaining_markings\":[[\"red\"],[]]}",
          "{\"_chaining_markings\":[[\"\"]]}",
          "{\"_chaining_markings\":[\"\"]}",
          "{\"_chaining_markings\":[{\"id\":\"red\"}]}",
          "{\"_chaining_markings\":[[\"red\"],\"amber\"]}",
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
      assertThat(ChainingMarkings.addToJson(null, MarkingPaths.UNMARKED)).isNull();
    }

    @Test
    @DisplayName("requires the new marking on top of every path the JSON already carries")
    void given_existingPaths_should_joinEachWithTheNewMarking() {
      // Act
      String json =
          ChainingMarkings.addToJson(
              "{\"Port\":\"445\",\"_chaining_markings\":[[\"red\"],[\"pap\"]]}", List.of("amber"));

      // Assert
      assertThat(ChainingMarkings.fromJson(json).paths())
          .containsExactly(List.of("amber", "pap"), List.of("amber", "red"));
      assertThat(json).contains("\"Port\":\"445\"");
    }

    @Test
    @DisplayName("builds the JSON when there is no input yet")
    void given_noInput_should_createTheJson() {
      assertThat(
              ChainingMarkings.fromJson(ChainingMarkings.addToJson(null, List.of("red"))).paths())
          .containsExactly(List.of("red"));
    }
  }

  @Nested
  @DisplayName("merge")
  class Merge {

    private final Map<String, MarkingDefinition> definitions =
        Map.of(
            "tlp-green", definition("tlp-green", "TLP", 1),
            "tlp-amber", definition("tlp-amber", "TLP", 2),
            "tlp-red", definition("tlp-red", "TLP", 4),
            "pap-green", definition("pap-green", "PAP", 1),
            "pap-red", definition("pap-red", "PAP", 4));

    @Test
    @DisplayName("replaces the stored marking by a lower one of the same type")
    void given_lowerMarking_should_replaceIt() {
      // Act
      MarkingPaths merged =
          ChainingMarkings.merge(
              definitions,
              MarkingPaths.single(List.of("tlp-red")),
              MarkingPaths.single(List.of("tlp-green")));

      // Assert
      assertThat(merged.paths()).containsExactly(List.of("tlp-green"));
    }

    @Test
    @DisplayName("keeps the stored marking when the new one is higher")
    void given_higherMarking_should_keepTheStoredOne() {
      // Act
      MarkingPaths merged =
          ChainingMarkings.merge(
              definitions,
              MarkingPaths.single(List.of("tlp-green")),
              MarkingPaths.single(List.of("tlp-red", "pap-green")));

      // Assert
      assertThat(merged.paths()).containsExactly(List.of("tlp-green"));
    }

    @Test
    @DisplayName("adds a marking of another type as a second path")
    void given_incomparableMarking_should_addAPath() {
      // Act
      MarkingPaths merged =
          ChainingMarkings.merge(
              definitions,
              MarkingPaths.single(List.of("tlp-red")),
              MarkingPaths.single(List.of("pap-green")));

      // Assert
      assertThat(merged.paths()).containsExactly(List.of("pap-green"), List.of("tlp-red"));
    }

    @Test
    @DisplayName("drops every stored path the new one is lower than, whatever the order")
    void given_pathLowerThanAll_should_replaceThemAll() {
      // Arrange
      MarkingPaths stored = MarkingPaths.of(List.of(List.of("tlp-red"), List.of("pap-red")));
      MarkingPaths added = MarkingPaths.single(List.of("tlp-amber"));

      // Act
      MarkingPaths storedFirst = ChainingMarkings.merge(definitions, stored, added);
      MarkingPaths addedFirst = ChainingMarkings.merge(definitions, added, stored);

      // Assert
      assertThat(storedFirst.paths()).containsExactly(List.of("pap-red"), List.of("tlp-amber"));
      assertThat(addedFirst).isEqualTo(storedFirst);
    }

    @Test
    @DisplayName("is unmarked when either side is")
    void given_unmarkedSide_should_beUnmarked() {
      assertThat(
              ChainingMarkings.merge(
                      definitions, MarkingPaths.single(List.of("tlp-red")), MarkingPaths.UNMARKED)
                  .isUnmarked())
          .isTrue();
    }
  }

  @Nested
  @DisplayName("levelPathsOf")
  class LevelPathsOf {

    @Test
    @DisplayName("freezes each path into its levels")
    void given_twoPaths_should_freezeEach() {
      // Arrange
      Map<String, MarkingDefinition> definitions =
          Map.of(
              "tlp-red", definition("tlp-red", "TLP", 4),
              "pap-green", definition("pap-green", "PAP", 1));

      // Act
      List<List<String>> levels =
          ChainingMarkings.levelPathsOf(
              definitions, MarkingPaths.of(List.of(List.of("tlp-red"), List.of("pap-green"))));

      // Assert
      assertThat(levels).containsExactly(List.of("PAP:1"), List.of("TLP:4"));
    }

    @Test
    @DisplayName("is unmarked when a path keeps no level, its definitions being deleted")
    void given_pathWithNoDefinitionLeft_should_beUnmarked() {
      // Arrange
      Map<String, MarkingDefinition> definitions =
          Map.of("tlp-red", definition("tlp-red", "TLP", 4));

      // Act
      List<List<String>> levels =
          ChainingMarkings.levelPathsOf(
              definitions, MarkingPaths.of(List.of(List.of("tlp-red"), List.of("deleted"))));

      // Assert
      assertThat(levels).isEmpty();
    }
  }

  private static MarkingDefinition definition(String id, String type, int order) {
    MarkingDefinition definition = createMarkingDefinition(type, id, order, "#ffffff");
    definition.setId(id);
    return definition;
  }
}
