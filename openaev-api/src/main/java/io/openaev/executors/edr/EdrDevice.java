package io.openaev.executors.edr;

import io.openaev.database.model.Agent;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Executor;
import io.openaev.executors.model.AgentRegisterInput;
import io.openaev.executors.utils.EdrDates;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/** A device the EDR knows, with its groups. */
public record EdrDevice(AgentRegisterInput agent, Set<EdrGroup> groups) {

  public String id() {
    return agent.getExternalReference();
  }

  public static List<EdrDevice> inGroup(List<AgentRegisterInput> agents, EdrGroup group) {
    return agents.stream().map(agent -> new EdrDevice(agent, Set.of(group))).toList();
  }

  public static List<EdrDevice> withoutGroup(List<AgentRegisterInput> agents) {
    return agents.stream().map(agent -> new EdrDevice(agent, Set.of())).toList();
  }

  /** The agent of an EDR on a device: admin rights, as a service, as SYSTEM or root. */
  public static AgentRegisterInput newAgent(
      Executor executor, String deviceId, Endpoint.PLATFORM_TYPE platform) {
    AgentRegisterInput input = new AgentRegisterInput();
    input.setExecutor(executor);
    input.setExternalReference(deviceId);
    input.setElevated(true);
    input.setService(true);
    input.setPlatform(platform);
    input.setExecutedByUser(
        Endpoint.PLATFORM_TYPE.Windows.equals(platform)
            ? Agent.ADMIN_SYSTEM_WINDOWS
            : Agent.ADMIN_SYSTEM_UNIX);
    return input;
  }

  /** A missing or unreadable date means the device was never seen. */
  public static Instant parseLastSeen(String isoDate) {
    return EdrDates.parse(isoDate).orElse(Instant.EPOCH);
  }
}
