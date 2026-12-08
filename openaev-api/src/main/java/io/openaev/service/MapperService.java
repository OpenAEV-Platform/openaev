package io.openaev.service;

import static com.opencsv.ICSVWriter.*;
import static io.openaev.helper.StreamHelper.iterableToSet;
import static io.openaev.utils.FilterUtilsJpa.computeFilterGroupJpa;
import static io.openaev.utils.StringUtils.duplicateString;
import static io.openaev.utils.pagination.SearchUtilsJpa.computeSearchJpa;
import static java.io.File.createTempFile;
import static java.time.Instant.now;
import static java.util.stream.StreamSupport.stream;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.opencsv.CSVParser;
import com.opencsv.CSVParserBuilder;
import com.opencsv.CSVReader;
import com.opencsv.CSVReaderBuilder;
import com.opencsv.bean.ColumnPositionMappingStrategy;
import com.opencsv.bean.CsvToBean;
import io.openaev.api.marking_definition.MarkingDefinitionMapper;
import io.openaev.api.marking_definition.dto.MarkingDefinitionExportImport;
import io.openaev.config.TenantWriteScopeResolver;
import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.database.repository.EndpointRepository;
import io.openaev.database.repository.ImportMapperRepository;
import io.openaev.database.repository.InjectorContractRepository;
import io.openaev.database.specification.InjectorContractSpecification;
import io.openaev.helper.ObjectMapperHelper;
import io.openaev.rest.asset.endpoint.form.EndpointExportImport;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.injector_contract.form.InjectorContractExport;
import io.openaev.rest.mapper.export.MapperExportMixins;
import io.openaev.rest.mapper.form.*;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.rest.tag.TagService;
import io.openaev.rest.tag.form.TagCreateInput;
import io.openaev.rest.tag.form.TagExportImport;
import io.openaev.service.marking_definition.MarkingDefinitionService;
import io.openaev.utils.CopyObjectListUtils;
import io.openaev.utils.CsvExportUtils;
import io.openaev.utils.CsvType;
import io.openaev.utils.ThreatArsenalFilterUtils;
import io.openaev.utils.constants.Constants;
import io.openaev.utils.mapper.EndpointMapper;
import io.openaev.utils.pagination.SearchPaginationInput;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.io.File;
import java.io.FileReader;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;
import lombok.RequiredArgsConstructor;
import org.apache.commons.io.FileUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@RequiredArgsConstructor
@Service
public class MapperService {

  // Its column is left out of the export when markings are off.
  private static final String MARKING_DEFINITIONS_FIELD = "markingDefinitions";
  private static final String MARKED_FILE_REFUSED =
      "This file carries markings, which are disabled on this platform: remove the"
          + " asset_marking_definitions column to import it";

  private final ImportMapperRepository importMapperRepository;
  private final InjectorContractRepository injectorContractRepository;
  private final EndpointRepository endpointRepository;
  private final EndpointService endpointService;
  private final MarkingDefinitionService markingDefinitionService;
  private final PreviewFeatureService previewFeatureService;
  private final TenantWriteScopeResolver writeScopeResolver;
  private final UserService userService;

  private final TagService tagService;
  private final ObjectMapper objectMapper;

  private static final String CSV_EMPTY_VALUE = "-";
  private static final String CSV_LIST_SEPARATOR = ", ";

  /**
   * Create and save an ImportMapper object from a MapperAddInput one
   *
   * @param importMapperAddInput The input from the call
   * @return The created ImportMapper
   */
  public ImportMapper createAndSaveImportMapper(
      String tenantId, ImportMapperAddInput importMapperAddInput) {
    ImportMapper importMapper = createImportMapper(importMapperAddInput, tenantId);
    // The new row takes the tenant resolved from the request scope: the query inspector does not
    // attribute INSERT ... VALUES.
    importMapper.setTenant(new Tenant(tenantId));
    return importMapperRepository.save(importMapper);
  }

  public ImportMapper createImportMapper(
      ImportMapperAddInput importMapperAddInput, String tenantId) {
    ImportMapper importMapper = new ImportMapper();
    importMapper.setUpdateAttributes(importMapperAddInput);
    importMapper.setInjectImporters(new HashSet<>());

    Map<String, InjectorContract> mapInjectorContracts =
        getMapOfInjectorContracts(
            importMapperAddInput.getImporters().stream()
                .map(InjectImporterAddInput::getInjectorContractId)
                .toList(),
            tenantId);

    importMapperAddInput
        .getImporters()
        .forEach(
            injectImporterInput -> {
              InjectImporter injectImporter = new InjectImporter();
              injectImporter.setInjectorContract(
                  mapInjectorContracts.get(injectImporterInput.getInjectorContractId()));
              injectImporter.setImportTypeValue(injectImporterInput.getInjectTypeValue());

              injectImporter.setRuleAttributes(new ArrayList<>());
              injectImporterInput
                  .getRuleAttributes()
                  .forEach(
                      ruleAttributeInput -> {
                        injectImporter
                            .getRuleAttributes()
                            .add(
                                CopyObjectListUtils.copyObjectWithoutId(
                                    ruleAttributeInput, RuleAttribute.class));
                      });
              importMapper.getInjectImporters().add(injectImporter);
            });

    return importMapper;
  }

  /**
   * Duplicate importMapper by id
   *
   * @param importMapperId id of the mapper that need to be duplicated
   * @return The duplicated ImportMapper
   */
  @Transactional
  public ImportMapper getDuplicateImportMapper(@NotBlank String importMapperId) {
    if (StringUtils.isNotBlank(importMapperId)) {
      ImportMapper importMapperOrigin =
          importMapperRepository
              .findById(UUID.fromString(importMapperId))
              .orElseThrow(ElementNotFoundException::new);
      ImportMapper importMapper =
          CopyObjectListUtils.copyObjectWithoutId(importMapperOrigin, ImportMapper.class);
      importMapper.setName(duplicateString(importMapperOrigin.getName()));
      importMapper.setInjectImporters(
          getInjectImportersDuplicated(importMapperOrigin.getInjectImporters()));
      return importMapperRepository.save(importMapper);
    }
    throw new ElementNotFoundException();
  }

  private Set<InjectImporter> getInjectImportersDuplicated(
      Collection<InjectImporter> injectImportersOrigin) {
    List<InjectImporter> injectImporters =
        CopyObjectListUtils.copyWithoutIds(
            new ArrayList<>(injectImportersOrigin), InjectImporter.class);
    injectImporters.forEach(
        injectImport -> {
          List<RuleAttribute> ruleAttributes =
              CopyObjectListUtils.copyWithoutIds(
                  injectImport.getRuleAttributes(), RuleAttribute.class);
          injectImport.setRuleAttributes(ruleAttributes);
        });
    return new HashSet<>(injectImporters);
  }

  /**
   * Update an ImportMapper object from a MapperUpdateInput one
   *
   * @param mapperId the id of the mapper that needs to be updated
   * @param importMapperUpdateInput The input from the call
   * @return The updated ImportMapper
   */
  public ImportMapper updateImportMapper(
      String mapperId, ImportMapperUpdateInput importMapperUpdateInput) {
    ImportMapper importMapper =
        importMapperRepository
            .findById(UUID.fromString(mapperId))
            .orElseThrow(ElementNotFoundException::new);
    importMapper.setUpdateAttributes(importMapperUpdateInput);
    importMapper.setUpdateDate(Instant.now());

    // Resolve the importer contracts under the mapper's own tenant (it was found within the
    // request scope).
    Map<String, InjectorContract> mapInjectorContracts =
        getMapOfInjectorContracts(
            importMapperUpdateInput.getImporters().stream()
                .map(InjectImporterUpdateInput::getInjectorContractId)
                .toList(),
            importMapper.getTenant().getId());

    updateInjectImporter(
        importMapperUpdateInput.getImporters(),
        importMapper.getInjectImporters(),
        mapInjectorContracts);

    return importMapperRepository.save(importMapper);
  }

  /**
   * Gets a map of injector contracts by ids
   *
   * @param ids The ids of the injector contracts we want
   * @return The map of injector contracts by ids
   */
  private Map<String, InjectorContract> getMapOfInjectorContracts(
      List<String> ids, String tenantId) {
    return stream(
            injectorContractRepository
                .findAllById(ids.stream().map(s -> new InjectorContractId(s, tenantId)).toList())
                .spliterator(),
            false)
        .collect(Collectors.toMap(InjectorContract::getId, Function.identity()));
  }

  /**
   * Updates rule attributes from a list of input
   *
   * @param ruleAttributesInput the list of rule attributes input
   * @param ruleAttributes the list of rule attributes to update
   */
  private void updateRuleAttributes(
      List<RuleAttributeUpdateInput> ruleAttributesInput, List<RuleAttribute> ruleAttributes) {
    // First, we remove the entities that are no longer linked to the mapper
    ruleAttributes.removeIf(
        ruleAttribute ->
            ruleAttributesInput.stream()
                .noneMatch(importerInput -> ruleAttribute.getId().equals(importerInput.getId())));

    // Then we update the existing ones
    ruleAttributes.forEach(
        ruleAttribute -> {
          RuleAttributeUpdateInput ruleAttributeInput =
              ruleAttributesInput.stream()
                  .filter(
                      ruleAttributeUpdateInput ->
                          ruleAttribute.getId().equals(ruleAttributeUpdateInput.getId()))
                  .findFirst()
                  .orElseThrow(ElementNotFoundException::new);
          ruleAttribute.setUpdateAttributes(ruleAttributeInput);
        });

    // Then we add the new ones
    ruleAttributesInput.forEach(
        ruleAttributeUpdateInput -> {
          if (ruleAttributeUpdateInput.getId() == null
              || ruleAttributeUpdateInput.getId().isBlank()) {
            RuleAttribute ruleAttribute = new RuleAttribute();
            ruleAttribute.setColumns(ruleAttributeUpdateInput.getColumns());
            ruleAttribute.setName(ruleAttributeUpdateInput.getName());
            ruleAttribute.setDefaultValue(ruleAttributeUpdateInput.getDefaultValue());
            ruleAttribute.setAdditionalConfig(ruleAttributeUpdateInput.getAdditionalConfig());
            ruleAttributes.add(ruleAttribute);
          }
        });
  }

  /**
   * Updates a list of inject importers from an input one
   *
   * @param injectImportersInput the input
   * @param injectImporters the inject importers to update
   * @param mapInjectorContracts a map of injector contracts by contract id
   */
  private void updateInjectImporter(
      List<InjectImporterUpdateInput> injectImportersInput,
      Collection<InjectImporter> injectImporters,
      Map<String, InjectorContract> mapInjectorContracts) {
    // First, we remove the entities that are no longer linked to the mapper
    injectImporters.removeIf(
        importer ->
            !injectImportersInput.stream()
                .anyMatch(importerInput -> importer.getId().equals(importerInput.getId())));

    // Then we update the existing ones
    injectImporters.forEach(
        injectImporter -> {
          InjectImporterUpdateInput injectImporterInput =
              injectImportersInput.stream()
                  .filter(
                      injectImporterUpdateInput ->
                          injectImporter.getId().equals(injectImporterUpdateInput.getId()))
                  .findFirst()
                  .orElseThrow(ElementNotFoundException::new);
          injectImporter.setUpdateAttributes(injectImporterInput);
          updateRuleAttributes(
              injectImporterInput.getRuleAttributes(), injectImporter.getRuleAttributes());
        });

    // Then we add the new ones
    injectImportersInput.forEach(
        injectImporterUpdateInput -> {
          if (injectImporterUpdateInput.getId() == null
              || injectImporterUpdateInput.getId().isBlank()) {
            InjectImporter injectImporter = new InjectImporter();
            injectImporter.setInjectorContract(
                mapInjectorContracts.get(injectImporterUpdateInput.getInjectorContractId()));
            injectImporter.setImportTypeValue(injectImporterUpdateInput.getInjectTypeValue());
            injectImporter.setRuleAttributes(new ArrayList<>());
            injectImporterUpdateInput
                .getRuleAttributes()
                .forEach(
                    ruleAttributeInput -> {
                      RuleAttribute ruleAttribute = new RuleAttribute();
                      ruleAttribute.setColumns(ruleAttributeInput.getColumns());
                      ruleAttribute.setName(ruleAttributeInput.getName());
                      ruleAttribute.setDefaultValue(ruleAttributeInput.getDefaultValue());
                      ruleAttribute.setAdditionalConfig(ruleAttributeInput.getAdditionalConfig());
                      injectImporter.getRuleAttributes().add(ruleAttribute);
                    });
            injectImporters.add(injectImporter);
          }
        });
  }

  public String exportMappers(@NotNull final List<String> idsToExport)
      throws JsonProcessingException {
    ObjectMapper objectMapper = ObjectMapperHelper.openAEVJsonMapper();
    List<ImportMapper> mappersList =
        StreamSupport.stream(
                importMapperRepository
                    .findAllById(idsToExport.stream().map(UUID::fromString).toList())
                    .spliterator(),
                false)
            .toList();

    objectMapper.addMixIn(ImportMapper.class, MapperExportMixins.ImportMapper.class);
    objectMapper.addMixIn(InjectImporter.class, MapperExportMixins.InjectImporter.class);
    objectMapper.addMixIn(RuleAttribute.class, MapperExportMixins.RuleAttribute.class);

    return objectMapper.writeValueAsString(mappersList);
  }

  /**
   * Export CSV with options and return the file
   *
   * @param csvType used to know which entity list we want to export
   * @param input used to know which filter we want to apply to get the entity list to export
   * @param ctx the tenants and markings the caller reads, which scope the exported rows
   * @param response used to return the file
   */
  public void exportMappersCsv(
      CsvType csvType, SearchPaginationInput input, TxCtx ctx, HttpServletResponse response) {
    CsvExportConfig<?> exportConfig = resolveCsvExportConfig(csvType);
    exportMappersCsv(exportConfig, input, ctx, response);
  }

  private CsvExportConfig<?> resolveCsvExportConfig(CsvType csvType) {
    return switch (csvType) {
      case ENDPOINTS ->
          new CsvExportConfig<>(
              "Endpoints",
              EndpointExportImport.class,
              this::getEndpointsToExport,
              previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING)
                  ? List.of()
                  : List.of(MARKING_DEFINITIONS_FIELD));
      case INJECTOR_CONTRACTS ->
          // User-facing filename: threat arsenal wording, never the technical
          // "injector contract" name.
          new CsvExportConfig<>(
              "ThreatArsenalItems",
              InjectorContractExport.class,
              this::getInjectorContractsToExport,
              List.of());
      default ->
          throw new BadRequestException("CSV type " + csvType + " for CSV export is not supported");
    };
  }

  private <T> void exportMappersCsv(
      CsvExportConfig<T> exportConfig,
      SearchPaginationInput input,
      TxCtx ctx,
      HttpServletResponse response) {
    try {
      CsvExportUtils.write(
          response,
          exportConfig.filenamePrefix(),
          exportConfig.exporter().export(input, ctx),
          exportConfig.exportClass(),
          exportConfig.ignoredFields());
    } catch (Exception e) {
      throw new RuntimeException("Error during export CSV", e);
    }
  }

  private record CsvExportConfig<T>(
      String filenamePrefix,
      Class<T> exportClass,
      CsvExporter<T> exporter,
      List<String> ignoredFields) {}

  @FunctionalInterface
  private interface CsvExporter<T> {
    List<T> export(SearchPaginationInput input, TxCtx ctx) throws Exception;
  }

  private List<EndpointExportImport> getEndpointsToExport(SearchPaginationInput input, TxCtx ctx)
      throws JsonProcessingException {
    Specification<Endpoint> filterSpecifications = computeFilterGroupJpa(input.getFilterGroup());
    filterSpecifications = filterSpecifications.and(computeSearchJpa(input.getTextSearch()));
    List<Endpoint> endpointsToProcess = endpointRepository.findAll(filterSpecifications);
    Map<String, MarkingDefinition> markingsById = exportableMarkingsById(ctx);
    List<EndpointExportImport> exports = new ArrayList<>();
    EndpointExportImport endpointExport;
    for (Endpoint endpoint : endpointsToProcess) {
      endpointExport = new EndpointExportImport();
      endpointExport.setName(endpoint.getName());
      endpointExport.setDescription(endpoint.getDescription());
      endpointExport.setHostname(endpoint.getHostname());
      endpointExport.setIps(objectMapper.writeValueAsString(endpoint.getIps()));
      endpointExport.setMacAddresses(objectMapper.writeValueAsString(endpoint.getMacAddresses()));
      endpointExport.setPlatform(endpoint.getPlatform());
      endpointExport.setArch(endpoint.getArch());
      endpointExport.setTags(
          objectMapper.writeValueAsString(
              endpoint.getTags().stream()
                  .map(tag -> new TagExportImport(tag.getName(), tag.getColor()))
                  .collect(Collectors.toSet())));
      endpointExport.setEol(endpoint.isEoL());
      endpointExport.setCategory(endpoint.getCategory());
      endpointExport.setSubcategory(endpoint.getSubcategory());
      endpointExport.setUrl(endpoint.getUrl());
      endpointExport.setInternetFacing(endpoint.getInternetFacing());
      endpointExport.setMarkingDefinitions(markingsCell(endpoint.getMarkingIds(), markingsById));
      exports.add(endpointExport);
    }
    return exports;
  }

  // The caller only reads endpoints whose markings they all hold, so the markings they may assign
  // cover every marking of the exported endpoints. Empty when markings are off.
  private Map<String, MarkingDefinition> exportableMarkingsById(TxCtx ctx) {
    if (!previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING)) {
      return Map.of();
    }
    return markingDefinitionService.listAssignable(ctx).stream()
        .collect(Collectors.toMap(MarkingDefinition::getId, Function.identity()));
  }

  // Sorted by type then order, so that two exports of the same endpoints give the same file.
  private String markingsCell(String[] markingIds, Map<String, MarkingDefinition> markingsById)
      throws JsonProcessingException {
    if (markingIds == null || markingsById.isEmpty()) {
      return "";
    }
    List<MarkingDefinitionExportImport> markings =
        Arrays.stream(markingIds)
            .map(markingsById::get)
            .filter(Objects::nonNull)
            .sorted(
                Comparator.comparing(MarkingDefinition::getType)
                    .thenComparing(MarkingDefinition::getOrder))
            .map(MarkingDefinitionMapper::toCsvExport)
            .toList();
    return markings.isEmpty() ? "" : objectMapper.writeValueAsString(markings);
  }

  private List<InjectorContractExport> getInjectorContractsToExport(
      SearchPaginationInput input, TxCtx ctx) {
    SearchPaginationInput translated = ThreatArsenalFilterUtils.translateSearchInput(input);
    Specification<InjectorContract> filterSpecifications =
        computeFilterGroupJpa(translated.getFilterGroup());
    filterSpecifications = filterSpecifications.and(computeSearchJpa(translated.getTextSearch()));
    // One row per contract id, from the same ranked copy the search lists: the best-ranked copy
    // the caller can see
    Specification<InjectorContract> visible =
        InjectorContractSpecification.hasAccessToInjectorContract(userService.currentUser());
    Specification<InjectorContract> onePerId =
        filterSpecifications
            .and(visible)
            .and(InjectorContractSpecification.onePerContractId(filterSpecifications.and(visible)));

    return injectorContractRepository.findAll(onePerId).stream()
        .map(this::toInjectorContractExport)
        .toList();
  }

  private InjectorContractExport toInjectorContractExport(InjectorContract injectorContract) {
    Payload payload = injectorContract.getPayload();

    InjectorContractExport injectorContractExport = new InjectorContractExport();
    injectorContractExport.setType(resolveContractType(injectorContract, payload));
    injectorContractExport.setName(resolveContractName(injectorContract));
    injectorContractExport.setDomains(
        joinValues(injectorContract.getDomains().stream().map(Domain::getName).sorted().toList()));
    injectorContractExport.setPlatforms(
        joinValues(
            Arrays.stream(injectorContract.getPlatforms()).map(Enum::name).sorted().toList()));
    injectorContractExport.setStatus(
        payload != null ? toCsvValue(payload.getStatus()) : CSV_EMPTY_VALUE);
    injectorContractExport.setTags(
        joinValues(injectorContract.getTags().stream().map(Tag::getName).sorted().toList()));
    injectorContractExport.setDescription(
        payload != null ? toCsvValue(payload.getDescription()) : CSV_EMPTY_VALUE);
    injectorContractExport.setSource(
        payload != null ? toCsvValue(payload.getSource()) : CSV_EMPTY_VALUE);
    injectorContractExport.setAttackPattern(
        joinValues(
            injectorContract.getAttackPatterns().stream()
                .map(AttackPattern::getName)
                .sorted()
                .toList()));
    injectorContractExport.setOrigin(payload == null ? "injector" : "payload");
    injectorContractExport.setUpdatedAt(toCsvValue(injectorContract.getUpdatedAt()));
    injectorContractExport.setCreatedAt(
        payload != null
            ? toCsvValue(payload.getCreatedAt())
            : toCsvValue(injectorContract.getCreatedAt()));

    return injectorContractExport;
  }

  private String resolveContractType(InjectorContract injectorContract, Payload payload) {
    if (payload != null) {
      if (payload.getCollectorTypeValue() != null && !payload.getCollectorTypeValue().isBlank()) {
        return payload.getCollectorTypeValue();
      }
      if (payload.getType() != null && !payload.getType().isBlank()) {
        return payload.getType();
      }
    }

    return injectorContract.getInjectorType() != null
        ? toCsvValue(injectorContract.getInjectorType())
        : CSV_EMPTY_VALUE;
  }

  private String resolveContractName(InjectorContract injectorContract) {
    Map<String, String> labels = injectorContract.getLabels();
    if (labels == null || labels.isEmpty()) {
      return CSV_EMPTY_VALUE;
    }

    String englishLabel = labels.get("en");
    if (englishLabel != null && !englishLabel.isBlank()) {
      return englishLabel;
    }

    return labels.entrySet().stream()
        .sorted(Map.Entry.comparingByKey())
        .map(Map.Entry::getValue)
        .filter(value -> value != null && !value.isBlank())
        .findFirst()
        .orElse(CSV_EMPTY_VALUE);
  }

  private String joinValues(List<String> values) {
    String joinedValues =
        values.stream()
            .filter(value -> value != null && !value.isBlank())
            .collect(Collectors.joining(CSV_LIST_SEPARATOR));
    return joinedValues.isBlank() ? CSV_EMPTY_VALUE : joinedValues;
  }

  private String toCsvValue(Enum<?> value) {
    return value == null ? CSV_EMPTY_VALUE : value.name();
  }

  private String toCsvValue(Instant value) {
    return value == null ? CSV_EMPTY_VALUE : value.toString();
  }

  private String toCsvValue(String value) {
    return value == null || value.isBlank() ? CSV_EMPTY_VALUE : value;
  }

  /**
   * Import CSV with options
   *
   * @param file file to import
   * @param csvType entity to know which columns format we use for the import
   * @throws Exception exception if problem during the import
   */
  public void importMappersCsv(TxCtx ctx, MultipartFile file, CsvType csvType) throws Exception {
    File tempFile = createTempFile("openaev-import-" + now().getEpochSecond(), ".csv");
    FileUtils.copyInputStreamToFile(file.getInputStream(), tempFile);

    try {
      CSVParser csvParser =
          new CSVParserBuilder()
              .withSeparator(DEFAULT_SEPARATOR)
              .withIgnoreQuotations(false)
              .build();

      CSVReader csvReader =
          new CSVReaderBuilder(new FileReader(tempFile))
              .withSkipLines(1)
              .withCSVParser(csvParser)
              .build();

      switch (csvType) {
        case ENDPOINTS:
          try {
            importEndpointsCsv(ctx, createEndpointsMappingStrategy(), csvReader);
          } catch (BadRequestException e) {
            throw e;
          } catch (Exception e) {
            throw new RuntimeException("Error during import CSV", e);
          }
          break;
        default:
          throw new BadRequestException(
              "CsvType type " + csvType + " for CSV export is not supported");
      }
    } finally {
      tempFile.delete();
    }
  }

  private void importEndpointsCsv(
      TxCtx ctx, ColumnPositionMappingStrategy columnPositionMappingStrategy, CSVReader csvReader)
      throws JsonProcessingException {

    CsvToBean csv = new CsvToBean();
    csv.setCsvReader(csvReader);
    csv.setMappingStrategy(columnPositionMappingStrategy);

    List list = csv.parse();

    // Every row's classification is checked before the first write, so an invalid subcategory on
    // row N refuses the file instead of leaving rows 1 to N-1 imported.
    for (Object object : list) {
      EndpointExportImport row = (EndpointExportImport) object;
      if (row.getCategory() != null || row.getSubcategory() != null) {
        AssetCategorizationValidator.validate(row.getCategory(), row.getSubcategory());
      }
      if (StringUtils.isNotBlank(row.getMarkingDefinitions())) {
        throw new BadRequestException(MARKED_FILE_REFUSED);
      }
    }

    for (Object object : list) {
      Endpoint endpoint = buildEndpoint(ctx, (EndpointExportImport) object);
      // CSV import writes into the tenant the request selected: createEndpoint takes the tenant as
      // a required argument, resolved from the request scope. tenantForWrite refuses an ambiguous
      // multi-tenant scope with a 400.
      endpointService.createEndpoint(endpoint, writeScopeResolver.tenantForWrite(ctx, null));
    }
  }

  /** The endpoint a row of an endpoint file describes, its tags upserted; markings excluded. */
  public Endpoint buildEndpoint(TxCtx ctx, EndpointExportImport endpointExportImport)
      throws JsonProcessingException {
    Endpoint endpoint = new Endpoint();
    endpoint.setName(endpointExportImport.getName());
    endpoint.setDescription(endpointExportImport.getDescription());
    endpoint.setHostname(endpointExportImport.getHostname());
    endpoint.setPlatform(endpointExportImport.getPlatform());
    endpoint.setArch(endpointExportImport.getArch());
    endpoint.setIps(
        EndpointMapper.setIps(
            objectMapper.readValue(endpointExportImport.getIps(), new TypeReference<>() {})));
    endpoint.setMacAddresses(
        EndpointMapper.setMacAddresses(
            objectMapper.readValue(
                endpointExportImport.getMacAddresses(), new TypeReference<>() {})));

    List<Tag> tagsForCreation = new ArrayList<>();
    Set<TagExportImport> endpointExportImportTags =
        objectMapper.readValue(endpointExportImport.getTags(), new TypeReference<>() {});
    for (TagExportImport tag : endpointExportImportTags) {
      TagCreateInput tagCreateInput = new TagCreateInput();
      tagCreateInput.setName(tag.getName());
      tagCreateInput.setColor(tag.getColor());
      tagsForCreation.add(this.tagService.upsertTag(ctx, tagCreateInput));
    }
    endpoint.setTags(iterableToSet(tagsForCreation));
    endpoint.setEoL(endpointExportImport.isEol());
    if (endpointExportImport.getCategory() != null) {
      endpoint.setCategory(endpointExportImport.getCategory());
      endpoint.setSubcategory(endpointExportImport.getSubcategory());
    }
    if (StringUtils.isNotBlank(endpointExportImport.getUrl())) {
      endpoint.setUrl(endpointExportImport.getUrl().trim());
    }
    endpoint.setInternetFacing(endpointExportImport.getInternetFacing());
    return endpoint;
  }

  /** Reads an endpoint row by the {@code @CsvBindByPosition} of {@link EndpointExportImport}. */
  public static ColumnPositionMappingStrategy<EndpointExportImport>
      createEndpointsMappingStrategy() {
    ColumnPositionMappingStrategy<EndpointExportImport> strategy =
        new ColumnPositionMappingStrategy<>();
    strategy.setType(EndpointExportImport.class);
    return strategy;
  }

  public void importMappers(String tenantId, List<ImportMapperAddInput> mappers) {
    importMapperRepository.saveAll(
        mappers.stream()
            .map(m -> createImportMapper(m, tenantId))
            .peek(
                (m) -> {
                  m.setName(m.getName() + "%s".formatted(Constants.IMPORTED_OBJECT_NAME_SUFFIX));
                  m.setTenant(new Tenant(tenantId));
                })
            .toList());
  }
}
