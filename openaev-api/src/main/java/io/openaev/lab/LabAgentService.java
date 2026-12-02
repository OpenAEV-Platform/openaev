package io.openaev.lab;

import static io.openaev.service.EndpointService.SERVICE;

import io.openaev.database.model.Agent;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Tag;
import io.openaev.rest.tag.TagService;
import io.openaev.rest.tag.form.TagCreateInput;
import io.openaev.service.EndpointService;
import io.openaev.service.account.AgentServiceAccountPrivilegeService;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The agent of each lab VM: the platform's installer, the endpoint it registers, its tags. */
@Service
@RequiredArgsConstructor
public class LabAgentService {

  static final String LAB_TAG = "lab";
  // The green of the disposable lab mockups.
  static final String LAB_TAG_COLOR = "#4caf50";
  static final String LAB_DESTROYED_TAG = "lab-destroyed";
  static final String LAB_DESTROYED_TAG_COLOR = "#9e9e9e";
  private static final String LINUX = Endpoint.PLATFORM_TYPE.Linux.name().toLowerCase(Locale.ROOT);

  private final EndpointService endpointService;
  private final AgentServiceAccountPrivilegeService agentServiceAccountPrivilegeService;
  private final TagService tagService;

  /**
   * The installer of the platform's install page, for a Linux system service: the token of the
   * tenant's agent service account, the URL agents use ({@code openaev.agent-url}).
   */
  @Transactional(readOnly = true)
  public String agentInstaller(String tenantId) {
    String token = agentServiceAccountPrivilegeService.getTokenUserServiceAccountByTenant(tenantId);
    try {
      return endpointService.generateInstallCommand(LINUX, token, SERVICE, null, null, tenantId);
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot build the agent installer", e);
    }
  }

  /** The endpoints of these VMs whose agent is active: the agents that have registered. */
  @Transactional(readOnly = true)
  public List<Endpoint> findRegisteredEndpoints(String tenantId, List<String> vms) {
    return endpointService.endpointsByHostnames(tenantId, vms).stream()
        .filter(endpoint -> endpoint.getAgents().stream().anyMatch(Agent::isActive))
        .toList();
  }

  /** Tags the endpoints {@code lab}, so the Assets list tells them from the real ones. */
  @Transactional(rollbackFor = Exception.class)
  public void tagLab(String tenantId, List<String> endpointIds) {
    addTag(tenantId, endpointIds, LAB_TAG, LAB_TAG_COLOR);
  }

  /**
   * Tags the endpoints of deleted VMs {@code lab-destroyed}. They are kept, never deleted: deleting
   * an endpoint deletes the results of the tests that ran on it.
   */
  @Transactional(rollbackFor = Exception.class)
  public void tagLabDestroyed(String tenantId, List<String> endpointIds) {
    addTag(tenantId, endpointIds, LAB_DESTROYED_TAG, LAB_DESTROYED_TAG_COLOR);
  }

  private void addTag(String tenantId, List<String> endpointIds, String name, String color) {
    TagCreateInput input = new TagCreateInput();
    input.setName(name);
    input.setColor(color);
    Tag tag = tagService.upsertTag(input, tenantId);
    for (Endpoint endpoint : endpointService.endpoints(endpointIds, tenantId)) {
      endpoint.getTags().add(tag);
      endpointService.updateEndpoint(endpoint);
    }
  }
}
