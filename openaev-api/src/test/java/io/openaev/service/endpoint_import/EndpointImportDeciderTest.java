package io.openaev.service.endpoint_import;

import static io.openaev.rest.asset.endpoint.form.EndpointExportImport.COLUMN_MARKING_DEFINITIONS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.openaev.service.endpoint_import.EndpointImportDecider.Decisions;
import io.openaev.service.endpoint_import.EndpointImportDecider.EndpointDecision;
import io.openaev.service.endpoint_import.EndpointImportDecider.ImportRights;
import io.openaev.service.endpoint_import.EndpointMarkingCells.ExtractedMarkings;
import io.openaev.service.import_report.ImportResultRow;
import io.openaev.service.import_report.ImportRowReason;
import io.openaev.service.import_report.ImportRowStatus;
import io.openaev.service.import_report.RowImportResult;
import io.openaev.service.marking_definition.AssignableMarkings;
import io.openaev.service.marking_definition.MarkingRow;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Decision on each endpoint of an import")
class EndpointImportDeciderTest {

  private static final MarkingRow AMBER = new MarkingRow(1, "TLP", "tlp:amber", "#ffc107", "3");
  private static final MarkingRow NEW = new MarkingRow(1, "PAP", "PAP:RED", "#ff0000", "4");

  private static ImportResultRow result(
      MarkingRow row, ImportRowStatus status, ImportRowReason reason, Map<String, String> params) {
    return new ImportResultRow(row.position(), status, reason, params, Map.of());
  }

  private static RowImportResult preview(ImportResultRow... rows) {
    return RowImportResult.of(List.of("type", "definition", "color", "order"), List.of(rows));
  }

  private static ImportRights rights(
      boolean canCreateDefinitions, boolean canAssignMarkings, boolean covers) {
    AssignableMarkings assignable = mock(AssignableMarkings.class);
    when(assignable.covers(anyString(), anyInt())).thenReturn(covers);
    return new ImportRights(canCreateDefinitions, canAssignMarkings, assignable);
  }

  private static ExtractedMarkings markings(
      List<MarkingRow> rows, Map<Integer, List<Integer>> byEndpoint, Set<Integer> invalid) {
    return new ExtractedMarkings(rows, byEndpoint, invalid);
  }

  private static EndpointDecision of(Decisions decisions, int position) {
    return decisions.endpoints().get(position - 1);
  }

  @Test
  @DisplayName("given an identical marking, should import the endpoint")
  void given_identicalMarking_should_import() {
    // Act
    Decisions decisions =
        EndpointImportDecider.decide(
            1,
            markings(List.of(AMBER), Map.of(1, List.of(0)), Set.of()),
            preview(result(AMBER, ImportRowStatus.IGNORED, null, Map.of())),
            rights(true, true, true),
            Map.of());

    // Assert
    assertNull(of(decisions, 1).reason());
    assertEquals(Set.of(), decisions.markingIndexesToCreate());
  }

  @Test
  @DisplayName("given an order conflict, should skip with the conflict and the marking name")
  void given_orderConflict_should_skipWithConflictAndMarkingName() {
    // Act
    Decisions decisions =
        EndpointImportDecider.decide(
            1,
            markings(List.of(AMBER), Map.of(1, List.of(0)), Set.of()),
            preview(
                result(
                    AMBER,
                    ImportRowStatus.SKIPPED,
                    ImportRowReason.CONFLICT,
                    Map.of("order", "3", "known_order", "2"))),
            rights(true, true, true),
            Map.of());

    // Assert
    assertEquals(ImportRowReason.CONFLICT, of(decisions, 1).reason());
    assertEquals(
        Map.of(
            "order",
            "3",
            "known_order",
            "2",
            "marking_type",
            "TLP",
            "marking_definition",
            "TLP:AMBER"),
        of(decisions, 1).params());
  }

  @Test
  @DisplayName("given a conflict on the colour only, should skip the endpoint")
  void given_colorOnlyConflict_should_skip() {
    // Act
    Decisions decisions =
        EndpointImportDecider.decide(
            1,
            markings(List.of(AMBER), Map.of(1, List.of(0)), Set.of()),
            preview(
                result(
                    AMBER,
                    ImportRowStatus.SKIPPED,
                    ImportRowReason.CONFLICT,
                    Map.of("color", "#ffc107", "known_color", "#ff8800"))),
            rights(true, true, true),
            Map.of());

    // Assert
    assertEquals(ImportRowReason.CONFLICT, of(decisions, 1).reason());
  }

  @Test
  @DisplayName("given a marking to create without the capability to, should skip and create none")
  void given_createdWithoutDefinitionCapability_should_skipAndNotCreate() {
    // Act
    Decisions decisions =
        EndpointImportDecider.decide(
            1,
            markings(List.of(NEW), Map.of(1, List.of(0)), Set.of()),
            preview(result(NEW, ImportRowStatus.CREATED, null, Map.of())),
            rights(false, true, true),
            Map.of());

    // Assert
    assertEquals(ImportRowReason.INSUFFICIENT_ACCESS, of(decisions, 1).reason());
    assertEquals("MANAGE_MARKING_DEFINITION", of(decisions, 1).params().get("missing_capability"));
    assertEquals(Set.of(), decisions.markingIndexesToCreate());
  }

  @Test
  @DisplayName("given no assignment capability, should skip marked endpoints and import the others")
  void given_noAssignmentCapability_should_skipMarkedAndImportUnmarked() {
    // Act
    Decisions decisions =
        EndpointImportDecider.decide(
            2,
            markings(List.of(AMBER), Map.of(1, List.of(0)), Set.of()),
            preview(result(AMBER, ImportRowStatus.IGNORED, null, Map.of())),
            rights(true, false, true),
            Map.of());

    // Assert
    assertEquals(ImportRowReason.INSUFFICIENT_ACCESS, of(decisions, 1).reason());
    assertEquals("MANAGE_MARKING_ASSIGNMENT", of(decisions, 1).params().get("missing_capability"));
    assertNull(of(decisions, 2).reason());
  }

  @Test
  @DisplayName("given a marking the caller could not assign, should skip the endpoint")
  void given_notCovered_should_skip() {
    // Act
    Decisions decisions =
        EndpointImportDecider.decide(
            1,
            markings(List.of(NEW), Map.of(1, List.of(0)), Set.of()),
            preview(result(NEW, ImportRowStatus.CREATED, null, Map.of())),
            rights(true, true, false),
            Map.of());

    // Assert
    assertEquals(ImportRowReason.INSUFFICIENT_ACCESS, of(decisions, 1).reason());
    assertEquals("true", of(decisions, 1).params().get("cannot_assign"));
    assertEquals(Set.of(), decisions.markingIndexesToCreate());
  }

  @Test
  @DisplayName("given a new marking only a skipped endpoint uses, should not create it")
  void given_markingUsedOnlyBySkippedEndpoint_should_notBeCreated() {
    // Act
    Decisions decisions =
        EndpointImportDecider.decide(
            2,
            markings(List.of(NEW, AMBER), Map.of(1, List.of(0, 1), 2, List.of(0)), Set.of()),
            preview(
                result(NEW, ImportRowStatus.CREATED, null, Map.of()),
                result(AMBER, ImportRowStatus.SKIPPED, ImportRowReason.CONFLICT, Map.of())),
            rights(true, true, true),
            Map.of(2, new EndpointDecision(2, ImportRowReason.INVALID_VALUE, Map.of())));

    // Assert
    assertEquals(ImportRowReason.CONFLICT, of(decisions, 1).reason());
    assertEquals(ImportRowReason.INVALID_VALUE, of(decisions, 2).reason());
    assertEquals(Set.of(), decisions.markingIndexesToCreate());
  }

  @Test
  @DisplayName("given a new marking an imported endpoint uses, should create it")
  void given_markingUsedByImportedEndpoint_should_beCreated() {
    // Act
    Decisions decisions =
        EndpointImportDecider.decide(
            1,
            markings(List.of(NEW), Map.of(1, List.of(0)), Set.of()),
            preview(result(NEW, ImportRowStatus.CREATED, null, Map.of())),
            rights(true, true, true),
            Map.of());

    // Assert
    assertNull(of(decisions, 1).reason());
    assertEquals(Set.of(0), decisions.markingIndexesToCreate());
  }

  @Test
  @DisplayName("given an invalid marking cell, should skip with an invalid value")
  void given_invalidCell_should_skipWithInvalidValue() {
    // Act
    Decisions decisions =
        EndpointImportDecider.decide(
            1,
            markings(List.of(), Map.of(), Set.of(1)),
            preview(),
            rights(true, true, true),
            Map.of());

    // Assert
    assertEquals(ImportRowReason.INVALID_VALUE, of(decisions, 1).reason());
    assertEquals(Map.of("column", COLUMN_MARKING_DEFINITIONS), of(decisions, 1).params());
  }
}
