package io.openaev.executors.mde.service;

import static io.openaev.executors.ExecutorHelper.UNIX_CLEAN_PAYLOADS_COMMAND;
import static io.openaev.executors.ExecutorHelper.WINDOWS_CLEAN_PAYLOADS_COMMAND;
import static io.openaev.executors.utils.ExecutorUtils.getAgentsFromOS;
import static io.openaev.integration.impl.executors.mde.MdeExecutorIntegration.MDE_EXECUTOR_NAME;
import static io.openaev.utils.InjectUtils.injectorOf;

import io.openaev.config.OpenAEVConfig;
import io.openaev.config.cache.LicenseCacheManager;
import io.openaev.database.model.*;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.executors.BatchExecutorContextService;
import io.openaev.executors.ExecutorService;
import io.openaev.executors.edr.ArchSource;
import io.openaev.executors.edr.ImplantCommand;
import io.openaev.executors.exception.ExecutorRefusedException;
import io.openaev.executors.mde.client.MdeExecutorClient;
import io.openaev.executors.mde.config.MdeExecutorConfig;
import io.openaev.executors.mde.model.MdeAction;
import jakarta.validation.constraints.NotNull;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.hibernate.Hibernate;
import org.springframework.stereotype.Service;

/**
 * Sends the implant through MDE Live Response. MDE runs one Live Response session per machine, so
 * the next action of a machine leaves only once MDE ended the previous one.
 */
@Service(MdeExecutorContextService.SERVICE_NAME)
@RequiredArgsConstructor
public class MdeExecutorContextService extends BatchExecutorContextService<MdeAction> {

  public static final String SERVICE_NAME = MDE_EXECUTOR_NAME;
  // Windows uses the scheduled-task launch: MDE Live Response terminates the session process tree
  // on teardown, so the implant must run from a detached SYSTEM task to report its traces.
  private static final ImplantCommand IMPLANT_COMMAND =
      new ImplantCommand(ArchSource.ENDPOINT, MDE_EXECUTOR_NAME);

  // MDE allows 10 Live Response calls per minute.
  private static final Duration BATCH_INTERVAL = Duration.ofMinutes(1);

  private static final Set<String> TERMINAL_STATUSES =
      Set.of("Succeeded", "Failed", "Cancelled", "TimeOut");
  private static final Set<String> FAILED_STATUSES = Set.of("Failed", "Cancelled", "TimeOut");

  private final MdeExecutorConfig mdeExecutorConfig;
  private final MdeExecutorClient mdeExecutorClient;
  private final EnterpriseEditionService enterpriseEditionService;
  private final LicenseCacheManager licenseCacheManager;
  private final ExecutorService executorService;
  private final OpenAEVConfig openAEVConfig;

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

    Injector injector = injectorOf(inject);

    List<AgentAction<MdeAction>> actions = new ArrayList<>();
    actions.addAll(
        getWindowsActions(
            getAgentsFromOS(mdeAgents, Endpoint.PLATFORM_TYPE.Windows), injector, inject, token));
    actions.addAll(
        getLinuxActions(
            getAgentsFromOS(mdeAgents, Endpoint.PLATFORM_TYPE.Linux), injector, inject, token));
    actions.addAll(
        getMacOSActions(
            getAgentsFromOS(mdeAgents, Endpoint.PLATFORM_TYPE.MacOS), injector, inject, token));
    dispatch(inject, actions);
    return mdeAgents;
  }

  @Override
  protected Optional<String> send(MdeAction action) {
    return Optional.ofNullable(
        mdeExecutorClient.executeAction(
            agentReference(action), action.getScriptName(), action.getCommandEncoded()));
  }

  @Override
  protected boolean isFinished(String machineActionId) {
    String status = mdeExecutorClient.getMachineActionStatus(machineActionId);
    if (FAILED_STATUSES.contains(status)) {
      throw new ExecutorRefusedException(
          "Live Response action ended " + status + ", the payload did not run",
          machineActionId,
          SERVICE_NAME);
    }
    return TERMINAL_STATUSES.contains(status);
  }

  @Override
  protected String agentReference(MdeAction action) {
    return action.getAgent().getExternalReference();
  }

  @Override
  protected ExecutorService executorService() {
    return executorService;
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

  private List<AgentAction<MdeAction>> getWindowsActions(
      List<Agent> agents, Injector injector, Inject inject, String token) {
    List<AgentAction<MdeAction>> actions = new ArrayList<>();
    Endpoint.PLATFORM_TYPE platform = Endpoint.PLATFORM_TYPE.Windows;
    // One action per agent, mirroring CrowdStrike/SentinelOne: the implant is launched with the
    // OpenAEV agent id (its UUID primary key) as --agent-id so the execution callback resolves the
    // agent via findById, while MDE is targeted by the device id (external reference) in
    // send. Reading the device id from the endpoint registry at runtime is unreliable (it
    // is empty on some machines), and the agent primary key must not equal the external reference
    // (see migration Reassign_agent_ids_for_external_executors).
    for (Agent agent : agents) {
      MdeAction action = new MdeAction();
      action.setScriptName(mdeExecutorConfig.getWindowsScriptName());
      String command =
          IMPLANT_COMMAND.build(openAEVConfig, injector, inject, agent, platform, token);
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
      actions.add(new AgentAction<>(agent, action));
    }
    return actions;
  }

  private List<AgentAction<MdeAction>> getLinuxActions(
      List<Agent> agents, Injector injector, Inject inject, String token) {
    return getUnixActions(agents, injector, inject, Endpoint.PLATFORM_TYPE.Linux, token);
  }

  private List<AgentAction<MdeAction>> getMacOSActions(
      List<Agent> agents, Injector injector, Inject inject, String token) {
    return getUnixActions(agents, injector, inject, Endpoint.PLATFORM_TYPE.MacOS, token);
  }

  private List<AgentAction<MdeAction>> getUnixActions(
      List<Agent> agents,
      Injector injector,
      Inject inject,
      Endpoint.PLATFORM_TYPE platform,
      String token) {
    List<AgentAction<MdeAction>> actions = new ArrayList<>();
    for (Agent agent : agents) {
      MdeAction action = new MdeAction();
      action.setScriptName(mdeExecutorConfig.getUnixScriptName());
      action.setCommandEncoded(getUnixCommand(platform, injector, inject, agent, token));
      action.setAgent(agent);
      actions.add(new AgentAction<>(agent, action));
    }
    return actions;
  }

  private String getUnixCommand(
      Endpoint.PLATFORM_TYPE platform,
      Injector injector,
      Inject inject,
      Agent agent,
      String token) {
    String command = IMPLANT_COMMAND.build(openAEVConfig, injector, inject, agent, platform, token);
    // Self-clean stale implant/payload dirs (>24h) at the start of every inject (see Windows note).
    command = UNIX_CLEAN_PAYLOADS_COMMAND + ";" + command;
    return Base64.getEncoder().encodeToString(command.getBytes(StandardCharsets.UTF_8));
  }
}
