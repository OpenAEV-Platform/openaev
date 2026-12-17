package io.openaev.rest.payload.service;

import static io.openaev.database.model.InjectorContract.CONTRACT_ELEMENT_CONTENT_KEY_TARGETED_ASSET_SEPARATOR;
import static io.openaev.database.model.InjectorContract.CONTRACT_ELEMENT_CONTENT_KEY_TARGETED_PROPERTY;
import static io.openaev.database.model.Tag.OPENCTI_TAG_NAME;
import static io.openaev.helper.SupportedLanguage.en;
import static io.openaev.helper.SupportedLanguage.fr;
import static io.openaev.injector_contract.Contract.executableContract;
import static io.openaev.injector_contract.ContractCardinality.Multiple;
import static io.openaev.injector_contract.ContractDef.contractBuilder;
import static io.openaev.injector_contract.fields.ContractAsset.assetField;
import static io.openaev.injector_contract.fields.ContractAssetGroup.assetGroupField;
import static io.openaev.injector_contract.fields.ContractDocument.documentField;
import static io.openaev.injector_contract.fields.ContractExpectations.expectationsField;
import static io.openaev.injector_contract.fields.ContractSelect.selectFieldWithDefault;
import static io.openaev.injector_contract.fields.ContractText.textField;
import static io.openaev.service.stix.SecurityCoverageInjectService.ALL_PLATFORMS;
import static io.openaev.utils.ArchitectureFilterUtils.handleArchitectureFilter;
import static io.openaev.utils.TxCtxScopeUtils.tenantIdsFromHTTPCtx;
import static io.openaev.utils.pagination.PaginationUtils.buildPaginationJPA;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.aop.lock.Lock;
import io.openaev.aop.lock.LockResourceType;
import io.openaev.config.TenantWriteScopeResolver;
import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.database.raw.RawPayloadRelatedIds;
import io.openaev.database.repository.*;
import io.openaev.database.specification.PayloadSpecification;
import io.openaev.database.specification.SpecificationUtils;
import io.openaev.expectation.ExpectationBuilderService;
import io.openaev.helper.SupportedLanguage;
import io.openaev.injector_contract.Contract;
import io.openaev.injector_contract.ContractConfig;
import io.openaev.injector_contract.ContractDef;
import io.openaev.injector_contract.ContractTargetedProperty;
import io.openaev.injector_contract.fields.*;
import io.openaev.injectors.openaev.util.OpenAEVObfuscationMap;
import io.openaev.model.inject.form.Expectation;
import io.openaev.rest.document.DocumentService;
import io.openaev.rest.domain.DomainService;
import io.openaev.rest.domain.enums.PresetDomain;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.inject.service.InjectIndexCleanupService;
import io.openaev.rest.injector_contract.InjectorContractService;
import io.openaev.rest.injector_contract.form.InjectorContractDomainDTO;
import io.openaev.rest.payload.PayloadUtils;
import io.openaev.rest.payload.output.PayloadOutput;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.rest.tag.TagService;
import io.openaev.service.AuthorService;
import io.openaev.service.PermissionService;
import io.openaev.service.PreviewFeatureService;
import io.openaev.service.UserService;
import io.openaev.service.chaining.ChainingStepCleanupService;
import io.openaev.service.payload.PayloadContentHashService;
import io.openaev.service.payload_approval.PayloadApprovalService;
import io.openaev.service.vulnerability.InstalledProductMatcher;
import io.openaev.service.vulnerability.InstalledVersionCheckScripts;
import io.openaev.telemetry.metric_collectors.ResultsMetricCollector;
import io.openaev.utils.mapper.PayloadMapper;
import io.openaev.utils.pagination.SearchPaginationInput;
import jakarta.annotation.Nullable;
import jakarta.annotation.Resource;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.Hibernate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.domain.Page;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@RequiredArgsConstructor
@Service
@Slf4j
public class PayloadService {

  public static final String PAYLOAD_NAME_TAKEN = "A payload with this name already exists";

  public static final String DYNAMIC_DNS_RESOLUTION_HOSTNAME_KEY = "dynamic_hostname_key";
  public static final String DYNAMIC_DNS_RESOLUTION_HOSTNAME_VARIABLE =
      "#{" + DYNAMIC_DNS_RESOLUTION_HOSTNAME_KEY + "}";
  private static final String DYNAMIC_DNS_RESOLUTION_UUID = "ff16dc60-ea6f-4925-8509-20557e09c676";
  private static final String INSTALLED_VERSION_CHECK_UUID = "5b7c3f0e-2a6d-4e7b-9a51-0c8e1f4d2b63";

  @Resource protected ObjectMapper mapper;

  private final PayloadRepository payloadRepository;
  private final PayloadContentHashService payloadContentHashService;
  private final InjectorRepository injectorRepository;
  private final InjectorContractRepository injectorContractRepository;
  private final ExpectationBuilderService expectationBuilderService;
  private final UserService userService;
  private final AuthorService authorService;
  private final PayloadApprovalService payloadApprovalService;
  // PermissionService reaches the inject services, which reach this service through the threat
  // arsenal services: @Lazy setter injection breaks the cycle, as in TenantGroupService.
  private PermissionService permissionService;
  private final DocumentService documentService;
  private final PayloadUtils payloadUtils;
  private final ResultsMetricCollector resultsMetricCollector;
  private final DomainService domainService;
  private final TagService tagService;
  private final InjectIndexCleanupService injectIndexCleanupService;
  private final ChainingStepCleanupService chainingStepCleanupService;
  private final InjectorContractService injectorContractService;
  private final TenantWriteScopeResolver writeScopeResolver;
  private final PreviewFeatureService previewFeatureService;

  private final PayloadMapper payloadMapper;

  @Autowired
  public void setPermissionService(@Lazy PermissionService permissionService) {
    this.permissionService = permissionService;
  }

  // -- INJECTOR CONTRACT --

  public InjectorContract synchroniseInjectorContractBasedOnPayload(
      Payload payload, List<AttackPattern> attackPatterns, Set<Domain> domains, Set<Tag> tags) {
    // Every payload write passes here.
    payload.setContentHash(payloadContentHashService.hash(payload, attackPatterns).orElse(null));
    // A contract lives in its payload's tenant. findAllByPayloads is scoped only by the ambient
    // TxCtx, which for a global (non-selector) request authorizes every tenant the caller can see -
    // built-in payload injectors repeat across tenants, so the raw result can mix several tenants'
    // rows. Narrow to the payload's own tenant before picking the reference injector and building
    // the injector links, otherwise the contract (stamped on the payload's tenant) could reference
    // another tenant's injector or fail on the injectors_injector_contracts FK.
    List<Injector> injectors = payloadInjectors(payload.getTenant().getId());

    Injector referenceInjector = injectors.isEmpty() ? null : injectors.getFirst();
    if (referenceInjector == null) {
      return null;
    }

    InjectorContract injectorContractToUpdate =
        injectorContractRepository
            .findInjectorContractByPayload(payload)
            .orElseGet(
                () -> {
                  String contractId = String.valueOf(UUID.randomUUID());
                  InjectorContract newContract = new InjectorContract();
                  newContract.setId(contractId);
                  // InjectorContract has no listener that stamps a tenant, so the new contract
                  // takes its payload's tenant here: a contract lives in its payload's tenant.
                  newContract.setTenant(payload.getTenant());
                  return newContract;
                });

    setInjectorContractPropertyBasedOnPayload(
        injectorContractToUpdate, payload, attackPatterns, domains, tags, referenceInjector);
    InjectorContract injectorContractSaved =
        injectorContractRepository.save(injectorContractToUpdate);

    // Link contract to all payload-supporting injectors via the owning side
    Set<String> injectorIds = injectors.stream().map(Injector::getId).collect(Collectors.toSet());
    injectorContractRepository.addContractToPayloadsInjectors(
        injectorIds, injectorContractSaved.getCompositeId().getId());

    return injectorContractSaved;
  }

  /** Without an injector running payloads in the tenant, no payload contract can be rebuilt. */
  public boolean hasPayloadInjector(String tenantId) {
    return !payloadInjectors(tenantId).isEmpty();
  }

  private List<Injector> payloadInjectors(String tenantId) {
    return this.injectorRepository.findAllByPayloads(true).stream()
        .filter(injector -> tenantId.equals(injector.getTenantId()))
        .toList();
  }

  /**
   * Saves the payload and rebuilds its contract, keeping the attack patterns, domains and tags of
   * the contract. Empty when the payload has no contract, or no payload injector to rebuild it.
   */
  public Optional<InjectorContract> saveAndRebuildContract(Payload payload) {
    Payload saved = payloadRepository.save(payload);
    return injectorContractRepository
        .findInjectorContractByPayload(saved)
        .map(
            contract ->
                synchroniseInjectorContractBasedOnPayload(
                    saved,
                    contract.getAttackPatterns(),
                    contract.getDomains(),
                    contract.getTags()));
  }

  private void setInjectorContractPropertyBasedOnPayload(
      @NotNull InjectorContract injectorContract,
      @NotNull Payload payload,
      List<AttackPattern> attackPatterns,
      Set<Domain> domains,
      Set<Tag> tags,
      Injector injector) {
    Map<String, String> labels = Map.of("en", payload.getName(), "fr", payload.getName());
    injectorContract.setLabels(labels);
    injectorContract.setNeedsExecutor(true);
    injectorContract.setManual(false);
    injectorContract.addInjector(injector);
    injectorContract.setPayload(payload);
    injectorContract.setPlatforms(payload.getPlatforms());
    injectorContract.setDomains(new HashSet<>(domains));
    injectorContract.setTags(new HashSet<>(tags));
    injectorContract.setAttackPatterns(new ArrayList<>(attackPatterns));
    injectorContract.setAtomicTesting(true);

    try {
      Contract contract =
          buildContract(injectorContract.getId(), injector, payload, new HashSet<>(domains));
      String content = mapper.writeValueAsString(contract);
      injectorContract.setContent(content);
      injectorContract.setConvertedContent(mapper.readValue(content, ObjectNode.class));
    } catch (JsonProcessingException e) {
      throw new RuntimeException(e);
    }
  }

  private ContractChoiceInformation obfuscatorField(String executor) {
    OpenAEVObfuscationMap obfuscationMap = new OpenAEVObfuscationMap(executor);
    Map<String, String> obfuscationInfo = obfuscationMap.getAllObfuscationInfo();
    return ContractChoiceInformation.choiceInformationField(
        "obfuscator", "Obfuscators", obfuscationInfo, obfuscationMap.getDefaultObfuscator());
  }

  private List<ContractElement> targetedAssetFields(String key, PayloadArgument payloadArgument) {
    ContractElement targetedAssetField = new ContractTargetedAsset(key, key);
    targetedAssetField.setArgumentType(payloadArgument.getType());

    Map<String, String> targetPropertySelectorMap = new HashMap<>();
    for (ContractTargetedProperty property : ContractTargetedProperty.values()) {
      targetPropertySelectorMap.put(property.name(), property.label);
    }
    ContractElement targetPropertySelector =
        selectFieldWithDefault(
            CONTRACT_ELEMENT_CONTENT_KEY_TARGETED_PROPERTY + "-" + key,
            "Targeted Property",
            targetPropertySelectorMap,
            payloadArgument.getDefaultValue());
    targetPropertySelector.setLinkedFields(List.of(targetedAssetField));

    ContractElement separatorField =
        textField(
            CONTRACT_ELEMENT_CONTENT_KEY_TARGETED_ASSET_SEPARATOR + "-" + key,
            "Separator",
            payloadArgument.getSeparator());
    separatorField.setLinkedFields(List.of(targetedAssetField));

    return List.of(targetedAssetField, targetPropertySelector, separatorField);
  }

  private Contract buildContract(
      @NotNull final String contractId,
      @NotNull final Injector injector,
      @NotNull final Payload payload,
      final Set<Domain> domains) {
    Map<SupportedLanguage, String> labels = Map.of(en, injector.getName(), fr, injector.getName());
    ContractConfig contractConfig =
        new ContractConfig(
            injector.getType(),
            labels,
            "#000000",
            "#000000",
            "/img/icon-" + injector.getType() + ".png");
    ContractAsset assetField = assetField(Multiple);
    ContractAssetGroup assetGroupField = assetGroupField(Multiple);
    ContractExpectations expectationsField =
        createContractExpectationsBasedOnPayload(
            payload.getExpectations(), payload.getExpectedSecurityPlatforms());
    ContractDef builder = contractBuilder();
    builder.mandatoryGroup(assetField, assetGroupField);

    if (Objects.equals(payload.getType(), Command.COMMAND_TYPE)) {
      builder.optional(obfuscatorField(((Command) payload).getExecutor()));
    }

    builder.optional(expectationsField);
    if (payload.getArguments() != null) {
      payload
          .getArguments()
          .forEach(
              payloadArgument -> {
                if (PrimitiveType.TargetedAsset == payloadArgument.getType()) {
                  List<ContractElement> targetedAssetsFields =
                      targetedAssetFields(payloadArgument.getKey(), payloadArgument);
                  targetedAssetsFields.forEach(builder::mandatory);
                } else if (PrimitiveType.Document == payloadArgument.getType()) {
                  ContractElement documentField =
                      documentField(
                          payloadArgument.getKey(),
                          payloadArgument.getKey(),
                          payloadArgument.getDefaultValue());
                  documentField.setArgumentType(payloadArgument.getType());
                  builder.mandatory(documentField);
                } else {
                  ContractElement textField =
                      textField(
                          payloadArgument.getKey(),
                          payloadArgument.getKey(),
                          payloadArgument.getDefaultValue());
                  textField.setArgumentType(payloadArgument.getType());
                  builder.mandatory(textField);
                }
              });
    }
    // A payload with no platforms must never crash contract building: Arrays.asList(null) throws an
    // NPE, turning a bad/partial update into a 500. Treat a missing platform array as "no
    // platforms".
    Endpoint.PLATFORM_TYPE[] payloadPlatforms = payload.getPlatforms();
    return executableContract(
        contractConfig,
        contractId,
        Map.of(en, payload.getName(), fr, payload.getName()),
        builder.build(),
        payloadPlatforms == null ? List.of() : Arrays.asList(payloadPlatforms),
        true,
        domains);
  }

  private ContractExpectations createContractExpectationsBasedOnPayload(
      BaseInjectExpectation.EXPECTATION_TYPE[] expectationTypes,
      Map<BaseInjectExpectation.EXPECTATION_TYPE, List<SecurityPlatform.SECURITY_PLATFORM_TYPE>>
          expectedSecurityPlatforms) {
    Expectation preventionExpectation =
        withExpectedSecurityPlatforms(
            this.expectationBuilderService.buildPreventionExpectation(),
            BaseInjectExpectation.EXPECTATION_TYPE.PREVENTION,
            expectedSecurityPlatforms);
    Expectation detectionExpectation =
        withExpectedSecurityPlatforms(
            this.expectationBuilderService.buildDetectionExpectation(),
            BaseInjectExpectation.EXPECTATION_TYPE.DETECTION,
            expectedSecurityPlatforms);
    Expectation loggingExpectation =
        withExpectedSecurityPlatforms(
            this.expectationBuilderService.buildLoggingExpectation(),
            BaseInjectExpectation.EXPECTATION_TYPE.LOGGING,
            expectedSecurityPlatforms);
    Expectation vulnerableExpectation =
        withExpectedSecurityPlatforms(
            this.expectationBuilderService.buildVulnerabilityExpectation(),
            BaseInjectExpectation.EXPECTATION_TYPE.VULNERABILITY,
            expectedSecurityPlatforms);

    if (expectationTypes != null) {
      for (BaseInjectExpectation.EXPECTATION_TYPE type : expectationTypes) {
        switch (type) {
          case DETECTION -> detectionExpectation.setPredefined(true);
          case PREVENTION -> preventionExpectation.setPredefined(true);
          case LOGGING -> loggingExpectation.setPredefined(true);
          case VULNERABILITY -> vulnerableExpectation.setPredefined(true);
          default -> throw new IllegalArgumentException("Unsupported expectation type: " + type);
        }
      }
    }

    List<Expectation> expectations =
        new ArrayList<>(List.of(detectionExpectation, preventionExpectation));
    // The contract is stored at payload synchronisation: a contract built while the preview feature
    // is off only offers LOGGING at its next synchronisation.
    if (previewFeatureService.isFeatureEnabled(PreviewFeature.LOGGING_EXPECTATION)) {
      expectations.add(loggingExpectation);
    }
    expectations.add(vulnerableExpectation);
    return expectationsField(expectations);
  }

  /**
   * Applies the payload's optional expected security platform types to the predefined expectation
   * of the given type. Absent / empty means "any platform" (legacy behaviour), so the expectation
   * keeps its empty list.
   */
  private Expectation withExpectedSecurityPlatforms(
      Expectation expectation,
      BaseInjectExpectation.EXPECTATION_TYPE type,
      Map<BaseInjectExpectation.EXPECTATION_TYPE, List<SecurityPlatform.SECURITY_PLATFORM_TYPE>>
          expectedSecurityPlatforms) {
    if (expectedSecurityPlatforms != null) {
      List<SecurityPlatform.SECURITY_PLATFORM_TYPE> expected = expectedSecurityPlatforms.get(type);
      if (expected != null && !expected.isEmpty()) {
        expectation.setExpectedSecurityPlatformTypes(new ArrayList<>(expected));
      }
    }
    return expectation;
  }

  // -- OUTPUT --

  public PayloadOutput convertPayloadInjectorContractCreationToPayloadOutput(
      PayloadCreationService.PayloadInjectorContractCreationResult result) {
    return payloadMapper.toPayloadOutput(
        result.payload(),
        result.injectorContract().getAttackPatterns().stream()
            .map(AttackPattern::getId)
            .collect(Collectors.toList()),
        result.injectorContract().getDomains().stream()
            .map(Domain::getId)
            .collect(Collectors.toList()),
        result.injectorContract().getTags().stream().map(Tag::getId).collect(Collectors.toList()));
  }

  // -- READ --

  public record PayloadWithRelatedEntities(
      Payload payload,
      List<String> attackPatternIds,
      List<String> domainIds,
      List<String> tagIds) {}

  public Payload payload(String tenantId, String payloadId) {
    return payloadRepository
        .findByIdAndTenantId(payloadId, tenantId)
        .orElseThrow(() -> new ElementNotFoundException("Payload not found"));
  }

  public List<Payload> findAllBySource(String tenantId, Payload.PAYLOAD_SOURCE source) {
    return payloadRepository.findAllByTenantIdAndIdentitySource(tenantId, source);
  }

  /** Every version of a payload in the tenant. */
  public List<Payload> versions(String tenantId, String externalId) {
    return payloadRepository.findAllByTenantIdAndIdentityExternalId(tenantId, externalId);
  }

  /** Every version of these catalogue payloads in the tenant. */
  public List<Payload> versions(String tenantId, Collection<String> externalIds) {
    return payloadRepository.findAllByTenantIdAndIdentityExternalIdIn(tenantId, externalIds);
  }

  /** Every version of this payload in the tenant, itself included. */
  public List<Payload> versionsOf(String tenantId, Payload payload) {
    return payloadRepository.findAllVersionsByTenantIdAndPayloadId(tenantId, payload.getId());
  }

  /** The customized copies built on one of these versions, at their latest version. */
  public List<Payload> latestCopiesOf(String tenantId, Collection<Payload> bases) {
    return payloadRepository.findAllByTenantIdAndBaseIn(tenantId, bases).stream()
        .filter(Payload::isLatest)
        .toList();
  }

  public PayloadWithRelatedEntities findPayloadWithRelatedEntities(String payloadId) {
    Payload payload =
        payloadRepository.findById(payloadId).orElseThrow(ElementNotFoundException::new);
    RawPayloadRelatedIds relatedIds =
        injectorContractRepository.findRelatedIdsByPayloadId(payloadId).orElse(null);

    List<String> attackPatternIds =
        relatedIds != null ? relatedIds.getAttack_pattern_ids() : List.of();
    List<String> domainIds = relatedIds != null ? relatedIds.getDomain_ids() : List.of();
    List<String> tagIds = relatedIds != null ? relatedIds.getTag_ids() : List.of();

    return new PayloadWithRelatedEntities(payload, attackPatternIds, domainIds, tagIds);
  }

  // -- NAME --

  /** No other payload of the tenant may use this name; the versions of a payload share it. */
  public void assertNameAvailable(String tenantId, String name, @Nullable String payloadId) {
    if (name != null
        && !name.isBlank()
        && payloadRepository.existsByTenantIdAndNameOutsideVersionsOf(tenantId, name, payloadId)) {
      throw new BadRequestException(PAYLOAD_NAME_TAKEN);
    }
  }

  /** Keeping its name never fails: a tenant may already hold duplicates, e.g. from a catalogue. */
  public void assertRenameAvailable(Payload payload, String name) {
    if (!sameName(payload.getName(), name)) {
      assertNameAvailable(payload.getTenant().getId(), name, payload.getId());
    }
  }

  private static boolean sameName(String current, String name) {
    return current != null && name != null && current.trim().equalsIgnoreCase(name.trim());
  }

  // -- APPROVAL --

  /**
   * Loads a payload with a row lock held until the end of the transaction, for an approval
   * decision: an edit of the same payload waits for the decision, or the decision waits for it.
   */
  public Payload payloadForDecision(@NotBlank final String payloadId) {
    return payloadRepository
        .findByIdForUpdate(payloadId)
        .orElseThrow(() -> new ElementNotFoundException("Payload not found: " + payloadId));
  }

  // -- DUPLICATE --

  public PayloadCreationService.PayloadInjectorContractCreationResult duplicate(
      @NotBlank final String payloadId) {
    Payload origin =
        this.payloadRepository
            .findById(payloadId)
            .orElseThrow(() -> new ElementNotFoundException("Payload not found: " + payloadId));
    // Telemetry: one payload duplicated (community payload customization signal),
    // counted only once the origin payload is known to exist.
    resultsMetricCollector.recordPayloadDuplicated();
    Optional<InjectorContract> originInjectorContract =
        injectorContractRepository.findInjectorContractByPayload(origin);

    Payload duplicatedPayload = generateDuplicatedPayload(origin);
    // A duplicate is a new manual payload, authored by the user duplicating it; without a user it
    // keeps the author copied from the origin.
    authorService.authorByCurrentUser(duplicatedPayload);
    // The copy is a new write of the duplicating user (null in system flows), never the origin's.
    User duplicatingUser = userService.currentUserOrNull();
    duplicatedPayload.setLastModifiedBy(duplicatingUser);
    Payload duplicated = payloadRepository.save(duplicatedPayload);
    payloadApprovalService.onWrite(duplicated, duplicatingUser, PayloadApproval.ORIGIN.DUPLICATE);
    return new PayloadCreationService.PayloadInjectorContractCreationResult(
        duplicated,
        synchroniseInjectorContractBasedOnPayload(
            duplicated,
            originInjectorContract.isPresent()
                ? originInjectorContract.get().getAttackPatterns()
                : List.of(),
            originInjectorContract.isPresent()
                ? originInjectorContract.get().getDomains()
                : Set.of(),
            originInjectorContract.isPresent()
                ? originInjectorContract.get().getTags()
                : Set.of()));
  }

  public PayloadCreationService.PayloadInjectorContractCreationResult saveWithContract(
      Payload payload, List<AttackPattern> attackPatterns, Set<Domain> domains, Set<Tag> tags) {
    Payload saved = payloadRepository.save(payload);
    return new PayloadCreationService.PayloadInjectorContractCreationResult(
        saved, synchroniseInjectorContractBasedOnPayload(saved, attackPatterns, domains, tags));
  }

  public Payload generateDuplicatedPayload(Payload originalPayload) {
    return switch (originalPayload.getTypeEnum()) {
      case COMMAND -> {
        Command originCommand = (Command) Hibernate.unproxy(originalPayload);
        Command duplicateCommand = new Command();
        payloadUtils.duplicateCommonProperties(originCommand, duplicateCommand);
        yield duplicateCommand;
      }
      case EXECUTABLE -> {
        Executable originExecutable = (Executable) Hibernate.unproxy(originalPayload);
        Executable duplicateExecutable = new Executable();
        payloadUtils.duplicateCommonProperties(originExecutable, duplicateExecutable);
        duplicateExecutable.setExecutableFile(originExecutable.getExecutableFile());
        yield duplicateExecutable;
      }
      case FILE_DROP -> {
        FileDrop originFileDrop = (FileDrop) Hibernate.unproxy(originalPayload);
        FileDrop duplicateFileDrop = new FileDrop();
        payloadUtils.duplicateCommonProperties(originFileDrop, duplicateFileDrop);
        duplicateFileDrop.setFileDropFile(originFileDrop.getFileDropFile());
        yield duplicateFileDrop;
      }
      case DNS_RESOLUTION -> {
        DnsResolution originDnsResolution = (DnsResolution) Hibernate.unproxy(originalPayload);
        DnsResolution duplicateDnsResolution = new DnsResolution();
        payloadUtils.duplicateCommonProperties(originDnsResolution, duplicateDnsResolution);
        yield duplicateDnsResolution;
      }
      case NETWORK_TRAFFIC -> {
        NetworkTraffic originNetworkTraffic = (NetworkTraffic) Hibernate.unproxy(originalPayload);
        NetworkTraffic duplicateNetworkTraffic = new NetworkTraffic();
        payloadUtils.duplicateCommonProperties(originNetworkTraffic, duplicateNetworkTraffic);
        yield duplicateNetworkTraffic;
      }
      case AI_ATTACK -> {
        AiAttack originAiAttack = (AiAttack) Hibernate.unproxy(originalPayload);
        AiAttack duplicateAiAttack = new AiAttack();
        payloadUtils.duplicateCommonProperties(originAiAttack, duplicateAiAttack);
        // duplicateCommonProperties already copies the scalar AiAttack fields; re-copy the
        // mutable JSON-backed structures defensively so the duplicate never shares state with
        // the origin within the same persistence context.
        duplicateAiAttack.setMultiTurn(
            Optional.ofNullable(originAiAttack.getMultiTurn())
                .map(HashMap::new)
                .orElseGet(HashMap::new));
        duplicateAiAttack.setSuccessDetector(
            Optional.ofNullable(originAiAttack.getSuccessDetector())
                .map(HashMap::new)
                .orElseGet(HashMap::new));
        duplicateAiAttack.setConverters(
            Optional.ofNullable(originAiAttack.getConverters())
                .map(String[]::clone)
                .orElseGet(() -> new String[0]));
        yield duplicateAiAttack;
      }
    };
  }

  // -- COLLECTOR --

  public void deprecateNonProcessedPayloadsByCollector(
      TxCtx ctx, String collectorId, List<String> processedPayloadExternalIds) {
    String writeTenant = writeScopeResolver.tenantForWrite(ctx, null);
    List<String> payloadExternalIds =
        payloadRepository.findAllExternalIdsByCollectorId(collectorId, writeTenant);
    List<String> payloadExternalIdsToDeprecate =
        getExternalIdsToDeprecate(payloadExternalIds, processedPayloadExternalIds);
    payloadRepository.setPayloadStatusByExternalIds(
        String.valueOf(Payload.PAYLOAD_STATUS.DEPRECATED),
        payloadExternalIdsToDeprecate,
        writeTenant);
    log.info("Number of deprecated Payloads: {}", payloadExternalIdsToDeprecate.size());
  }

  private static List<String> getExternalIdsToDeprecate(
      List<String> payloadExternalIds, List<String> processedPayloadExternalIds) {
    return payloadExternalIds.stream()
        .filter(externalId -> !processedPayloadExternalIds.contains(externalId))
        .toList();
  }

  // -- SEARCH --

  /**
   * Search payloads with pagination and architecture filter, where the user is granted. The user
   * must have at least OBSERVER grant on the payloads to see them OR have the access capability on
   * payloads. The access capability is read in the tenant of each payload, so the payloads of a
   * tenant are returned whole only when the user holds it there.
   *
   * @param ctx the request scope
   * @param searchPaginationInput the input containing pagination and search criteria
   * @return a paginated list of Payloads
   */
  public Page<Payload> searchPayloads(
      @NotNull final TxCtx ctx, @NotNull final SearchPaginationInput searchPaginationInput) {
    User currentUser = userService.currentUser();
    Set<String> tenantIds = tenantIdsFromHTTPCtx(ctx);
    // An empty scope reads no payload of an active table, so the platform rights decide.
    User platformRights = permissionService.platformRightsOf(currentUser);
    Specification<Payload> readable =
        tenantIds.isEmpty()
            ? SpecificationUtils.hasGrantAccess(
                currentUser.getId(),
                platformRights.isAdminOrBypass(),
                platformRights.getCapabilities().contains(Capability.ACCESS_PAYLOADS),
                Grant.GRANT_TYPE.OBSERVER)
            : null;
    for (String tenantId : tenantIds) {
      Specification<Payload> inTenant = readableInTenant(tenantId, currentUser);
      readable = readable == null ? inTenant : readable.or(inTenant);
    }
    Specification<Payload> readableSpecification = readable;
    return buildPaginationJPA(
        (spec, pageable) ->
            this.payloadRepository.findAll(
                (spec == null ? Specification.<Payload>unrestricted() : spec)
                    .and(PayloadSpecification.withCollectorType())
                    .and(readableSpecification),
                pageable),
        handleArchitectureFilter(searchPaginationInput),
        Payload.class);
  }

  /** The payloads of one tenant the user can read there: by capability, or by an OBSERVER grant. */
  private Specification<Payload> readableInTenant(
      @NotBlank final String tenantId, @NotNull final User user) {
    boolean adminOrBypass = permissionService.holdsInTenant(tenantId, user, User::isAdminOrBypass);
    boolean hasCapability =
        permissionService.holdsInTenant(
            tenantId,
            user,
            caller -> caller.getCapabilities().contains(Capability.ACCESS_PAYLOADS));
    return ((Specification<Payload>)
            (root, query, cb) -> cb.equal(root.get("tenant").get("id"), tenantId))
        .and(
            SpecificationUtils.hasGrantAccess(
                user.getId(), adminOrBypass, hasCapability, Grant.GRANT_TYPE.OBSERVER));
  }

  // -- BUILT-IN PAYLOADS --

  /**
   * Retrieve the existing FileDrop Payload linked to the document id, or create a new one if it
   * doesn't exist
   *
   * @param documentId to filter
   * @param scenario to add to document if file drop is created
   * @return retrieved or created FileDrop
   */
  public FileDrop getFileDropPayloadByDocument(TxCtx ctx, String documentId, Scenario scenario) {
    FileDrop fileDrop =
        payloadRepository
            .findByDocumentId(documentId)
            .map(this::approveIfStillSystemGenerated)
            .orElseGet(() -> this.createFileDropPayload(ctx, documentId));
    Document document = this.documentService.document(documentId);
    document.getScenarios().add(scenario);
    this.documentService.save(document);
    return fileDrop;
  }

  /**
   * A file drop created before system-generated payloads were approved is still pending: approve it
   * as the platform's content, unless a human wrote it since (then the normal rules stand).
   */
  private FileDrop approveIfStillSystemGenerated(FileDrop fileDrop) {
    if (fileDrop.getApprovalStatus() == Payload.PAYLOAD_APPROVAL_STATUS.PENDING
        && fileDrop.getLastModifiedBy() == null) {
      payloadApprovalService.approveAsSystem(fileDrop);
    }
    return fileDrop;
  }

  /**
   * Create a FileDrop Payload with linked provided document id
   *
   * @param documentId to link to FileDrop Payload
   * @return created file drop payload
   */
  public FileDrop createFileDropPayload(TxCtx ctx, String documentId) {
    Document document = this.documentService.document(documentId);
    String writeTenant = writeScopeResolver.tenantForWrite(ctx, null);

    FileDrop fileDrop = new FileDrop();
    fileDrop.setFileDropFile(document);
    fileDrop.setName(String.format("Drop %s file", document.getName()));
    fileDrop.setDescription(
        String.format("Drop of %s file into the specified endpoint", document.getName()));
    fileDrop.setStatus(Payload.PAYLOAD_STATUS.VERIFIED);
    fileDrop.setSource(Payload.PAYLOAD_SOURCE.FILIGRAN);
    fileDrop.setType(FileDrop.FILE_DROP_TYPE);
    fileDrop.setPlatforms(ALL_PLATFORMS);
    fileDrop.setExecutionArch(Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES);
    fileDrop.setExpectations(
        new BaseInjectExpectation.EXPECTATION_TYPE[] {
          BaseInjectExpectation.EXPECTATION_TYPE.PREVENTION,
          BaseInjectExpectation.EXPECTATION_TYPE.DETECTION
        });
    fileDrop.setTenant(new Tenant(writeTenant));

    FileDrop saved = payloadRepository.save(fileDrop);
    // Generated by the platform for a security coverage: system content, approved. A later human
    // edit of what it runs follows the normal rules.
    payloadApprovalService.onWrite(saved, null, PayloadApproval.ORIGIN.SYSTEM);
    synchroniseInjectorContractBasedOnPayload(
        saved,
        List.of(),
        domainService.upserts(
            Set.of(InjectorContractDomainDTO.fromDomain(PresetDomain.getEndpoint())), writeTenant),
        tagService.findOrCreateTagsFromNames(ctx, new HashSet<>(Set.of(OPENCTI_TAG_NAME))));
    return saved;
  }

  /**
   * Upsert for the Dynamic DNS Resolution payload, who run DNS Resolution by domain name given by
   * argument
   *
   * @return the Dynamic DNS Resolution payload
   */
  public DnsResolution getDynamicDnsResolutionPayload(TxCtx ctx) {
    String writeTenant = writeScopeResolver.tenantForWrite(ctx, null);
    String tenantScopedId = dynamicDnsResolutionIdFor(writeTenant);
    return payloadRepository
        .findById(tenantScopedId)
        .map(DnsResolution.class::cast)
        .orElseGet(() -> createDynamicDnsResolutionPayload(ctx, writeTenant, tenantScopedId));
  }

  /**
   * This built-in payload is a per-tenant singleton: the primary key used to be a single hardcoded
   * UUID shared by every tenant, which made a second tenant's creation collide on the row the first
   * tenant already owns (the v2 scope hides that row from the second tenant's read). Deriving the
   * id from the tenant keeps creation idempotent per tenant while giving each tenant its own row.
   *
   * <p>The default tenant keeps the legacy hardcoded id: any platform that ingested DNS-resolution
   * STIX data before this fix already holds a row there, with an injector contract and injects
   * pointing at it, and deriving a different id for the default tenant would make that existing row
   * invisible and grow a duplicate on every upgraded platform.
   */
  private String dynamicDnsResolutionIdFor(String tenantId) {
    if (Tenant.DEFAULT_TENANT_UUID.equals(tenantId)) {
      return DYNAMIC_DNS_RESOLUTION_UUID;
    }
    return UUID.nameUUIDFromBytes(
            (DYNAMIC_DNS_RESOLUTION_UUID + ":" + tenantId)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8))
        .toString();
  }

  /**
   * Create for the Dynamic DNS Resolution payload, who run DNS Resolution by domain name given by
   * argument
   *
   * @return the created Dynamic DNS Resolution payload
   */
  @Lock(type = LockResourceType.PAYLOAD, key = "#tenantId")
  private DnsResolution createDynamicDnsResolutionPayload(
      TxCtx ctx, String tenantId, String tenantScopedId) {
    DnsResolution dynamicDnsResolutionPayload = new DnsResolution();
    dynamicDnsResolutionPayload.setId(tenantScopedId);
    dynamicDnsResolutionPayload.setTenant(new Tenant(tenantId));
    dynamicDnsResolutionPayload.setHostname(DYNAMIC_DNS_RESOLUTION_HOSTNAME_VARIABLE);
    dynamicDnsResolutionPayload.setName("Dynamic DNS Resolution");
    dynamicDnsResolutionPayload.setDescription("Dynamic DNS Resolution by argument");
    dynamicDnsResolutionPayload.setStatus(Payload.PAYLOAD_STATUS.VERIFIED);
    dynamicDnsResolutionPayload.setSource(Payload.PAYLOAD_SOURCE.FILIGRAN);
    dynamicDnsResolutionPayload.setType(DnsResolution.DNS_RESOLUTION_TYPE);
    dynamicDnsResolutionPayload.setPlatforms(ALL_PLATFORMS);
    dynamicDnsResolutionPayload.setExecutionArch(Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES);

    PayloadArgument argument = new PayloadArgument();
    argument.setType(PrimitiveType.Text);
    argument.setKey(DYNAMIC_DNS_RESOLUTION_HOSTNAME_KEY);
    argument.setDefaultValue("filigran.io");
    dynamicDnsResolutionPayload.setArguments(new ArrayList<>(List.of(argument)));

    dynamicDnsResolutionPayload.setExpectations(
        new BaseInjectExpectation.EXPECTATION_TYPE[] {
          BaseInjectExpectation.EXPECTATION_TYPE.PREVENTION,
          BaseInjectExpectation.EXPECTATION_TYPE.DETECTION
        });

    DnsResolution saved = payloadRepository.save(dynamicDnsResolutionPayload);
    // Fixed platform template (the hostname is an argument): built-in content.
    payloadApprovalService.onWrite(saved, null, PayloadApproval.ORIGIN.SYSTEM);
    synchroniseInjectorContractBasedOnPayload(
        saved,
        List.of(),
        domainService.upsertDomainEntities(
            Set.of(
                PresetDomain.getEndpoint(),
                PresetDomain.getNetwork(),
                PresetDomain.getUrlFiltering()),
            tenantId),
        tagService.findOrCreateTagsFromNames(ctx, new HashSet<>(Set.of(OPENCTI_TAG_NAME))));
    return saved;
  }

  /**
   * The contract of the read-only installed-version check of a platform in a tenant, its built-in
   * payload created on first use. Like the Dynamic DNS Resolution payload, it is a per-tenant
   * singleton whose id is derived from the tenant (and the platform), so creating it again finds
   * the row already there instead of adding a second one.
   *
   * @param tenantId the tenant the injects using it are written into
   * @param platform the platform the check runs on
   * @return the contract, empty when the tenant has no injector running payloads
   */
  public Optional<InjectorContract> installedVersionCheckContract(
      String tenantId, Endpoint.PLATFORM_TYPE platform) {
    String payloadId = installedVersionCheckIdFor(tenantId, platform);
    Optional<Payload> existing = payloadRepository.findById(payloadId);
    if (existing.isPresent()
        && existing.get() instanceof Command command
        && !InstalledVersionCheckScripts.isCurrent(
            command.getExecutor(), command.getContent(), platform)) {
      // The check row is created once per tenant and platform: a tenant upgraded from a version
      // with an older script would run it against a specification it cannot read (a single
      // affected version read as a closed range concludes NOT_VULNERABLE). Bring it to the script
      // of this version before any inject uses it.
      command.setExecutor(InstalledVersionCheckScripts.executorFor(platform));
      command.setContent(InstalledVersionCheckScripts.scriptFor(platform));
      Optional<InjectorContract> rebuilt = saveAndRebuildContract(command);
      if (rebuilt.isPresent()) {
        return rebuilt;
      }
    }
    Payload payload =
        existing.orElseGet(() -> createInstalledVersionCheckPayload(tenantId, platform, payloadId));
    return injectorContractRepository
        .findInjectorContractByPayload(payload)
        .or(
            () ->
                Optional.ofNullable(
                    synchroniseInjectorContractBasedOnPayload(
                        payload,
                        List.of(),
                        domainService.upsertDomainEntities(
                            Set.of(PresetDomain.getEndpoint()), tenantId),
                        Set.of())));
  }

  /**
   * The ids of the installed-version check contracts a tenant already holds, without creating any:
   * a security coverage re-sync removes the injects built on them before generating them again.
   */
  public List<String> existingInstalledVersionCheckContractIds(String tenantId) {
    return InstalledProductMatcher.CHECK_PLATFORMS.stream()
        .map(platform -> payloadRepository.findById(installedVersionCheckIdFor(tenantId, platform)))
        .flatMap(Optional::stream)
        .map(injectorContractRepository::findInjectorContractByPayload)
        .flatMap(Optional::stream)
        .map(InjectorContract::getId)
        .toList();
  }

  private String installedVersionCheckIdFor(String tenantId, Endpoint.PLATFORM_TYPE platform) {
    return UUID.nameUUIDFromBytes(
            (INSTALLED_VERSION_CHECK_UUID + ":" + platform.name() + ":" + tenantId)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8))
        .toString();
  }

  private Command createInstalledVersionCheckPayload(
      String tenantId, Endpoint.PLATFORM_TYPE platform, String payloadId) {
    Command command = new Command();
    command.setId(payloadId);
    command.setTenant(new Tenant(tenantId));
    command.setName("Installed version check - " + platform.name());
    command.setDescription(
        "Read-only check: reads the installed version of the products a vulnerability affects and"
            + " compares it with the affected range stored for it. It changes nothing on the"
            + " endpoint and prints VULNERABLE, NOT_VULNERABLE or INCONCLUSIVE per product.");
    command.setStatus(Payload.PAYLOAD_STATUS.VERIFIED);
    command.setSource(Payload.PAYLOAD_SOURCE.FILIGRAN);
    command.setPlatforms(new Endpoint.PLATFORM_TYPE[] {platform});
    command.setExecutionArch(Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES);
    command.setExecutor(InstalledVersionCheckScripts.executorFor(platform));
    command.setContent(InstalledVersionCheckScripts.scriptFor(platform));
    command.setArguments(
        new ArrayList<>(
            List.of(
                textArgument(InstalledVersionCheckScripts.SPEC_KEY),
                textArgument(InstalledVersionCheckScripts.CVE_KEY))));
    // No expectation: the check reports in its output and never claims a host is safe on its own.
    command.setExpectations(new BaseInjectExpectation.EXPECTATION_TYPE[0]);
    Command saved = payloadRepository.save(command);
    // Generated by the platform for a vulnerability check: system content, approved.
    payloadApprovalService.onWrite(saved, null, PayloadApproval.ORIGIN.SYSTEM);
    return saved;
  }

  private static PayloadArgument textArgument(String key) {
    PayloadArgument argument = new PayloadArgument();
    argument.setType(PrimitiveType.Text);
    argument.setKey(key);
    argument.setDefaultValue("");
    return argument;
  }

  // -- DELETE --

  // Transactional so the payload delete and the chaining step sweep commit or roll back together:
  // without it the deleteById commits first and a sweep failure would leave the ghost steps this
  // cleanup exists to prevent. Same pattern as InjectorService.deleteInjector.
  @Transactional(rollbackFor = Exception.class)
  public void delete(String payloadId) {
    Payload payload =
        payloadRepository
            .findById(payloadId)
            .orElseThrow(() -> new ElementNotFoundException("Payload not found: " + payloadId));
    // Payload deletion cascades at the DB level to its injector contract and then to the injects
    // (both FKs are ON DELETE CASCADE): de-index the doomed injects explicitly, no JPA lifecycle
    // event fires for them. Chaining steps referencing that contract have no FK to cascade on
    // (the contract is only a JSON snapshot in step_data), so inventory the doomed contract rows
    // BEFORE the delete and sweep the orphaned step templates explicitly too. The inventory reads
    // the contracts the caller's scope can see, grouped by tenant, and each sweep stays scoped to
    // its own tenant: a payload backs at most one contract per tenant
    // (injector_contract_payload_unique).
    String tenantId = payload.getTenant().getId();
    Map<String, List<String>> cascadeDeletedContractIdsPerTenant =
        injectorContractService.findContractIdsByPayloadIdPerTenant(payloadId);
    List<String> cascadeDeletedInjectIds =
        injectIndexCleanupService.injectIdsByPayloadId(payloadId, tenantId);
    payloadRepository.deleteById(payloadId);
    injectIndexCleanupService.notifyEngineOfDeletedInjects(cascadeDeletedInjectIds);
    cascadeDeletedContractIdsPerTenant.forEach(
        (contractTenantId, contractIds) ->
            chainingStepCleanupService.deleteTemplateStepsByInjectorContractIds(
                contractIds, contractTenantId));
  }
}
