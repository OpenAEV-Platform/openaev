package io.openaev.executors.mde.service;

import static io.openaev.executors.ExecutorHelper.*;
import static io.openaev.executors.utils.ExecutorUtils.getAgentsFromOS;
import static io.openaev.integration.impl.executors.mde.MdeExecutorIntegration.MDE_EXECUTOR_NAME;

import io.openaev.config.OpenAEVConfig;
import io.openaev.config.cache.LicenseCacheManager;
import io.openaev.database.model.*;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.executors.BatchExecutorContextService;
import io.openaev.executors.ExecutorHelper;
import io.openaev.executors.ExecutorService;
import io.openaev.executors.exception.ExecutorBusyException;
import io.openaev.executors.mde.client.MdeExecutorClient;
import io.openaev.executors.mde.config.MdeExecutorConfig;
import io.openaev.executors.mde.model.MdeAction;
import io.openaev.rest.inject.form.InjectExecutionAction;
import io.openaev.rest.inject.form.InjectExecutionInput;
import io.openaev.rest.inject.service.InjectExecutionService;
import io.openaev.scheduler.TenantScopedJobRunner;
import io.openaev.service.settings.InjectExecutionThresholdService;
import jakarta.validation.constraints.NotNull;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.regex.Matcher;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.Hibernate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * Sends the implant through MDE Live Response.
 *
 * <p>MDE runs a single Live Response session per machine: a second {@code runliveresponse} while
 * one is active is refused with HTTP 400 {@code ActiveRequestAlreadyExists}. The actions of one
 * machine are therefore queued and sent one after the other: the next one leaves only once the
 * machine action of the previous one reached a terminal status. Different machines stay parallel. A
 * machine still busy (a session opened outside OpenAEV) is retried until the inject execution
 * threshold, then the agent's execution ends in error on the inject, never left PENDING.
 */
@Slf4j
@Service(MdeExecutorContextService.SERVICE_NAME)
@RequiredArgsConstructor
public class MdeExecutorContextService extends BatchExecutorContextService<MdeAction> {

  public static final String SERVICE_NAME = MDE_EXECUTOR_NAME;

  // MDE allows 10 Live Response calls per minute.
  private static final Duration BATCH_INTERVAL = Duration.ofMinutes(1);

  /** Used when the inject execution threshold reads under one minute. */
  static final int DEFAULT_MAX_WAIT_MINUTES = 60;

  private static final Set<String> TERMINAL_STATUSES =
      Set.of("Succeeded", "Failed", "Cancelled", "TimeOut");
  private static final Set<String> FAILED_STATUSES = Set.of("Failed", "Cancelled", "TimeOut");

  private final MdeExecutorConfig mdeExecutorConfig;
  private final MdeExecutorClient mdeExecutorClient;
  private final EnterpriseEditionService enterpriseEditionService;
  private final LicenseCacheManager licenseCacheManager;
  private final ExecutorService executorService;
  private final OpenAEVConfig openAEVConfig;
  private final InjectExecutionThresholdService injectExecutionThresholdService;
  private final TenantScopedJobRunner tenantScopedJobRunner;
  // Lazy: the inject execution service reaches the execution engine, which reaches the executors.
  private final ObjectProvider<InjectExecutionService> injectExecutionService;

  // Per MDE machine, the actions waiting for the one in flight. A machine with an entry is busy.
  private final Map<String, Deque<MdeAction>> machineQueues = new HashMap<>();

  @Setter(AccessLevel.PACKAGE)
  private Duration pollInterval = Duration.ofSeconds(30);

  @Setter(AccessLevel.PACKAGE)
  private Clock clock = Clock.systemUTC();

  @Override
  public void launchExecutorSubprocess(
      @NotNull final Inject inject,
      @NotNull final Endpoint assetEndpoint,
      @NotNull final Agent agent,
      @NotNull final String token) {}

  @Override
  public List<Agent> launchBatchExecutorSubprocess(
      Inject inject, Set<Agent> agents, InjectStatus injectStatus, String token) {

    enterpriseEditionService.throwEEExecutorService(
        licenseCacheManager.getEnterpriseEditionInfo(), SERVICE_NAME, injectStatus);

    List<Agent> mdeAgents = new ArrayList<>(agents);

    // Sometimes assets from agents aren't fetched even with the EAGER property from Hibernate
    mdeAgents.forEach(agent -> agent.setAsset((Asset) Hibernate.unproxy(agent.getAsset())));

    mdeAgents = executorService.manageWithoutPlatformAgents(mdeAgents, injectStatus);

    Injector injector = inject.getInjector();
    if (injector == null) {
      injector =
          inject
              .getInjectorContract()
              .map(InjectorContract::getFirstInjector)
              .orElseThrow(
                  () -> new UnsupportedOperationException("Inject does not have a contract"));
    }

    List<MdeAction> actions = new ArrayList<>();
    actions.addAll(
        getWindowsActions(
            getAgentsFromOS(mdeAgents, Endpoint.PLATFORM_TYPE.Windows), injector, inject, token));
    actions.addAll(
        getLinuxActions(
            getAgentsFromOS(mdeAgents, Endpoint.PLATFORM_TYPE.Linux), injector, inject, token));
    actions.addAll(
        getMacOSActions(
            getAgentsFromOS(mdeAgents, Endpoint.PLATFORM_TYPE.MacOS), injector, inject, token));
    int thresholdMinutes = injectExecutionThresholdService.thresholdMinutes();
    Instant deadline =
        Instant.now(clock)
            .plus(
                Duration.ofMinutes(
                    thresholdMinutes > 0 ? thresholdMinutes : DEFAULT_MAX_WAIT_MINUTES));
    String tenantId = inject.getTenant() != null ? inject.getTenant().getId() : null;
    actions.forEach(
        action -> {
          action.setInjectId(inject.getId());
          action.setTenantId(tenantId);
          action.setDeadline(deadline);
        });
    dispatch(actions);
    return mdeAgents;
  }

  /** Queues the action behind the one in flight on its machine, or sends it now. */
  @Override
  protected void send(MdeAction action) {
    String machineId = agentReference(action);
    boolean idle;
    synchronized (machineQueues) {
      Deque<MdeAction> queue = machineQueues.get(machineId);
      idle = queue == null;
      if (idle) {
        machineQueues.put(machineId, new ArrayDeque<>());
      } else {
        queue.addLast(action);
        log.info(
            "MDE machine {} runs a Live Response session, inject {} queued behind it ({} waiting)",
            machineId,
            action.getInjectId(),
            queue.size());
      }
    }
    if (idle) {
      run(machineId, action);
    }
  }

  private void run(String machineId, MdeAction action) {
    if (isExpired(action)) {
      giveUp(
          action,
          "MDE machine "
              + machineId
              + " stayed busy with another Live Response session (ActiveRequestAlreadyExists)"
              + " until the inject execution threshold, the payload was not sent");
      next(machineId);
      return;
    }
    String machineActionId;
    try {
      machineActionId =
          mdeExecutorClient.executeAction(
              machineId, action.getScriptName(), action.getCommandEncoded());
    } catch (ExecutorBusyException e) {
      // Another session (opened outside OpenAEV) or the rate limit: wait, it is not a failure.
      log.info(
          "MDE machine {} busy for inject {}, retry in {}s: {}",
          machineId,
          action.getInjectId(),
          pollInterval.toSeconds(),
          e.getMessage());
      schedule(() -> run(machineId, action), pollInterval);
      return;
    } catch (RuntimeException e) {
      log.error("Sending to agent {} failed: {}", machineId, e.getMessage(), e);
      giveUp(action, "MDE refused the Live Response, the payload was not sent: " + e.getMessage());
      next(machineId);
      return;
    }
    if (machineActionId == null) {
      // Nothing to follow: free the machine for the next inject.
      next(machineId);
      return;
    }
    awaitEnd(machineId, action, machineActionId);
  }

  // Polls the machine action until a terminal status, then sends the next action of the machine.
  private void awaitEnd(String machineId, MdeAction action, String machineActionId) {
    schedule(
        () -> {
          String status = null;
          try {
            status = mdeExecutorClient.getMachineActionStatus(machineActionId);
          } catch (RuntimeException e) {
            log.warn(
                "Could not read MDE machine action {} on machine {}: {}",
                machineActionId,
                machineId,
                e.getMessage());
          }
          if (status != null && TERMINAL_STATUSES.contains(status)) {
            if (FAILED_STATUSES.contains(status)) {
              giveUp(
                  action,
                  "MDE Live Response action "
                      + machineActionId
                      + " ended "
                      + status
                      + ", the payload did not run");
            }
            next(machineId);
            return;
          }
          if (isExpired(action)) {
            // Sent but still running: the implant's own report or the inject timeout decides.
            log.warn(
                "MDE machine action {} on machine {} still {} at the inject threshold",
                machineActionId,
                machineId,
                status);
            next(machineId);
            return;
          }
          awaitEnd(machineId, action, machineActionId);
        },
        pollInterval);
  }

  private void next(String machineId) {
    MdeAction next;
    synchronized (machineQueues) {
      Deque<MdeAction> queue = machineQueues.get(machineId);
      next = queue == null ? null : queue.pollFirst();
      if (next == null) {
        machineQueues.remove(machineId);
      }
    }
    if (next != null) {
      MdeAction action = next;
      schedule(() -> run(machineId, action), Duration.ZERO);
    }
  }

  private boolean isExpired(MdeAction action) {
    return action.getDeadline() != null && !Instant.now(clock).isBefore(action.getDeadline());
  }

  /** Ends the agent's execution in error on the inject, so it never stays PENDING. */
  private void giveUp(MdeAction action, String reason) {
    String agentId = action.getAgent() != null ? action.getAgent().getId() : null;
    log.error("Gave up on agent {} for inject {}: {}", agentId, action.getInjectId(), reason);
    if (action.getInjectId() == null || action.getTenantId() == null || agentId == null) {
      return;
    }
    InjectExecutionInput input = new InjectExecutionInput();
    input.setStatus(ExecutionTraceStatus.ERROR.name());
    input.setAction(InjectExecutionAction.complete);
    input.setMessage(reason);
    try {
      tenantScopedJobRunner.runInTenant(
          action.getTenantId(),
          () ->
              injectExecutionService
                  .getObject()
                  .handleInjectExecutionCallback(action.getInjectId(), agentId, input));
    } catch (RuntimeException e) {
      log.error(
          "Could not record the MDE failure on inject {} for agent {}",
          action.getInjectId(),
          agentId,
          e);
    }
  }

  @Override
  protected String agentReference(MdeAction action) {
    return action.getAgent().getExternalReference();
  }

  @Override
  protected Integer batchSize() {
    return mdeExecutorConfig.getApiBatchExecutionActionPagination();
  }

  @Override
  protected int defaultBatchSize() {
    return MdeExecutorConfig.DEFAULT_API_BATCH_EXECUTION_ACTION_PAGINATION;
  }

  @Override
  protected Duration batchInterval() {
    return BATCH_INTERVAL;
  }

  private List<MdeAction> getWindowsActions(
      List<Agent> agents, Injector injector, Inject inject, String token) {
    List<MdeAction> actions = new ArrayList<>();
    Endpoint.PLATFORM_TYPE platform = Endpoint.PLATFORM_TYPE.Windows;
    // Use the MDE-specific command (scheduled-task launch): MDE Live Response terminates the
    // session process tree on teardown, so the implant must run from a detached SYSTEM task to
    // survive and report its traces back to OpenAEV.
    String executorCommandKey =
        MDE_EXECUTOR_NAME + "." + platform.name() + "." + Endpoint.PLATFORM_ARCH.x86_64.name();
    String template = injector.getExecutorCommands().get(executorCommandKey);
    // One action per agent, mirroring CrowdStrike/SentinelOne: the implant is launched with the
    // OpenAEV agent id (its UUID primary key) as --agent-id so the execution callback resolves the
    // agent via findById, while MDE is targeted by the device id (external reference) in
    // send. Reading the device id from the endpoint registry at runtime is unreliable (it
    // is empty on some machines), and the agent primary key must not equal the external reference
    // (see migration Reassign_agent_ids_for_external_executors).
    for (Agent agent : agents) {
      MdeAction action = new MdeAction();
      action.setScriptName(mdeExecutorConfig.getWindowsScriptName());
      String implantLocation =
          "$location="
              + ExecutorHelper.IMPLANT_LOCATION_WINDOWS
              + ExecutorHelper.IMPLANT_BASE_NAME
              + UUID.randomUUID()
              + "\";md $location -ea 0;[Environment]::CurrentDirectory";
      // x86_64 by default — MDE API doesn't always expose architecture; the WINDOWS_ARCH snippet
      // detects it at runtime and replaces the value before downloading the implant.
      String command =
          WINDOWS_ARCH
              + template.replace(Endpoint.PLATFORM_ARCH.x86_64.name(), ARCH_VARIABLE + "`");
      command =
          replaceArgs(
              platform,
              command,
              inject.getId(),
              agent.getId(),
              inject.getTenant().getId(),
              token,
              openAEVConfig.getBaseUrlForAgent(),
              Integer.toString(openAEVConfig.getLogsMaxSize()),
              Boolean.toString(openAEVConfig.isUnsecuredCertificate()),
              Boolean.toString(openAEVConfig.isWithProxy()));
      command =
          command.replaceFirst(
              "\\$?x=.+location=.+;\\[Environment]::CurrentDirectory",
              Matcher.quoteReplacement(implantLocation));
      // Self-clean stale implant/payload dirs (>24h) at the start of every inject. This piggybacks
      // on the inject's own Live Response session, so cleanup happens only on agents that actually
      // run injects — replacing the periodic all-agents garbage collector that flooded the MDE API
      // and starved inject dispatch.
      command = WINDOWS_CLEAN_PAYLOADS_COMMAND + ";" + command;
      // MDE Live Response uses Invoke-Expression, not -EncodedCommand, so UTF-8 encoding is correct
      // (CrowdStrike RTR uses UTF-16LE for -encodedCommand, but that's not applicable here).
      action.setCommandEncoded(
          Base64.getEncoder().encodeToString(command.getBytes(StandardCharsets.UTF_8)));
      action.setAgent(agent);
      actions.add(action);
    }
    return actions;
  }

  private List<MdeAction> getLinuxActions(
      List<Agent> agents, Injector injector, Inject inject, String token) {
    return getUnixActions(agents, injector, inject, Endpoint.PLATFORM_TYPE.Linux, token);
  }

  private List<MdeAction> getMacOSActions(
      List<Agent> agents, Injector injector, Inject inject, String token) {
    return getUnixActions(agents, injector, inject, Endpoint.PLATFORM_TYPE.MacOS, token);
  }

  private List<MdeAction> getUnixActions(
      List<Agent> agents,
      Injector injector,
      Inject inject,
      Endpoint.PLATFORM_TYPE platform,
      String token) {
    List<MdeAction> actions = new ArrayList<>();
    for (Agent agent : agents) {
      MdeAction action = new MdeAction();
      action.setScriptName(mdeExecutorConfig.getUnixScriptName());
      action.setCommandEncoded(getUnixCommand(platform, injector, inject, agent, token));
      action.setAgent(agent);
      actions.add(action);
    }
    return actions;
  }

  private String getUnixCommand(
      Endpoint.PLATFORM_TYPE platform,
      Injector injector,
      Inject inject,
      Agent agent,
      String token) {
    String implantLocation =
        "location="
            + ExecutorHelper.IMPLANT_LOCATION_UNIX
            + ExecutorHelper.IMPLANT_BASE_NAME
            + UUID.randomUUID()
            + ";mkdir -p $location;filename=";
    String executorCommandKey = platform.name() + "." + Endpoint.PLATFORM_ARCH.x86_64.name();
    String command = injector.getExecutorCommands().get(executorCommandKey);
    command = UNIX_ARCH + command.replace(Endpoint.PLATFORM_ARCH.x86_64.name(), ARCH_VARIABLE);
    command =
        replaceArgs(
            platform,
            command,
            inject.getId(),
            agent.getId(),
            inject.getTenant().getId(),
            token,
            openAEVConfig.getBaseUrlForAgent(),
            Integer.toString(openAEVConfig.getLogsMaxSize()),
            Boolean.toString(openAEVConfig.isUnsecuredCertificate()),
            Boolean.toString(openAEVConfig.isWithProxy()));
    command =
        command.replaceFirst(
            "\\$?x=.+location=.+;filename=", Matcher.quoteReplacement(implantLocation));
    // Self-clean stale implant/payload dirs (>24h) at the start of every inject (see Windows note).
    command = UNIX_CLEAN_PAYLOADS_COMMAND + ";" + command;
    return Base64.getEncoder().encodeToString(command.getBytes(StandardCharsets.UTF_8));
  }
}
