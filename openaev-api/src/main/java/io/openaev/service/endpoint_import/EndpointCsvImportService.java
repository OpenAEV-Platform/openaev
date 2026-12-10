package io.openaev.service.endpoint_import;

import static io.openaev.helper.StreamHelper.iterableToSet;
import static io.openaev.rest.asset.endpoint.form.EndpointExportImport.COLUMN_HOSTNAME;
import static io.openaev.rest.asset.endpoint.form.EndpointExportImport.COLUMN_IPS;
import static io.openaev.rest.asset.endpoint.form.EndpointExportImport.COLUMN_MAC_ADDRESSES;
import static io.openaev.rest.asset.endpoint.form.EndpointExportImport.COLUMN_MARKING_DEFINITIONS;
import static io.openaev.rest.asset.endpoint.form.EndpointExportImport.COLUMN_NAME;
import static io.openaev.rest.asset.endpoint.form.EndpointExportImport.COLUMN_SUBCATEGORY;
import static io.openaev.rest.asset.endpoint.form.EndpointExportImport.COLUMN_TAGS;
import static io.openaev.service.endpoint_import.EndpointImportDecider.PARAM_COLUMN;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.opencsv.bean.ColumnPositionMappingStrategy;
import com.opencsv.bean.CsvBindByName;
import com.opencsv.bean.CsvBindByPosition;
import com.opencsv.exceptions.CsvException;
import io.openaev.api.asset.AssetMarkingsService;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.MarkingDefinition;
import io.openaev.database.model.ResourceType;
import io.openaev.database.model.Tag;
import io.openaev.database.model.User;
import io.openaev.rest.asset.endpoint.form.EndpointExportImport;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.rest.tag.TagService;
import io.openaev.rest.tag.form.TagCreateInput;
import io.openaev.rest.tag.form.TagExportImport;
import io.openaev.service.AssetCategorizationValidator;
import io.openaev.service.EndpointService;
import io.openaev.service.PermissionService;
import io.openaev.service.PreviewFeatureService;
import io.openaev.service.endpoint_import.EndpointImportDecider.Decisions;
import io.openaev.service.endpoint_import.EndpointImportDecider.EndpointDecision;
import io.openaev.service.endpoint_import.EndpointImportDecider.ImportRights;
import io.openaev.service.endpoint_import.EndpointMarkingCells.ExtractedMarkings;
import io.openaev.service.import_report.ImportResultRow;
import io.openaev.service.import_report.ImportRowReason;
import io.openaev.service.import_report.ImportRowStatus;
import io.openaev.service.import_report.RowImportResult;
import io.openaev.service.marking_definition.MarkingCsvParser;
import io.openaev.service.marking_definition.MarkingDefinitionService;
import io.openaev.service.marking_definition.MarkingKey;
import io.openaev.service.marking_definition.MarkingRow;
import io.openaev.utils.CsvImportUtils;
import io.openaev.utils.CsvType;
import io.openaev.utils.UploadedFileUtils;
import io.openaev.utils.mapper.EndpointMapper;
import io.openaev.validator.DomainValidator;
import io.openaev.validator.Ipv4OrIpv6Validator;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/**
 * Imports an endpoint file with the markings of its endpoints. Every valid endpoint is created; an
 * endpoint whose markings cannot all be applied is not created and is reported with its values, so
 * the client can hand the skipped rows back as a file to fix and import again.
 */
@Service
@RequiredArgsConstructor
@Transactional(rollbackFor = Exception.class)
public class EndpointCsvImportService {

  static final List<String> COLUMNS = columnsOf(EndpointExportImport.class);
  private static final List<String> FILE_EXTENSIONS = List.of("csv");
  // Its column is left out of the export when markings are off.
  private static final String MARKED_FILE_REFUSED =
      "This file carries markings, which are disabled on this platform: remove the "
          + COLUMN_MARKING_DEFINITIONS
          + " column to import it";
  // The rule of Asset.hostname, checked before any write.
  private static final DomainValidator HOSTNAME_VALIDATOR = new DomainValidator();

  private final MarkingDefinitionService markingDefinitionService;
  private final AssetMarkingsService assetMarkingsService;
  private final EndpointService endpointService;
  private final PermissionService permissionService;
  private final PreviewFeatureService previewFeatureService;
  private final TagService tagService;
  private final ObjectMapper objectMapper;

  /**
   * @param endpoints the report of the file, one row per endpoint
   * @param createdMarkings the markings created for the imported endpoints
   */
  public record EndpointImportResult(
      RowImportResult endpoints, List<MarkingDefinition> createdMarkings) {}

  private record JsonCells(String[] ips, String[] macAddresses, Set<TagExportImport> tags) {}

  /** A row of the file: its bean and JSON cells when it can be imported, its refusal otherwise. */
  private record ParsedRow(
      int position,
      Map<String, String> values,
      EndpointExportImport bean,
      JsonCells cells,
      EndpointDecision refusal) {}

  // -- CREATE --

  /**
   * Imports an endpoint file. With the marking feature on, it is imported with its markings and the
   * report is returned. Otherwise every row is checked before the first write: a bad row or a
   * filled markings column refuses the whole file, and nothing is returned.
   *
   * @throws BadRequestException when the file cannot be read, its type is not supported, or, with
   *     the marking feature off, one of its rows is refused
   */
  public Optional<EndpointImportResult> importCsv(
      @NotNull TxCtx ctx,
      @NotNull CsvType csvType,
      @NotBlank String tenantId,
      @NotNull User caller,
      @NotNull MultipartFile file) {
    if (csvType != CsvType.ENDPOINTS) {
      throw new BadRequestException("CsvType type " + csvType + " for CSV import is not supported");
    }
    UploadedFileUtils.validateExtension(file, FILE_EXTENSIONS);
    List<ParsedRow> rows = parseRows(readLines(file));
    if (!previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING)) {
      importEndpointsWithoutMarkings(ctx, tenantId, rows);
      return Optional.empty();
    }
    return Optional.of(importEndpoints(ctx, tenantId, caller, rows));
  }

  private void importEndpointsWithoutMarkings(TxCtx ctx, String tenantId, List<ParsedRow> rows) {
    for (ParsedRow row : rows) {
      if (row.refusal() != null) {
        throw new BadRequestException(refusalMessage(row.refusal()));
      }
      if (StringUtils.isNotBlank(row.values().get(COLUMN_MARKING_DEFINITIONS))) {
        throw new BadRequestException(MARKED_FILE_REFUSED);
      }
    }
    rows.forEach(row -> createEndpoint(ctx, tenantId, row, null));
  }

  private static String refusalMessage(EndpointDecision refusal) {
    String column = refusal.params().get(PARAM_COLUMN);
    return "Row "
        + refusal.position()
        + " cannot be imported: "
        + refusal.reason().name().toLowerCase().replace('_', ' ')
        + (column == null ? "" : " in " + column);
  }

  private EndpointImportResult importEndpoints(
      TxCtx ctx, String tenantId, User caller, List<ParsedRow> rows) {
    List<String> markingCells =
        rows.stream().map(row -> row.values().get(COLUMN_MARKING_DEFINITIONS)).toList();

    ExtractedMarkings markings = EndpointMarkingCells.extract(markingCells, objectMapper);
    RowImportResult preview =
        markingDefinitionService.previewAll(tenantId, caller.getId(), markings.rows());
    ImportRights rights = rightsOf(tenantId, caller);
    Decisions decisions =
        EndpointImportDecider.decide(
            rows.size(), markings, preview, rights, refusedBeforeMarkings(rows));

    List<Integer> toCreate = decisions.markingIndexesToCreate().stream().sorted().toList();
    RowImportResult creation = createMarkings(tenantId, caller, markings, toCreate);
    // Another import may have saved one of these markings since the preview, in another version:
    // decide again on what the creation found, so an endpoint never takes a version the file did
    // not give it.
    Decisions applied =
        EndpointImportDecider.decide(
            rows.size(),
            markings,
            afterCreation(preview, toCreate, creation),
            rights,
            refusedBeforeMarkings(rows));
    Map<MarkingKey, MarkingDefinition> markingsByKey = markingsByKey(tenantId);
    List<MarkingDefinition> createdMarkings =
        creation.rows().stream()
            .filter(row -> row.status() == ImportRowStatus.CREATED)
            .map(row -> markingsByKey.get(keyOf(row)))
            .toList();
    List<ImportResultRow> reportRows = new ArrayList<>();
    for (EndpointDecision decision : applied.endpoints()) {
      ParsedRow row = rows.get(decision.position() - 1);
      if (decision.reason() == null) {
        createEndpoint(ctx, tenantId, row, markingIdsOf(row.position(), markings, markingsByKey));
        reportRows.add(
            new ImportResultRow(
                row.position(), ImportRowStatus.CREATED, null, Map.of(), row.values()));
      } else {
        reportRows.add(
            new ImportResultRow(
                row.position(),
                ImportRowStatus.SKIPPED,
                decision.reason(),
                decision.params(),
                row.values()));
      }
    }
    return new EndpointImportResult(RowImportResult.of(COLUMNS, reportRows), createdMarkings);
  }

  // The data lines: the columns are read by position, so the header is only skipped.
  private static List<String[]> readLines(MultipartFile file) {
    List<String[]> lines;
    try (InputStream content = file.getInputStream()) {
      lines = CsvImportUtils.readLines(content);
    } catch (IOException e) {
      throw new BadRequestException("The file could not be read");
    }
    return lines.isEmpty() ? lines : lines.subList(1, lines.size());
  }

  // A row the bean mapping, its JSON cells or its classification refuse is skipped, not the file.
  private List<ParsedRow> parseRows(List<String[]> lines) {
    ColumnPositionMappingStrategy<EndpointExportImport> strategy =
        new ColumnPositionMappingStrategy<>();
    strategy.setType(EndpointExportImport.class);
    List<ParsedRow> rows = new ArrayList<>();
    for (int i = 0; i < lines.size(); i++) {
      int position = i + 1;
      String[] line = Arrays.copyOf(lines.get(i), COLUMNS.size());
      Map<String, String> values = new LinkedHashMap<>();
      for (int column = 0; column < COLUMNS.size(); column++) {
        // The skipped-rows download neutralises spreadsheet formulas: take that quote back off.
        values.put(COLUMNS.get(column), CsvImportUtils.textCell(line[column]));
      }
      String[] padded = values.values().toArray(String[]::new);
      EndpointExportImport bean;
      try {
        bean = strategy.populateNewBean(padded);
      } catch (CsvException | RuntimeException e) {
        rows.add(
            refused(
                values, new EndpointDecision(position, ImportRowReason.INVALID_VALUE, Map.of())));
        continue;
      }
      rows.add(checkRow(position, values, bean));
    }
    return rows;
  }

  // Every cell the entity validation would reject is refused here, before any write: a row that
  // failed later would roll the whole file back. The JSON cells are read once, here.
  private ParsedRow checkRow(int position, Map<String, String> values, EndpointExportImport bean) {
    if (StringUtils.isBlank(bean.getName())) {
      return refused(
          values,
          new EndpointDecision(
              position, ImportRowReason.MISSING_FIELD, Map.of(PARAM_COLUMN, COLUMN_NAME)));
    }
    if (!HOSTNAME_VALIDATOR.isValid(bean.getHostname(), null)) {
      return refused(values, invalidValue(position, COLUMN_HOSTNAME));
    }
    String[] ips = read(bean.getIps(), new TypeReference<String[]>() {});
    if (hasNull(ips) || !Arrays.stream(EndpointMapper.setIps(ips)).allMatch(this::isIp)) {
      return refused(values, invalidValue(position, COLUMN_IPS));
    }
    String[] macAddresses = read(bean.getMacAddresses(), new TypeReference<String[]>() {});
    if (hasNull(macAddresses)) {
      return refused(values, invalidValue(position, COLUMN_MAC_ADDRESSES));
    }
    Set<TagExportImport> tags = read(bean.getTags(), new TypeReference<Set<TagExportImport>>() {});
    if (tags == null
        || tags.stream().anyMatch(tag -> tag == null || StringUtils.isBlank(tag.getName()))) {
      return refused(values, invalidValue(position, COLUMN_TAGS));
    }
    try {
      AssetCategorizationValidator.validate(bean.getCategory(), bean.getSubcategory());
    } catch (BadRequestException e) {
      return refused(values, invalidValue(position, COLUMN_SUBCATEGORY));
    }
    return new ParsedRow(position, values, bean, new JsonCells(ips, macAddresses, tags), null);
  }

  private static ParsedRow refused(Map<String, String> values, EndpointDecision refusal) {
    return new ParsedRow(refusal.position(), values, null, null, refusal);
  }

  // The value of a JSON cell, null when it is blank or does not read as that type.
  private <T> T read(String value, TypeReference<T> type) {
    if (StringUtils.isBlank(value)) {
      return null;
    }
    try {
      return objectMapper.readValue(value, type);
    } catch (JsonProcessingException e) {
      return null;
    }
  }

  // A missing array, or one with a null element, which the normalisers of EndpointMapper cannot
  // read.
  private static boolean hasNull(String[] values) {
    return values == null || Arrays.stream(values).anyMatch(Objects::isNull);
  }

  private boolean isIp(String ip) {
    return Ipv4OrIpv6Validator.isIpv4(ip) || Ipv4OrIpv6Validator.isIpv6(ip);
  }

  private static EndpointDecision invalidValue(int position, String column) {
    return new EndpointDecision(
        position, ImportRowReason.INVALID_VALUE, Map.of(PARAM_COLUMN, column));
  }

  private static Map<Integer, EndpointDecision> refusedBeforeMarkings(List<ParsedRow> rows) {
    Map<Integer, EndpointDecision> refused = new HashMap<>();
    for (ParsedRow row : rows) {
      if (row.refusal() != null) {
        refused.put(row.position(), row.refusal());
      }
    }
    return refused;
  }

  private ImportRights rightsOf(String tenantId, User caller) {
    boolean canCreateDefinitions =
        permissionService.holdsCapabilityInTenant(
            tenantId, caller, ResourceType.MARKING_DEFINITION, Action.WRITE);
    return new ImportRights(
        canCreateDefinitions,
        assetMarkingsService.hasMarkingAssignmentCapability(tenantId, caller),
        markingDefinitionService.assignableMarkings(tenantId, caller.getId()));
  }

  // The report of the creation, row for row of the indexes.
  private RowImportResult createMarkings(
      String tenantId, User caller, ExtractedMarkings markings, List<Integer> indexes) {
    if (indexes.isEmpty()) {
      return RowImportResult.of(List.of(), List.of());
    }
    List<MarkingRow> toCreate = indexes.stream().map(index -> markings.rows().get(index)).toList();
    return markingDefinitionService.importAll(tenantId, caller.getId(), toCreate);
  }

  // The preview, with the rows sent to the creation replaced by what the creation reported.
  private static RowImportResult afterCreation(
      RowImportResult preview, List<Integer> indexes, RowImportResult creation) {
    List<ImportResultRow> rows = new ArrayList<>(preview.rows());
    for (int i = 0; i < indexes.size(); i++) {
      rows.set(indexes.get(i), creation.rows().get(i));
    }
    return RowImportResult.of(preview.columns(), rows);
  }

  private Map<MarkingKey, MarkingDefinition> markingsByKey(String tenantId) {
    return markingDefinitionService.findAllInTenant(tenantId).stream()
        .collect(
            Collectors.toMap(
                marking -> MarkingKey.of(marking.getType(), marking.getDefinition()),
                Function.identity()));
  }

  private static MarkingKey keyOf(ImportResultRow row) {
    return MarkingKey.of(
        row.values().get(MarkingCsvParser.COLUMN_TYPE),
        row.values().get(MarkingCsvParser.COLUMN_DEFINITION));
  }

  private static Set<String> markingIdsOf(
      int position, ExtractedMarkings markings, Map<MarkingKey, MarkingDefinition> markingsByKey) {
    Set<String> ids = new LinkedHashSet<>();
    for (int index : markings.rowIndexesByEndpoint().getOrDefault(position, List.of())) {
      MarkingRow row = markings.rows().get(index);
      MarkingDefinition marking = markingsByKey.get(row.key());
      if (marking == null) {
        throw new IllegalStateException(
            "Marking of row " + position + " was neither found nor created");
      }
      ids.add(marking.getId());
    }
    return ids;
  }

  private void createEndpoint(TxCtx ctx, String tenantId, ParsedRow row, Set<String> markingIds) {
    Endpoint endpoint = toEndpoint(ctx, row);
    assetMarkingsService.markAsset(tenantId, endpoint, markingIds);
    endpointService.createEndpoint(endpoint, tenantId);
  }

  // The endpoint a checked row describes, its tags upserted.
  private Endpoint toEndpoint(TxCtx ctx, ParsedRow row) {
    EndpointExportImport bean = row.bean();
    Endpoint endpoint = new Endpoint();
    endpoint.setName(bean.getName());
    endpoint.setDescription(bean.getDescription());
    endpoint.setHostname(bean.getHostname());
    endpoint.setPlatform(bean.getPlatform());
    endpoint.setArch(bean.getArch());
    endpoint.setIps(EndpointMapper.setIps(row.cells().ips()));
    endpoint.setMacAddresses(EndpointMapper.setMacAddresses(row.cells().macAddresses()));
    List<Tag> tags = new ArrayList<>();
    for (TagExportImport tag : row.cells().tags()) {
      TagCreateInput input = new TagCreateInput();
      input.setName(tag.getName());
      input.setColor(tag.getColor());
      tags.add(tagService.upsertTag(ctx, input));
    }
    endpoint.setTags(iterableToSet(tags));
    endpoint.setEoL(bean.isEol());
    if (bean.getCategory() != null) {
      endpoint.setCategory(bean.getCategory());
      endpoint.setSubcategory(bean.getSubcategory());
    }
    if (StringUtils.isNotBlank(bean.getUrl())) {
      endpoint.setUrl(bean.getUrl());
    }
    endpoint.setInternetFacing(bean.getInternetFacing());
    return endpoint;
  }

  // The column names of the bean, in file order.
  private static List<String> columnsOf(Class<?> type) {
    return Arrays.stream(type.getDeclaredFields())
        .filter(field -> field.isAnnotationPresent(CsvBindByPosition.class))
        .sorted(
            Comparator.comparingInt(
                field -> field.getAnnotation(CsvBindByPosition.class).position()))
        .map(field -> field.getAnnotation(CsvBindByName.class).column())
        .toList();
  }
}
