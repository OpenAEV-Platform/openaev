package io.openaev.executors;

import static io.openaev.helper.StreamHelper.fromIterable;
import static io.openaev.service.FileService.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.config.cache.LicenseCacheManager;
import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.database.model.Executor;
import io.openaev.database.repository.ConnectorInstanceConfigurationRepository;
import io.openaev.database.repository.ExecutionTraceRepository;
import io.openaev.database.repository.ExecutorRepository;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.rest.catalog_connector.dto.ConnectorIds;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.executor.form.ExecutorOutput;
import io.openaev.rest.inject.form.InjectExecutionAction;
import io.openaev.rest.inject.form.InjectExecutionInput;
import io.openaev.rest.inject.service.InjectExecutionCallbackService;
import io.openaev.service.EndpointService;
import io.openaev.service.FileService;
import io.openaev.service.catalog_connectors.CatalogConnectorService;
import io.openaev.service.connector_instances.ConnectorInstanceService;
import io.openaev.service.connectors.AbstractConnectorService;
import io.openaev.service.exception.ConnectorStatusException;
import io.openaev.service.settings.InjectExecutionThresholdService;
import io.openaev.utils.mapper.CatalogConnectorMapper;
import io.openaev.utils.mapper.ExecutorMapper;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
public class ExecutorService extends AbstractConnectorService<Executor, ExecutorOutput> {

  public static final String EXT_PNG = ".png";
  // The last send leaves before the inject times out, so its payload has time to run.
  private static final Duration SEND_MARGIN = Duration.ofMinutes(1);
  @Resource protected ObjectMapper mapper;

  private final ExecutorRepository executorRepository;
  private final ExecutionTraceRepository executionTraceRepository;

  private final FileService fileService;

  private final ExecutorMapper executorMapper;

  private final EndpointService endpointService;

  // Lazy: the callback service needs the executors, which need this service.
  private final ObjectProvider<InjectExecutionCallbackService> injectExecutionCallbackService;

  private final InjectExecutionThresholdService injectExecutionThresholdService;

  private final EnterpriseEditionService enterpriseEditionService;

  private final LicenseCacheManager licenseCacheManager;

  @Autowired
  public ExecutorService(
      ExecutorRepository executorRepository,
      ConnectorInstanceConfigurationRepository connectorInstanceConfigurationRepository,
      ExecutionTraceRepository executionTraceRepository,
      FileService fileService,
      CatalogConnectorService catalogConnectorService,
      ConnectorInstanceService connectorInstanceService,
      ExecutorMapper executorMapper,
      CatalogConnectorMapper catalogConnectorMapper,
      EndpointService endpointService,
      ObjectProvider<InjectExecutionCallbackService> injectExecutionCallbackService,
      InjectExecutionThresholdService injectExecutionThresholdService,
      EnterpriseEditionService enterpriseEditionService,
      LicenseCacheManager licenseCacheManager) {
    super(
        ConnectorType.EXECUTOR,
        connectorInstanceConfigurationRepository,
        catalogConnectorService,
        connectorInstanceService,
        catalogConnectorMapper);
    this.fileService = fileService;
    this.executorRepository = executorRepository;
    this.executionTraceRepository = executionTraceRepository;
    this.executorMapper = executorMapper;
    this.endpointService = endpointService;
    this.injectExecutionCallbackService = injectExecutionCallbackService;
    this.injectExecutionThresholdService = injectExecutionThresholdService;
    this.enterpriseEditionService = enterpriseEditionService;
    this.licenseCacheManager = licenseCacheManager;
  }

  @Override
  protected List<Executor> getAllConnectors() {
    return fromIterable(this.executors());
  }

  @Override
  protected Executor getConnectorById(String executorId) {
    return executorRepository.findByExecutorId(executorId).orElse(null);
  }

  @Override
  protected ExecutorOutput mapToOutput(
      Executor executor,
      String displayName,
      CatalogConnector catalogConnector,
      ConnectorInstance instance,
      boolean existingExecutor) {
    return executorMapper.toExecutorOutput(
        executor, displayName, catalogConnector, instance, existingExecutor);
  }

  @Override
  protected Executor createNewConnector() {
    return new Executor();
  }

  public ExecutorOutput executorOutput(String id) {
    return getConnectorOutput(id);
  }

  /**
   * Retrieve all executors.
   *
   * @param ctx the request scope
   * @param isIncludeNext Include pending executors.
   * @return List of executor output
   */
  public Iterable<ExecutorOutput> executorsOutput(TxCtx ctx, boolean isIncludeNext) {
    return getConnectorsOutput(ctx, isIncludeNext);
  }

  /**
   * Find an executor by its id
   *
   * @param id the executor id to search for
   * @return the executor matching the given id
   * @throws ElementNotFoundException if no collector is found with the given type
   */
  public Executor executor(String id) throws ElementNotFoundException {
    return executorRepository
        .findByExecutorId(id)
        .orElseThrow(() -> new ElementNotFoundException("Executor not found with id: " + id));
  }

  /**
   * Retrieves IDs of resources associated with an executor.
   *
   * @param executorId executor identifier.
   * @param tenantId the requesting tenant, resolved by the caller from the request's single-tenant
   *     scope
   * @return connector instance ID and catalog connector ID if available, null values if not found
   */
  public ConnectorIds getExecutorRelationsId(String executorId, String tenantId) {
    return getConnectorRelationsId(executorId, tenantId);
  }

  /**
   * Retrieve all executors
   *
   * @return List of executors
   */
  public Iterable<Executor> executors() {
    return this.executorRepository.findAll();
  }

  /**
   * Finds an executor by its type.
   *
   * @param type the executor type to search for
   * @return an Optional containing the executor if found, empty otherwise
   */
  public Optional<Executor> executorByType(String type) {
    return this.executorRepository.findByType(type);
  }

  @Transactional
  public Executor register(
      String tenantId,
      String id,
      String type,
      String name,
      String documentationUrl,
      String backgroundColor,
      InputStream iconData,
      InputStream bannerData,
      String[] platforms)
      throws Exception {
    return register(
        tenantId,
        id,
        type,
        name,
        documentationUrl,
        backgroundColor,
        iconData,
        bannerData,
        platforms,
        true);
  }

  @Transactional
  public Executor register(
      String tenantId,
      String id,
      String type,
      String name,
      String documentationUrl,
      String backgroundColor,
      InputStream iconData,
      InputStream bannerData,
      String[] platforms,
      boolean external)
      throws Exception {
    // Sanity checks
    if (id == null || id.isEmpty()) {
      throw new IllegalArgumentException("Executor ID must not be null or empty.");
    }

    // Save imgs, best-effort: an unreachable storage must not abort the executor's registration
    if (iconData != null) {
      try {
        fileService.uploadStream(
            tenantId, EXECUTORS_IMAGES_ICONS_BASE_PATH, type + EXT_PNG, iconData);
      } catch (Exception e) {
        log.warn("Failed to upload icon for executor '{}': {}", type, e.getMessage());
      }
    }
    if (bannerData != null) {
      try {
        fileService.uploadStream(
            tenantId, EXECUTORS_IMAGES_BANNERS_BASE_PATH, type + EXT_PNG, bannerData);
      } catch (Exception e) {
        log.warn("Failed to upload banner for executor '{}': {}", type, e.getMessage());
      }
    }

    Executor executor = executorRepository.findByExecutorId(id).orElse(null);
    if (executor == null) {
      executor = new Executor();
      executor.setId(id);
      executor.setTenantId(tenantId);
    }

    executor.setName(name);
    executor.setType(type);
    executor.setDoc(documentationUrl);
    executor.setBackgroundColor(backgroundColor);
    executor.setPlatforms(platforms);
    executor.setExternal(external);

    return executorRepository.save(executor);
  }

  /**
   * Records a heartbeat of an executor that runs inside the platform: its periodic sync passed, so
   * {@code executor_updated_at} moves to now. Remote executors heartbeat through their HTTP
   * registration; the built-in ones (MDE, CrowdStrike, SentinelOne, Tanium, Palo Alto Cortex,
   * Caldera) only ever reach {@link #register} at start, so without this call their heartbeat stays
   * at their last start and health checks report a running executor as silent. Called from inside
   * the tenant transaction of the sync pass, and only after a successful pass, so a failing
   * executor still goes stale.
   *
   * @param executor the executor whose sync pass succeeded
   */
  @Transactional
  public void heartbeat(Executor executor) {
    Instant now = Instant.now();
    executorRepository.touchUpdatedAt(executor.getId(), executor.getTenantId(), now);
    executor.setUpdatedAt(now);
  }

  /**
   * Deletes an executor and, when it was deployed through the Integration Manager, the connector
   * instance that owns it - otherwise the deployment keeps running against an executor that no
   * longer exists and recreates it on its next registration heartbeat (see {@link
   * io.openaev.service.connectors.AbstractConnectorService#deleteOwningConnectorInstance}). The
   * instance delete performs the same source-tag cleanup.
   */
  @Transactional
  public void remove(String id) throws ConnectorStatusException {
    Optional<Executor> executorOptional = executorRepository.findByExecutorId(id);
    // A started executor can never be deleted (OpenCTI parity): stop it first.
    executorOptional
        .filter(BaseConnectorEntity::isExternal)
        .ifPresent(executor -> throwIfConnectorRunning(executor, executor.getUpdatedAt()));
    if (deleteOwningConnectorInstance(id)) {
      return;
    }
    executorOptional.ifPresent(
        executor -> {
          endpointService.removeSourceTagsForExecutor(executor.getId(), executor.getTenantId());
          executorRepository.deleteByExecutorId(executor.getId());
        });
  }

  /**
   * Manage agents with no platform: set and save execution traces for the given inject and agents
   * without platform
   *
   * @param agents to manage
   * @param injectStatus to manage
   * @return the agents with platform
   */
  public List<Agent> manageWithoutPlatformAgents(List<Agent> agents, InjectStatus injectStatus) {
    List<Agent> withoutPlatformAgents =
        agents.stream()
            .filter(
                agent ->
                    ((Endpoint) agent.getAsset()).getPlatform() == null
                        || ((Endpoint) agent.getAsset()).getPlatform()
                            == Endpoint.PLATFORM_TYPE.Unknown
                        || ((Endpoint) agent.getAsset()).getArch() == null)
            .toList();
    agents.removeAll(withoutPlatformAgents);
    // Agents with no platform or unknown platform, traces to save
    if (!withoutPlatformAgents.isEmpty()) {
      executionTraceRepository.saveAll(
          withoutPlatformAgents.stream()
              .map(
                  agent ->
                      new ExecutionTrace(
                          injectStatus,
                          ExecutionTraceStatus.ERROR,
                          List.of(),
                          "Unsupported platform: "
                              + ((Endpoint) agent.getAsset()).getPlatform()
                              + " (arch:"
                              + ((Endpoint) agent.getAsset()).getArch()
                              + ")",
                          ExecutionTraceAction.COMPLETE,
                          agent,
                          null))
              .toList());
    }
    return agents;
  }

  /** Throws when the license does not allow this executor, and says why on the inject. */
  public void checkLicense(String executorName, InjectStatus injectStatus) {
    enterpriseEditionService.throwEEExecutorService(
        licenseCacheManager.getEnterpriseEditionInfo(), executorName, injectStatus);
  }

  /**
   * The time after which an EDR stops trying to send this inject: a minute before it times out. The
   * inject, or its injector contract, may set its own threshold.
   */
  public Instant getSendDeadline(Inject inject) {
    return sendDeadline(
        inject.effectiveExecutionThresholdMinutes(
            injectExecutionThresholdService.thresholdMinutes()));
  }

  /** The time after which an EDR stops trying to send an action that belongs to no inject. */
  public Instant getSendDeadline() {
    return sendDeadline(injectExecutionThresholdService.thresholdMinutes());
  }

  private static Instant sendDeadline(int thresholdMinutes) {
    Duration threshold = Duration.ofMinutes(thresholdMinutes);
    Duration half = threshold.dividedBy(2);
    Duration margin = half.compareTo(SEND_MARGIN) < 0 ? half : SEND_MARGIN;
    return Instant.now().plus(threshold.minus(margin));
  }

  /** Ends the agent in error on the inject. Throws when it cannot be saved: try again later. */
  public void saveErrorTrace(String tenantId, String injectId, String agentId, String message) {
    InjectExecutionInput input = new InjectExecutionInput();
    input.setStatus(ExecutionTraceStatus.ERROR.name());
    input.setAction(InjectExecutionAction.complete);
    input.setMessage(message);
    saveTrace(tenantId, injectId, agentId, input);
  }

  /**
   * Tells on the inject why the agent is still waiting, without ending it: an INFO trace is not
   * counted in the agent's result. Throws when it cannot be saved: try again later.
   */
  public void saveWaitingTrace(String tenantId, String injectId, String agentId, String message) {
    InjectExecutionInput input = new InjectExecutionInput();
    input.setStatus(ExecutionTraceStatus.INFO.name());
    input.setAction(InjectExecutionAction.data);
    input.setMessage(message);
    saveTrace(tenantId, injectId, agentId, input);
  }

  private void saveTrace(
      String tenantId, String injectId, String agentId, InjectExecutionInput input) {
    try {
      injectExecutionCallbackService
          .getObject()
          .recordPlatformCallback(tenantId, injectId, agentId, input);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
