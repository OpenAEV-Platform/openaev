package io.openaev.service;

import static io.openaev.helper.StreamHelper.fromIterable;
import static io.openaev.service.FileService.INJECTORS_IMAGES_BASE_PATH;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.context.TxCtx;
import io.openaev.database.audit.AuditLogContext;
import io.openaev.database.audit.AuditLoggedService;
import io.openaev.database.model.*;
import io.openaev.database.repository.AttackPatternRepository;
import io.openaev.database.repository.ConnectorInstanceConfigurationRepository;
import io.openaev.database.repository.InjectStatusRepository;
import io.openaev.database.repository.InjectorContractRepository;
import io.openaev.database.repository.InjectorRepository;
import io.openaev.healthcheck.enums.ExternalServiceDependency;
import io.openaev.injector_contract.Contract;
import io.openaev.injector_contract.Contractor;
import io.openaev.rest.catalog_connector.dto.ConnectorIds;
import io.openaev.rest.domain.DomainService;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.inject.service.InjectIndexCleanupService;
import io.openaev.rest.inject.service.InjectStatusService;
import io.openaev.rest.injector.form.InjectorCreateInput;
import io.openaev.rest.injector.form.InjectorOutput;
import io.openaev.rest.injector.response.InjectorRegistration;
import io.openaev.rest.injector_contract.InjectorContractService;
import io.openaev.rest.injector_contract.form.InjectorContractInput;
import io.openaev.service.catalog_connectors.CatalogConnectorService;
import io.openaev.service.chaining.ChainingStepCleanupService;
import io.openaev.service.connector_instances.ConnectorInstanceService;
import io.openaev.service.connectors.AbstractConnectorService;
import io.openaev.service.connectors.PlatformConnectors;
import io.openaev.service.exception.ConnectorStatusException;
import io.openaev.service.exception.InjectorRegistrationException;
import io.openaev.service.organization.OrganizationService;
import io.openaev.utils.mapper.CatalogConnectorMapper;
import io.openaev.utils.mapper.InjectorMapper;
import jakarta.annotation.Resource;
import jakarta.persistence.EntityManager;
import jakarta.validation.constraints.NotBlank;
import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

@Slf4j
@Service("coreInjectorService")
// TODO needs to be merged with integrations/InjectorService
public class InjectorService extends AbstractConnectorService<Injector, InjectorOutput>
    implements AuditLoggedService {

  @Resource protected ObjectMapper mapper;

  // Built-in injectors (Email, Manual, HTTP query, ...) are shipped by the
  // platform, so their contracts are authored by Filigran.
  private static final String BUILTIN_INJECTOR_AUTHOR = "Filigran";

  // Even unchanged, contracts get a full sync this often: late techniques, edits in the platform.
  private static final Duration CONTRACTS_FULL_SYNC_INTERVAL = Duration.ofMinutes(15);
  // Spread per injector, so injectors synced together at a restart drift apart.
  private static final Duration CONTRACTS_FULL_SYNC_SPREAD = Duration.ofMinutes(5);

  private final InjectorRepository injectorRepository;
  private final InjectorContractRepository injectorContractRepository;
  private final AttackPatternRepository attackPatternRepository;

  private final FileService fileService;
  private final InjectorContractService injectorContractService;
  private final DomainService domainService;
  private final OrganizationService organizationService;

  private final InjectorMapper injectorMapper;

  private final RabbitmqService rabbitmqService;

  private final EntityManager entityManager;

  private final InjectIndexCleanupService injectIndexCleanupService;

  private final ChainingStepCleanupService chainingStepCleanupService;

  private final InjectStatusRepository injectStatusRepository;

  private final InjectStatusService injectStatusService;

  @Autowired
  public InjectorService(
      InjectorRepository injectorRepository,
      InjectorContractRepository injectorContractRepository,
      AttackPatternRepository attackPatternRepository,
      ConnectorInstanceConfigurationRepository connectorInstanceConfigurationRepository,
      FileService fileService,
      ConnectorInstanceService connectorInstanceService,
      CatalogConnectorService catalogConnectorService,
      @Lazy InjectorContractService injectorContractService,
      DomainService domainService,
      OrganizationService organizationService,
      InjectorMapper injectorMapper,
      CatalogConnectorMapper catalogConnectorMapper,
      RabbitmqService rabbitmqService,
      EntityManager entityManager,
      InjectIndexCleanupService injectIndexCleanupService,
      ChainingStepCleanupService chainingStepCleanupService,
      InjectStatusRepository injectStatusRepository,
      @Lazy InjectStatusService injectStatusService) {
    super(
        ConnectorType.INJECTOR,
        connectorInstanceConfigurationRepository,
        catalogConnectorService,
        connectorInstanceService,
        catalogConnectorMapper);
    this.injectorRepository = injectorRepository;
    this.injectorContractRepository = injectorContractRepository;
    this.attackPatternRepository = attackPatternRepository;
    this.fileService = fileService;
    this.injectorContractService = injectorContractService;
    this.domainService = domainService;
    this.organizationService = organizationService;
    this.injectorMapper = injectorMapper;
    this.rabbitmqService = rabbitmqService;
    this.entityManager = entityManager;
    this.injectIndexCleanupService = injectIndexCleanupService;
    this.chainingStepCleanupService = chainingStepCleanupService;
    this.injectStatusRepository = injectStatusRepository;
    this.injectStatusService = injectStatusService;
  }

  @Override
  public List<Injector> getAllConnectors() {
    return fromIterable(injectorRepository.findAll());
  }

  @Override
  protected Injector getConnectorById(String injectorId) {
    return injectorRepository.findByInjectorId(injectorId).orElse(null);
  }

  @Override
  protected InjectorOutput mapToOutput(
      Injector injector,
      String displayName,
      CatalogConnector catalogConnector,
      ConnectorInstance instance,
      boolean existingInjector) {
    return injectorMapper.toInjectorOutput(
        injector, displayName, catalogConnector, instance, existingInjector);
  }

  @Override
  protected Injector createNewConnector() {
    return new Injector();
  }

  /**
   * Deletes an injector together with the contracts it would leave behind.
   *
   * <p>The join rows cascade with the injector at database level, so deleting the row alone strands
   * its contracts with no injector at all: no type in the arsenal, nothing able to run them, and
   * invisible to the maintenance loop of the injector that owned them. Contracts still linked to
   * another injector are kept - built-in contracts are shared across injectors of the same type.
   *
   * <p>Contract deletion cascades to injects at database level with no JPA lifecycle event, so the
   * doomed injects are collected first and de-indexed explicitly afterwards.
   */
  @Transactional(rollbackFor = Exception.class)
  public void deleteInjector(@NotBlank final String injectorId) throws ConnectorStatusException {
    Injector injector =
        injectorRepository.findByInjectorId(injectorId).orElseThrow(ElementNotFoundException::new);
    String tenantId = injector.getTenantId();
    if (PlatformConnectors.isPlatformInjector(injector.getType())) {
      throw new BadRequestException(
          "The implant injector is required by the platform and cannot be deleted");
    }
    // A started injector can never be deleted (OpenCTI parity): stop it first.
    if (injector.isExternal()) {
      throwIfConnectorRunning(injector, injector.getUpdatedAt());
    }
    List<String> orphanedContractIds =
        injectorContractRepository.findByInjectorsContaining(injector).stream()
            .filter(
                contract ->
                    contract.getInjectors().stream()
                        .allMatch(linked -> injectorId.equals(linked.getId())))
            .map(InjectorContract::getId)
            .toList();
    List<String> cascadeDeletedInjectIds =
        injectIndexCleanupService.injectIdsByContractIds(orphanedContractIds, tenantId);
    injectorContractRepository.deleteAllByIdAndTenantId(
        orphanedContractIds.toArray(new String[0]), tenantId);
    // Tear the deployment down with the injector, and only delete the row ourselves when the
    // injector was not deployed through the Integration Manager.
    if (!deleteOwningConnectorInstance(injectorId)) {
      deleteInjectorAndQueue(injectorId);
    }
    injectIndexCleanupService.notifyEngineOfDeletedInjects(cascadeDeletedInjectIds);
    // Chaining steps reference contracts only through a JSON snapshot in step_data (no FK to
    // cascade on): sweep the orphaned step templates of this tenant explicitly, mirroring the
    // inject de-index above.
    chainingStepCleanupService.deleteTemplateStepsByInjectorContractIds(
        orphanedContractIds, tenantId);
  }

  /**
   * Deletes the injector row, then its queue once the deletion commits, so injects left in it never
   * run later.
   */
  public void deleteInjectorAndQueue(@NotBlank final String injectorId) {
    injectorRepository.deleteByInjectorId(injectorId);
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCommit() {
              rabbitmqService.deleteInjectorQueueIfUnused(injectorId);
            }
          });
    } else {
      rabbitmqService.deleteInjectorQueueIfUnused(injectorId);
    }
  }

  public Injector injector(String id) {
    return injectorRepository
        .findByInjectorId(id)
        .orElseThrow(() -> new ElementNotFoundException("Injector not found with id: " + id));
  }

  public List<Injector> findAll() {
    return StreamSupport.stream(injectorRepository.findAll().spliterator(), false)
        .collect(Collectors.toList());
  }

  public List<Injector> findAllByIds(List<String> ids) {
    return injectorRepository.findAllByInjectorIdIn(ids);
  }

  public InjectorOutput injectorOutput(String id) {
    return getConnectorOutput(id);
  }

  /**
   * Retrieve all injectors.
   *
   * @param ctx the request scope
   * @param isIncludeNext Include pending injectors.
   * @return List of injector output
   */
  public Iterable<InjectorOutput> injectorsOutput(TxCtx ctx, boolean isIncludeNext) {
    return getConnectorsOutput(ctx, isIncludeNext);
  }

  /**
   * Checks whether at least one injector of the given type exists in the given tenant. Multiple
   * injector instances of the same type are supported since V4_77 (Connector Manager).
   */
  public boolean injectorTypeExists(
      @NotBlank final String injectorType, @NotBlank final String tenantId) {
    return injectorRepository.existsByTypeAndTenantId(injectorType, tenantId);
  }

  /**
   * Retrieves IDs of resources associated with an injector.
   *
   * @param injectorId injector identifier.
   * @param tenantId the requesting tenant, resolved by the caller from the request's single-tenant
   *     scope
   * @return connector instance ID and catalog connector ID if available, null values if not found
   */
  public ConnectorIds getInjectorRelationsId(String injectorId, String tenantId) {
    return getConnectorRelationsId(injectorId, tenantId);
  }

  // Runs in the caller's transaction, which writes the injector when the sync is skipped.
  public InjectorRegistration registerExternalInjector(
      InjectorCreateInput input, Optional<MultipartFile> file, String tenantId) {
    try {
      // Upload icon
      if (file.isPresent() && "image/png".equals(file.get().getContentType())) {
        fileService.uploadFile(
            tenantId,
            FileService.INJECTORS_IMAGES_BASE_PATH + input.getType() + ".png",
            file.get());
      }
      String queueName = this.rabbitmqService.registerQueue(input.getId());
      if (input.getContracts() == null) {
        input.setContracts(new ArrayList<>());
      }
      // Contracts declared by an external injector are attributed to a publisher
      // organization: the source-declared author when provided, otherwise the
      // injector's own name (so a connector's content is never left authorless
      // nor mis-attributed to a generic default).
      String author = contractAuthorName(input);
      String fingerprint = InjectorRegistrationFingerprint.compute(mapper, input, author);
      // We need to support upsert for registration
      Injector injector =
          injectorRepository.findByIdAndTenantId(input.getId(), tenantId).orElse(null);
      if (injector != null) {
        failInjectsLostByRestart(injector, input.getStartedAt());
      }
      if (injector == null) {
        createExternalInjector(
            input, resolveInjectorAuthor(author, tenantId), fingerprint, tenantId);
      } else if (isContractSyncUpToDate(injector, fingerprint)) {
        refreshExternalInjector(injector, input);
      } else {
        // The audit state does not see the contracts: keep the event when they changed.
        boolean contractsChanged =
            injector.getContractsHash() != null && !fingerprint.equals(injector.getContractsHash());
        Map<String, Object> before = injector.significantState(mapper);
        injector.setCommit(input.getCommit());
        updateExistingExternalInjector(
            injector,
            input.getType(),
            input.getName(),
            input.getContracts(),
            input.getCustomContracts(),
            input.getCategory(),
            input.getExecutorCommands(),
            input.getExecutorClearCommands(),
            input.getPayloads(),
            resolveInjectorAuthor(author, tenantId));
        markContractsSynced(injector, fingerprint);
        if (!contractsChanged) {
          suppressAuditIfUnchanged(before, injector.significantState(mapper));
        }
      }
      return new InjectorRegistration(rabbitmqService.getConnectionInfo(), queueName);
    } catch (Exception e) {
      throw new RuntimeException(e);
    }
  }

  private void createExternalInjector(
      InjectorCreateInput input,
      Organization authorOrganization,
      String fingerprint,
      String tenantId) {
    Injector newInjector = new Injector();
    newInjector.setId(input.getId());
    newInjector.setExternal(true);
    newInjector.setName(input.getName());
    newInjector.setType(input.getType());
    newInjector.setCategory(input.getCategory());
    newInjector.setCustomContracts(input.getCustomContracts());
    newInjector.setExecutorCommands(input.getExecutorCommands());
    newInjector.setExecutorClearCommands(input.getExecutorClearCommands());
    newInjector.setPayloads(input.getPayloads());
    newInjector.setCommit(input.getCommit());
    newInjector.setStartedAt(input.getStartedAt());
    newInjector.setTenantId(tenantId);
    markContractsSynced(newInjector, fingerprint);
    Injector savedInjector = injectorRepository.save(newInjector);
    // Save the contracts
    List<InjectorContract> injectorContracts =
        input.getContracts().stream()
            .map(in -> injectorContractService.convertInjectorFromInput(in, savedInjector))
            .peek(contract -> applyContractAuthor(contract, authorOrganization))
            .toList();
    injectorContracts = fromIterable(injectorContractRepository.saveAll(injectorContracts));
    // Link managed instances returned by saveAll() via the join entity. Contracts imported by
    // the starter pack before this registration are merged by id and adopted here.
    injectorContracts.forEach(savedInjector::linkContract);
    injectorRepository.save(savedInjector);
  }

  /**
   * An external injector acknowledges an inject (status PENDING) and executes it in its own
   * process. When that process dies, the inject is never completed and would only end as a TIMEOUT
   * once the execution threshold passes. Every registration and ping carries the process start
   * time: a start later than the one stored means a new process, so the injects the previous one
   * acknowledged before that start are failed now, with a trace naming the restart. The new process
   * registers before it listens to its queue, so it holds no inject of its own yet.
   */
  private void failInjectsLostByRestart(Injector injector, Instant startedAt) {
    if (startedAt == null) {
      return;
    }
    Instant previousStart = injector.getStartedAt();
    if (previousStart != null && !startedAt.isAfter(previousStart)) {
      return;
    }
    injector.setStartedAt(startedAt);
    if (previousStart == null) {
      // First start time seen: nothing to compare with, the injects in flight may be its own.
      return;
    }
    List<InjectStatus> lost =
        injectStatusRepository.findPendingByInjectorSentBefore(
            injector.getId(), injector.getTenantId(), startedAt);
    for (InjectStatus status : lost) {
      Inject inject = status.getInject();
      injectStatusService.failInjectStatus(inject, injectorRestartMessage(injector, startedAt));
      log.warn(
          "Inject {} failed: injector {} restarted at {} while executing it",
          inject.getId(),
          injector.getId(),
          startedAt);
    }
  }

  static String injectorRestartMessage(Injector injector, Instant startedAt) {
    return "The injector "
        + injector.getName()
        + " restarted at "
        + startedAt
        + " while executing this inject: the execution was lost. Relaunch the inject.";
  }

  private static boolean isContractSyncUpToDate(Injector injector, String fingerprint) {
    return fingerprint.equals(injector.getContractsHash())
        && injector.getContractsSyncedAt() != null
        && injector
            .getContractsSyncedAt()
            .isAfter(Instant.now().minus(fullSyncInterval(injector.getId())));
  }

  public static Duration fullSyncInterval(String injectorId) {
    long spreadSeconds = CONTRACTS_FULL_SYNC_SPREAD.toSeconds();
    return CONTRACTS_FULL_SYNC_INTERVAL.plusSeconds(
        Math.floorMod(injectorId.hashCode(), spreadSeconds));
  }

  // No significantState nor save here: both load every contract link.
  private void refreshExternalInjector(Injector injector, InjectorCreateInput input) {
    Map<String, Object> before = injectorFields(injector);
    applyExternalInjectorFields(
        injector,
        input.getType(),
        input.getName(),
        input.getCustomContracts(),
        input.getCategory(),
        input.getExecutorCommands(),
        input.getExecutorClearCommands(),
        input.getPayloads());
    injector.setCommit(input.getCommit());
    if (before.equals(injectorFields(injector))) {
      AuditLogContext.setEnabled(false);
    }
  }

  // Audited fields a registration never writes (checked by InjectorServiceAuditFieldsTest).
  static final Set<String> NOT_WRITTEN_BY_REGISTRATION =
      Set.of("injector_id", "injector_dependencies", "listened");

  // Keyed as in significantState, which would load every contract link.
  static Map<String, Object> injectorFields(Injector injector) {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("injector_name", injector.getName());
    fields.put("injector_type", injector.getType());
    fields.put("injector_category", injector.getCategory());
    fields.put("injector_external", injector.isExternal());
    fields.put("injector_custom_contracts", injector.isCustomContracts());
    fields.put("injector_executor_commands", injector.getExecutorCommands());
    fields.put("injector_executor_clear_commands", injector.getExecutorClearCommands());
    fields.put("injector_payloads", injector.isPayloads());
    fields.put("injector_commit", injector.getCommit());
    return fields;
  }

  private static void markContractsSynced(Injector injector, String fingerprint) {
    injector.setContractsHash(fingerprint);
    injector.setContractsSyncedAt(Instant.now());
  }

  private static void applyExternalInjectorFields(
      Injector injector,
      String type,
      String name,
      Boolean customContracts,
      String category,
      Map<String, String> executorCommands,
      Map<String, String> executorClearCommands,
      Boolean payloads) {
    injector.setUpdatedAt(Instant.now());
    injector.setType(type);
    injector.setName(name);
    injector.setExternal(true);
    injector.setCustomContracts(customContracts);
    injector.setCategory(category);
    injector.setExecutorCommands(executorCommands);
    injector.setExecutorClearCommands(executorClearCommands);
    injector.setPayloads(payloads);
  }

  public Injector updateExistingExternalInjector(
      Injector injector,
      String type,
      String name,
      List<InjectorContractInput> contracts,
      Boolean customContracts,
      String category,
      Map<String, String> executorCommands,
      Map<String, String> executorClearCommands,
      Boolean payloads,
      Organization authorOrganization) {
    applyExternalInjectorFields(
        injector,
        type,
        name,
        customContracts,
        category,
        executorCommands,
        executorClearCommands,
        payloads);
    injector.setContractsHash(null);
    List<String> existing = new ArrayList<>();
    List<String> toDeletes = new ArrayList<>();
    injector
        .getContracts()
        .forEach(
            contract -> {
              Optional<InjectorContractInput> current =
                  contracts.stream().filter(c -> c.getId().equals(contract.getId())).findFirst();
              if (current.isPresent()) {
                existing.add(contract.getId());
                // Re-attribute on every registration so a corrected/late author
                // declaration heals existing rows (and overwrites the historical
                // Filigran mis-attribution).
                applyContractAuthor(contract, authorOrganization);
                contract.setManual(current.get().isManual());
                contract.setLabels(current.get().getLabels());
                contract.setContent(current.get().getContent());
                contract.setAtomicTesting(current.get().isAtomicTesting());
                contract.setPlatforms(current.get().getPlatforms());
                if (!current.get().getAttackPatternsExternalIds().isEmpty()) {
                  List<AttackPattern> attackPatterns =
                      fromIterable(
                          attackPatternRepository.findAllByExternalIdInIgnoreCaseAndTenantId(
                              current.get().getAttackPatternsExternalIds(),
                              injector.getTenantId()));
                  contract.setAttackPatterns(attackPatterns);
                } else {
                  contract.setAttackPatterns(new ArrayList<>());
                }

                if (!payloads) {
                  Set<Domain> currentDomains =
                      this.domainService.upsertDomainEntities(
                          contract.getDomains(), injector.getTenantId());
                  Set<Domain> domainsToAdd =
                      this.domainService.upserts(
                          current.get().getDomains(), injector.getTenantId());
                  contract.setDomains(
                      this.domainService.mergeDomains(
                          currentDomains, domainsToAdd, new Tenant(injector.getTenantId())));
                }
              } else if (!contract.getCustom()) {
                toDeletes.add(contract.getId());
              }
            });
    List<InjectorContract> toCreates =
        contracts.stream()
            .filter(c -> !existing.contains(c.getId()))
            .map(in -> injectorContractService.convertInjectorFromInput(in, injector))
            .peek(contract -> applyContractAuthor(contract, authorOrganization))
            .toList();
    // Before the native delete, which also removes the links (ON DELETE CASCADE).
    injector.getContracts().stream()
        .filter(c -> toDeletes.contains(c.getId()))
        .toList()
        .forEach(injector::unlinkContract);
    if (!toDeletes.isEmpty()) {
      // Other injectors linked to these contracts lose them too: their next registration syncs.
      injectorRepository.clearContractsHashOfOtherInjectors(
          injector.getId(), injector.getTenantId(), toDeletes);
    }
    // Contract deletion cascades to injects at the DB level (ON DELETE CASCADE): de-index the
    // doomed injects explicitly, no JPA lifecycle event fires for them.
    List<String> cascadeDeletedInjectIds =
        injectIndexCleanupService.injectIdsByContractIds(toDeletes, injector.getTenantId());
    injectorContractRepository.deleteAllByIdAndTenantId(
        toDeletes.toArray(new String[0]), injector.getTenantId());
    injectIndexCleanupService.notifyEngineOfDeletedInjects(cascadeDeletedInjectIds);
    // Contracts retired from the external catalog also leave chaining step templates behind (the
    // step -> contract link is only a JSON snapshot in step_data): sweep them for this tenant.
    chainingStepCleanupService.deleteTemplateStepsByInjectorContractIds(
        toDeletes, injector.getTenantId());
    toCreates = fromIterable(injectorContractRepository.saveAll(toCreates));
    // Link managed instances returned by saveAll() via the join entity
    toCreates.forEach(injector::linkContract);
    return injectorRepository.save(injector);
  }

  /**
   * Resolves the publisher organization for an injector's contracts: the source-declared author
   * when present, otherwise the injector name (never a generic default).
   */
  private Organization resolveInjectorAuthor(String author, String tenantId) {
    return organizationService.findOrCreateByName(author, tenantId);
  }

  private static String contractAuthorName(InjectorCreateInput input) {
    String declaredAuthor = input.getAuthor();
    return declaredAuthor != null && !declaredAuthor.isBlank() ? declaredAuthor : input.getName();
  }

  /**
   * Stamps a contract with its publisher organization. Payload-based contracts resolve their author
   * from the payload, so only payload-less contracts (the norm for external injectors) are stamped.
   */
  private void applyContractAuthor(InjectorContract contract, Organization authorOrganization) {
    if (authorOrganization != null && contract.getPayload() == null) {
      contract.setAuthorOrganization(authorOrganization);
    }
  }

  // -- BUILT - IN --

  /**
   * Registers or updates an injector and its contracts.
   *
   * <p>This method handles the complete lifecycle of injector registration:
   *
   * <ul>
   *   <li>Uploads injector icons
   *   <li>Creates new injectors or updates existing ones
   *   <li>Synchronizes contracts (create/update/delete)
   * </ul>
   *
   * @param id unique identifier for the injector
   * @param name display name for the injector
   * @param contractor the contractor providing the injector definition
   * @param isCustomizable whether custom contracts can be created
   * @param category the category this injector belongs to
   * @param executorCommands commands for execution
   * @param executorClearCommands commands for cleanup
   * @param isPayloads whether this injector uses payloads
   * @param dependencies external service dependencies
   * @throws InjectorRegistrationException if registration fails due to conflicts or errors
   */
  @Transactional(rollbackFor = Exception.class)
  public void registerBuiltinInjector(
      String tenantId,
      String id,
      String name,
      Contractor contractor,
      Boolean isCustomizable,
      String category,
      Map<String, String> executorCommands,
      Map<String, String> executorClearCommands,
      Boolean isPayloads,
      List<ExternalServiceDependency> dependencies)
      throws InjectorRegistrationException {

    // Upload icon if available
    uploadInjectorIcon(tenantId, contractor);

    // Get contracts from contractor
    List<Contract> staticContracts;
    try {
      staticContracts = contractor.contracts();
    } catch (Exception e) {
      throw new InjectorRegistrationException(
          "Failed to retrieve contracts from contractor: " + contractor.getType(), e);
    }

    // Find existing injector or create new
    Injector existingInjector = injectorRepository.findByIdAndTenantId(id, tenantId).orElse(null);

    if (existingInjector != null) {
      updateExistingBuiltinInjector(
          existingInjector,
          tenantId,
          name,
          contractor,
          isCustomizable,
          category,
          executorCommands,
          executorClearCommands,
          isPayloads,
          staticContracts);
    } else {
      createNewBuiltinInjector(
          tenantId,
          id,
          name,
          contractor,
          isCustomizable,
          category,
          executorCommands,
          executorClearCommands,
          isPayloads,
          dependencies,
          staticContracts);
    }

    // A payload injector (e.g. the OpenAEV implant) has no static contracts to merge by id: its
    // contracts are payload-driven and created on the fly. Starter-pack imports on a fresh platform
    // run before this injector exists, so their payload contracts are persisted with a payload but
    // no injector link. Adopt those orphans here so they stop showing a question mark / "no payload
    // attached" and become executable.
    if (Boolean.TRUE.equals(isPayloads)) {
      adoptOrphanPayloadContracts(id, tenantId);
    }

    log.info("Successfully registered injector '{}' (type: {})", name, contractor.getType());
  }

  /**
   * Links payload-bearing contracts that are not attached to any injector to this payload injector.
   * Idempotent: contracts already linked to an injector are skipped by the query, and the link
   * insert is {@code ON CONFLICT DO NOTHING}.
   */
  private void adoptOrphanPayloadContracts(String injectorId, String tenantId) {
    List<String> orphanContractIds =
        injectorContractRepository.findContractIdsWithPayloadAndNoInjector(tenantId);
    if (orphanContractIds.isEmpty()) {
      return;
    }
    for (String contractId : orphanContractIds) {
      injectorRepository.linkContract(injectorId, contractId, tenantId);
    }
    log.info(
        "Adopted {} orphan payload contract(s) into injector '{}'",
        orphanContractIds.size(),
        injectorId);
  }

  private void uploadInjectorIcon(String tenantId, Contractor contractor) {
    if (contractor.getIcon() != null) {
      try {
        InputStream iconData = contractor.getIcon().getData();
        fileService.uploadStream(
            tenantId, INJECTORS_IMAGES_BASE_PATH, contractor.getType() + ".png", iconData);
      } catch (Exception e) {
        log.warn(
            "Failed to upload icon for injector '{}': {}", contractor.getType(), e.getMessage());
      }
    }
  }

  private void updateExistingBuiltinInjector(
      Injector injector,
      String tenantId,
      String name,
      Contractor contractor,
      Boolean isCustomizable,
      String category,
      Map<String, String> executorCommands,
      Map<String, String> executorClearCommands,
      Boolean isPayloads,
      List<Contract> staticContracts) {

    injector.setName(name);
    injector.setType(contractor.getType());
    injector.setCategory(category);
    injector.setExternal(false);
    injector.setCustomContracts(Boolean.TRUE.equals(isCustomizable));
    injector.setPayloads(Boolean.TRUE.equals(isPayloads));
    // Refresh executor commands so existing deployments pick up new per-executor launch strategies
    // (e.g. the MDE detached scheduled task) instead of keeping the first-registration values.
    injector.setExecutorCommands(executorCommands);
    injector.setExecutorClearCommands(executorClearCommands);
    injectorRepository.save(injector);

    // Filter to this tenant's contracts — belt-and-suspenders check since the @JoinTable
    // and tenant filter should already scope the collection correctly.
    List<InjectorContract> tenantContracts =
        injector.getContracts().stream()
            .filter(c -> tenantId.equals(c.getCompositeId().getTenantId()))
            .toList();

    // Synchronize contracts
    List<String> existingIds = new ArrayList<>();
    List<InjectorContract> toUpdate = new ArrayList<>();
    List<String> toDelete = new ArrayList<>();

    for (InjectorContract contractDB : tenantContracts) {
      Optional<Contract> matchingContract =
          staticContracts.stream()
              .filter(contract -> contract.getId().equals(contractDB.getId()))
              .findFirst();

      if (matchingContract.isPresent()) {
        this.injectorContractService.updateBuiltInInjectorContract(
            contractDB, matchingContract.get(), isPayloads, injector);
        existingIds.add(contractDB.getId());
        toUpdate.add(contractDB);
      } else if (shouldDeleteContract(contractDB, injector, staticContracts)) {
        toDelete.add(contractDB.getId());
      }
    }

    // Create new contracts
    Organization builtinAuthor =
        organizationService.findOrCreateByName(BUILTIN_INJECTOR_AUTHOR, tenantId);
    List<InjectorContract> toCreate =
        staticContracts.stream()
            .filter(c -> !existingIds.contains(c.getId()))
            .map(
                contract ->
                    this.injectorContractService.createBuiltinInjectorContract(
                        contract, injector, isPayloads))
            .peek(contract -> applyContractAuthor(contract, builtinAuthor))
            .toList();
    // Re-affirm authorship on refreshed built-in contracts too, so any historical
    // gap is healed on the next startup registration.
    toUpdate.forEach(contract -> applyContractAuthor(contract, builtinAuthor));

    // Persist changes. Contract deletion cascades to injects at the DB level (ON DELETE
    // CASCADE): de-index the doomed injects explicitly, no JPA lifecycle event fires for them.
    List<String> cascadeDeletedInjectIds =
        injectIndexCleanupService.injectIdsByContractIds(toDelete, injector.getTenantId());
    injectorContractRepository.deleteAllByIdAndTenantId(
        toDelete.toArray(new String[0]), injector.getTenantId());
    injectIndexCleanupService.notifyEngineOfDeletedInjects(cascadeDeletedInjectIds);
    // Built-in contracts retired from the static catalog also leave chaining step templates
    // behind (the step -> contract link is only a JSON snapshot in step_data): sweep them for
    // this tenant.
    chainingStepCleanupService.deleteTemplateStepsByInjectorContractIds(
        toDelete, injector.getTenantId());
    toCreate = fromIterable(injectorContractRepository.saveAll(toCreate));

    // Link new contracts to the injector via idempotent native INSERT (ON CONFLICT DO NOTHING).
    // Cannot use injectorRepository.save(injector) to sync the join table: it would issue
    // UPDATE injectors SET ... WHERE injector_id = ? (no tenant_id) hitting all tenants.
    for (InjectorContract contract : toCreate) {
      injectorRepository.linkContract(injector.getId(), contract.getId(), tenantId);
    }
  }

  /**
   * Decides whether a DB contract that is missing from the contractor's static catalog should be
   * removed during builtin re-registration.
   *
   * <p>Payload injectors keep contracts still linked to a payload. Injectors that expose no static
   * contracts (dynamic synthesis only, e.g. phishing landing pages) also keep theirs: the owning
   * service creates/deletes those contracts. Without this guard, every restart wiped phishing
   * arsenal actions because {@code PhishingContract.contracts()} is empty.
   */
  private boolean shouldDeleteContract(
      InjectorContract contractDB, Injector injector, List<Contract> staticContracts) {
    if (Boolean.TRUE.equals(contractDB.getCustom())) {
      return false;
    }
    if (injector.isPayloads()) {
      return contractDB.getPayload() == null;
    }
    // Dynamic-only injectors: leave synthesized contracts alone.
    if (staticContracts == null || staticContracts.isEmpty()) {
      return false;
    }
    return true;
  }

  private Injector createNewBuiltinInjector(
      String tenantId,
      String id,
      String name,
      Contractor contractor,
      Boolean isCustomizable,
      String category,
      Map<String, String> executorCommands,
      Map<String, String> executorClearCommands,
      Boolean isPayloads,
      List<ExternalServiceDependency> dependencies,
      List<Contract> staticContracts) {

    Injector newInjector = new Injector();
    newInjector.setId(id);
    applyBuiltinInjectorProperties(
        newInjector,
        name,
        isCustomizable,
        contractor,
        category,
        executorCommands,
        executorClearCommands,
        isPayloads,
        dependencies);

    newInjector.setTenantId(tenantId);
    Injector savedInjector = injectorRepository.save(newInjector);

    Organization builtinAuthor =
        organizationService.findOrCreateByName(BUILTIN_INJECTOR_AUTHOR, tenantId);
    List<InjectorContract> injectorContracts =
        staticContracts.stream()
            .map(
                contract ->
                    this.injectorContractService.createBuiltinInjectorContract(
                        contract, savedInjector, isPayloads))
            .peek(contract -> applyContractAuthor(contract, builtinAuthor))
            .toList();
    injectorContracts = fromIterable(injectorContractRepository.saveAll(injectorContracts));
    // Link managed contracts via the join entity so Hibernate populates the join table.
    // We MUST use the instances returned by saveAll() — the originals are detached after merge().
    injectorContracts.forEach(savedInjector::linkContract);
    // Flush now so that all inserts are visible before any subsequent query triggers auto-flush,
    // which would otherwise fail with TransientObjectException.
    entityManager.flush();
    return savedInjector;
  }

  private void applyBuiltinInjectorProperties(
      Injector injector,
      String name,
      Boolean isCustomizable,
      Contractor contractor,
      String category,
      Map<String, String> executorCommands,
      Map<String, String> executorClearCommands,
      Boolean isPayloads,
      List<ExternalServiceDependency> dependencies) {
    injector.setExternal(false);
    injector.setName(name);
    injector.setCustomContracts(isCustomizable);
    injector.setType(contractor.getType());
    injector.setCategory(category);
    injector.setExecutorCommands(executorCommands);
    injector.setExecutorClearCommands(executorClearCommands);
    injector.setPayloads(isPayloads);
    injector.setUpdatedAt(Instant.now());
    injector.setDependencies(dependencies.toArray(new ExternalServiceDependency[0]));
  }
}
