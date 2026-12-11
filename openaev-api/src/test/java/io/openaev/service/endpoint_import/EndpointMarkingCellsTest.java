package io.openaev.service.endpoint_import;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.service.endpoint_import.EndpointMarkingCells.ExtractedMarkings;
import io.openaev.service.marking_definition.MarkingRow;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Markings of an endpoint CSV")
class EndpointMarkingCellsTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static String cell(String type, String definition, String color, int order) {
    return "{\"marking_definition_type\":\"%s\",\"marking_definition_definition\":\"%s\",\"marking_definition_color\":\"%s\",\"marking_definition_order\":\"%d\"}"
        .formatted(type, definition, color, order);
  }

  private static String array(String... markings) {
    return "[" + String.join(",", markings) + "]";
  }

  @Test
  @DisplayName("given two endpoints carrying the same marking, should yield one row at the first")
  void given_twoEndpointsSameMarking_should_yieldOneRowAtFirstPosition() {
    // Arrange
    String amber = array(cell("TLP", "TLP:AMBER", "#ffc107", 3));

    // Act
    ExtractedMarkings extracted = EndpointMarkingCells.extract(List.of("", amber, amber), MAPPER);

    // Assert
    assertEquals(List.of(new MarkingRow(2, "TLP", "TLP:AMBER", "#ffc107", "3")), extracted.rows());
    assertEquals(Map.of(2, List.of(0), 3, List.of(0)), extracted.rowIndexesByEndpoint());
  }

  @Test
  @DisplayName("given the same marking in another case, should yield one row")
  void given_sameMarkingDifferentCase_should_yieldOneRow() {
    // Act
    ExtractedMarkings extracted =
        EndpointMarkingCells.extract(
            List.of(
                array(cell("TLP", "TLP:AMBER", "#FFC107", 3)),
                array(cell("tlp ", "tlp:amber", "#ffc107", 3))),
            MAPPER);

    // Assert
    assertEquals(1, extracted.rows().size());
    assertEquals(Map.of(1, List.of(0), 2, List.of(0)), extracted.rowIndexesByEndpoint());
  }

  @Test
  @DisplayName("given the same order written with leading zeros, should yield one row")
  void given_sameOrderWithLeadingZeros_should_yieldOneRow() {
    // Act
    ExtractedMarkings extracted =
        EndpointMarkingCells.extract(
            List.of(
                array(cell("TLP", "TLP:AMBER", "#ffc107", 2)),
                array(cell("TLP", "TLP:AMBER", "#ffc107", 2).replace("\"2\"", "\"02\""))),
            MAPPER);

    // Assert
    assertEquals(1, extracted.rows().size());
  }

  @Test
  @DisplayName("given the same type and definition with another order, should yield two rows")
  void given_sameKeyDifferentOrder_should_yieldTwoRows() {
    // Act
    ExtractedMarkings extracted =
        EndpointMarkingCells.extract(
            List.of(
                array(cell("TLP", "TLP:AMBER", "#ffc107", 2)),
                array(cell("TLP", "TLP:AMBER", "#ffc107", 3))),
            MAPPER);

    // Assert
    assertEquals(
        List.of(
            new MarkingRow(1, "TLP", "TLP:AMBER", "#ffc107", "2"),
            new MarkingRow(2, "TLP", "TLP:AMBER", "#ffc107", "3")),
        extracted.rows());
  }

  @Test
  @DisplayName("given a type neutralised against CSV injection, should undo the neutralisation")
  void given_neutralisedType_should_undoNeutralisation() {
    // Act
    ExtractedMarkings extracted =
        EndpointMarkingCells.extract(List.of(array(cell("'=EVIL", "'+DEF", "#ffffff", 1))), MAPPER);

    // Assert
    assertEquals("=EVIL", extracted.rows().getFirst().type());
    assertEquals("+DEF", extracted.rows().getFirst().definition());
  }

  @Test
  @DisplayName("given an empty, an empty array or a missing cell, should carry no marking")
  void given_emptyOrMissingCell_should_haveNoMarkings() {
    // Act
    ExtractedMarkings extracted =
        EndpointMarkingCells.extract(Arrays.asList("", "[]", null), MAPPER);

    // Assert
    assertTrue(extracted.rows().isEmpty());
    assertTrue(extracted.rowIndexesByEndpoint().isEmpty());
    assertTrue(extracted.invalidEndpoints().isEmpty());
  }

  @Test
  @DisplayName(
      "given a cell that is not a JSON array of markings, should mark the endpoint invalid")
  void given_malformedJson_should_markEndpointInvalid() {
    // Act
    ExtractedMarkings extracted =
        EndpointMarkingCells.extract(List.of("{not json", "\"text\"", "[1]"), MAPPER);

    // Assert
    assertEquals(java.util.Set.of(1, 2, 3), extracted.invalidEndpoints());
    assertTrue(extracted.rows().isEmpty());
  }
}
