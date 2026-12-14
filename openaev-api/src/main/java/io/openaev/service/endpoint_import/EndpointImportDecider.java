package io.openaev.service.endpoint_import;

import static io.openaev.rest.asset.endpoint.form.EndpointExportImport.COLUMN_MARKING_DEFINITIONS;
import static io.openaev.service.marking_definition.MarkingDefinitionNormalizer.normalize;

import io.openaev.service.endpoint_import.EndpointMarkingCells.ExtractedMarkings;
import io.openaev.service.import_report.ImportResultRow;
import io.openaev.service.import_report.ImportRowReason;
import io.openaev.service.import_report.ImportRowStatus;
import io.openaev.service.import_report.RowImportResult;
import io.openaev.service.marking_definition.AssignableMarkings;
import io.openaev.service.marking_definition.MarkingRow;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Decides which endpoints of a file are imported: an endpoint keeps every marking the file gives it
 * or is not imported at all, since an endpoint left unmarked is visible to everyone.
 */
final class EndpointImportDecider {

  static final String PARAM_COLUMN = "column";
  static final String PARAM_MARKING_TYPE = "marking_type";
  static final String PARAM_MARKING_DEFINITION = "marking_definition";
  static final String PARAM_MISSING_CAPABILITY = "missing_capability";
  static final String PARAM_CANNOT_ASSIGN = "cannot_assign";
  static final String MANAGE_MARKING_DEFINITION = "MANAGE_MARKING_DEFINITION";
  static final String MANAGE_MARKING_ASSIGNMENT = "MANAGE_MARKING_ASSIGNMENT";

  private EndpointImportDecider() {}

  /**
   * What the caller may do with markings in the tenant.
   *
   * @param canCreateDefinitions holds the manage marking definitions capability
   * @param canAssignMarkings holds the manage marking assignment capability
   * @param assignable the markings the caller may place, the ones a creation would add included
   */
  record ImportRights(
      boolean canCreateDefinitions, boolean canAssignMarkings, AssignableMarkings assignable) {}

  /**
   * @param position the data row of the endpoint
   * @param reason why the endpoint is not imported, {@code null} when it is
   * @param params the values of the sentence the client writes for the reason
   */
  record EndpointDecision(int position, ImportRowReason reason, Map<String, String> params) {}

  /**
   * @param endpoints one decision per data row, in file order
   * @param markingIndexesToCreate the markings, as indexes of the extracted rows, to create: new
   *     ones an imported endpoint carries
   */
  record Decisions(List<EndpointDecision> endpoints, Set<Integer> markingIndexesToCreate) {}

  private record Refusal(ImportRowReason reason, Map<String, String> params) {}

  /**
   * @param preview the marking import report of {@code markings.rows()}, row for row
   * @param refusedBeforeMarkings the endpoints already refused for another reason, by data row
   */
  static Decisions decide(
      int endpointCount,
      ExtractedMarkings markings,
      RowImportResult preview,
      ImportRights rights,
      Map<Integer, EndpointDecision> refusedBeforeMarkings) {
    List<Optional<Refusal>> refusals = new ArrayList<>();
    for (int i = 0; i < markings.rows().size(); i++) {
      refusals.add(refusalOf(markings.rows().get(i), preview.rows().get(i), rights));
    }
    List<EndpointDecision> endpoints = new ArrayList<>();
    Set<Integer> toCreate = new HashSet<>();
    for (int position = 1; position <= endpointCount; position++) {
      EndpointDecision decision =
          decideEndpoint(position, markings, refusals, refusedBeforeMarkings);
      endpoints.add(decision);
      if (decision.reason() == null) {
        for (int index : markings.rowIndexesByEndpoint().getOrDefault(position, List.of())) {
          if (preview.rows().get(index).status() == ImportRowStatus.CREATED) {
            toCreate.add(index);
          }
        }
      }
    }
    return new Decisions(List.copyOf(endpoints), Set.copyOf(toCreate));
  }

  private static EndpointDecision decideEndpoint(
      int position,
      ExtractedMarkings markings,
      List<Optional<Refusal>> refusals,
      Map<Integer, EndpointDecision> refusedBeforeMarkings) {
    if (refusedBeforeMarkings.containsKey(position)) {
      return refusedBeforeMarkings.get(position);
    }
    if (markings.invalidEndpoints().contains(position)) {
      return new EndpointDecision(
          position,
          ImportRowReason.INVALID_VALUE,
          Map.of(PARAM_COLUMN, COLUMN_MARKING_DEFINITIONS));
    }
    for (int index : markings.rowIndexesByEndpoint().getOrDefault(position, List.of())) {
      Optional<Refusal> refusal = refusals.get(index);
      if (refusal.isPresent()) {
        return new EndpointDecision(
            position,
            refusal.get().reason(),
            withMarkingName(refusal.get().params(), markings.rows().get(index)));
      }
    }
    return new EndpointDecision(position, null, Map.of());
  }

  // The first rule that refuses the marking wins.
  private static Optional<Refusal> refusalOf(
      MarkingRow row, ImportResultRow result, ImportRights rights) {
    if (result.status() == ImportRowStatus.SKIPPED) {
      return Optional.of(new Refusal(result.reason(), result.params()));
    }
    if (!rights.canAssignMarkings()) {
      return Optional.of(insufficientAccess(PARAM_MISSING_CAPABILITY, MANAGE_MARKING_ASSIGNMENT));
    }
    if (result.status() == ImportRowStatus.CREATED && !rights.canCreateDefinitions()) {
      return Optional.of(insufficientAccess(PARAM_MISSING_CAPABILITY, MANAGE_MARKING_DEFINITION));
    }
    // The batch only accepts a digit-only order, so a row it did not skip parses.
    if (!rights.assignable().covers(row.type(), Integer.parseInt(row.order()))) {
      return Optional.of(insufficientAccess(PARAM_CANNOT_ASSIGN, "true"));
    }
    return Optional.empty();
  }

  private static Refusal insufficientAccess(String param, String value) {
    return new Refusal(ImportRowReason.INSUFFICIENT_ACCESS, Map.of(param, value));
  }

  private static Map<String, String> withMarkingName(Map<String, String> params, MarkingRow row) {
    Map<String, String> named = new LinkedHashMap<>(params);
    named.put(PARAM_MARKING_TYPE, normalize(row.type()));
    named.put(PARAM_MARKING_DEFINITION, normalize(row.definition()));
    return named;
  }
}
