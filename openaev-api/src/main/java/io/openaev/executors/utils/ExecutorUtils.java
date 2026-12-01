package io.openaev.executors.utils;

import io.openaev.authorisation.HttpClientFactory;
import io.openaev.database.model.Agent;
import io.openaev.database.model.Endpoint;
import io.openaev.database.repository.AssetAgentJobRepository;
import io.openaev.executors.exception.ExecutorBusyException;
import io.openaev.executors.exception.ExecutorException;
import io.openaev.executors.exception.ExecutorRefusedException;
import io.openaev.service.settings.RuntimeSetting;
import io.openaev.service.settings.RuntimeSettingsService;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.http.HttpStatus;
import org.apache.hc.core5.util.Timeout;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ExecutorUtils {

  // A host that does not answer fails fast, so a down EDR API does not hold up the batch.
  public static final Timeout EDR_CONNECT_TIMEOUT = Timeout.ofSeconds(10);
  // A stuck send would hold up the sends to every other device of the batch.
  public static final Timeout EDR_SEND_TIMEOUT = Timeout.ofSeconds(60);
  // Device listings and hunting queries, which a large tenant answers slowly.
  public static final Timeout EDR_QUERY_TIMEOUT = Timeout.ofMinutes(5);
  // An EDR may echo the request, and with it the command and its token: never log more.
  public static final int EDR_LOGGED_BODY_LIMIT = 500;

  // A rate limit is a busy device, a 4xx refuses the call, and after a 5xx the payload may still
  // run.
  public static void failOnErrorStatus(
      int status, String errorCode, String detail, String executorName) {
    if (status == HttpStatus.SC_TOO_MANY_REQUESTS) {
      throw ExecutorBusyException.rateLimited(executorName);
    }
    if (status >= HttpStatus.SC_SERVER_ERROR) {
      throw new ExecutorException("HTTP " + status + ": " + detail, executorName);
    }
    if (status >= HttpStatus.SC_CLIENT_ERROR) {
      throw new ExecutorRefusedException(
          "refused the call (HTTP " + (status + " " + errorCode).trim() + ")",
          detail,
          executorName);
    }
  }

  public static void failOnErrorStatus(int status, String detail, String executorName) {
    failOnErrorStatus(status, "", detail, executorName);
  }

  // Never sends a request twice: a retried POST could run the payload twice.
  public static CloseableHttpClient edrHttpClient(HttpClientFactory factory, Timeout readTimeout) {
    return factory.httpClientNoRetry(EDR_CONNECT_TIMEOUT, readTimeout);
  }

  /** The distinct codes of the errors an EDR answered, as {@code 403, 404}. */
  public static <E> String errorCodes(List<E> errors, Function<E, Integer> code) {
    return errors.stream()
        .map(code)
        .distinct()
        .map(String::valueOf)
        .collect(Collectors.joining(", "));
  }

  private final AssetAgentJobRepository assetAgentJobRepository;
  private final RuntimeSettingsService runtimeSettingsService;

  /**
   * Remove all Inactive agents from given agent list
   *
   * @param agents to filter
   * @return filtered list
   */
  public Set<Agent> removeInactiveAgentsFromAgents(Set<Agent> agents) {
    Set<Agent> agentsToFilter = new HashSet<>(agents);
    Set<Agent> inactiveAgents = findInactiveAgents(agents);
    agentsToFilter.removeAll(inactiveAgents);
    return agentsToFilter;
  }

  /**
   * Remove all agents without executor from given agent list
   *
   * @param agents to filter
   * @return filtered list
   */
  public Set<Agent> removeAgentsWithoutExecutorFromAgents(Set<Agent> agents) {
    Set<Agent> agentsToFilter = new HashSet<>(agents);
    Set<Agent> inactiveAgents = findAgentsWithoutExecutor(agents);
    agentsToFilter.removeAll(inactiveAgents);
    return agentsToFilter;
  }

  /**
   * Find all inactive agents from a list of agents
   *
   * @param agents to filter
   * @return inactive agents
   */
  public Set<Agent> findInactiveAgents(Set<Agent> agents) {
    return agents.stream().filter(agent -> !agent.isActive()).collect(Collectors.toSet());
  }

  /**
   * Find all agents without executor from a list of agents
   *
   * @param agents to filter
   * @return agents without executor
   */
  public Set<Agent> findAgentsWithoutExecutor(Set<Agent> agents) {
    return agents.stream().filter(agent -> agent.getExecutor() == null).collect(Collectors.toSet());
  }

  /**
   * Find all agents from a list of agents and an executor type
   *
   * @param agents to filter
   * @param executorType to filter
   * @return agents matching the given executor type
   */
  public Set<Agent> findAgentsByExecutorType(Set<Agent> agents, String executorType) {
    return agents.stream()
        .filter(agent -> executorType.equals(agent.getExecutor().getType()))
        .collect(Collectors.toSet());
  }

  /**
   * Find all agents from the given OS
   *
   * @param agents to filter
   * @param platform to filter
   * @return agents matching the given OS
   */
  public static List<Agent> getAgentsFromOS(List<Agent> agents, Endpoint.PLATFORM_TYPE platform) {
    return agents.stream()
        .filter(agent -> ((Endpoint) agent.getAsset()).getPlatform().equals(platform))
        .toList();
  }

  /**
   * Find all agents from the given OS and arch
   *
   * @param agents to filter
   * @param platform to filter
   * @param arch to filter
   * @return agents matching the given OS and arch
   */
  public static List<Agent> getAgentsFromOSAndArch(
      List<Agent> agents, Endpoint.PLATFORM_TYPE platform, Endpoint.PLATFORM_ARCH arch) {
    return agents.stream()
        .filter(
            agent -> {
              Endpoint endpoint = (Endpoint) agent.getAsset();
              return endpoint.getPlatform().equals(platform) && endpoint.getArch().equals(arch);
            })
        .toList();
  }

  /**
   * Find all overloaded agents from a list of agents. An agent is overloaded when its pending job
   * count reaches the queue threshold (a runtime setting: OPENAEV_AGENT_QUEUE_THRESHOLD, else the
   * value set in Settings > Parameters, else openaev.agent.queue-threshold). If the threshold is 0
   * (disabled), returns an empty set.
   *
   * @param agents to check
   * @return overloaded agents
   */
  public Set<Agent> findOverloadedAgents(Set<Agent> agents) {
    if (agents.isEmpty()) {
      return Set.of();
    }
    int agentQueueThreshold = runtimeSettingsService.intValue(RuntimeSetting.AGENT_QUEUE_THRESHOLD);
    if (agentQueueThreshold <= 0) {
      return Set.of();
    }
    Set<String> agentIds = agents.stream().map(Agent::getId).collect(Collectors.toSet());
    Set<Object[]> counts = assetAgentJobRepository.countPendingJobsByAgentIds(agentIds);
    Map<String, Long> countByAgentId =
        counts.stream().collect(Collectors.toMap(row -> (String) row[0], row -> (Long) row[1]));
    return agents.stream()
        .filter(
            agent -> {
              Long count = countByAgentId.get(agent.getId());
              return count != null && count >= agentQueueThreshold;
            })
        .collect(Collectors.toSet());
  }
}
