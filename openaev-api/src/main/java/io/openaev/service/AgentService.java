package io.openaev.service;

import io.openaev.database.model.Agent;
import io.openaev.database.model.AgentStatus;
import io.openaev.database.model.Asset;
import io.openaev.database.repository.AgentRepository;
import io.openaev.database.repository.AssetRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@RequiredArgsConstructor
@Service
public class AgentService {

  @PersistenceContext private EntityManager entityManager;

  private final AgentRepository agentRepository;
  private final AssetRepository assetRepository;

  public Optional<Agent> getAgentForAnAssetByExecutorId(
      String assetId,
      String user,
      Agent.DEPLOYMENT_MODE deploymentMode,
      Agent.PRIVILEGE privilege,
      String executorId) {
    return agentRepository.findByAssetExecutorIdUserDeploymentAndPrivilege(
        assetId, user, deploymentMode, privilege, executorId);
  }

  /**
   * True when the agent is a primary agent and its asset is targeted by the inject, either directly
   * or as a static member of one of the inject's asset groups. Dynamic group membership is not
   * covered here.
   *
   * @param agentId the agent id
   * @param injectId the inject id
   * @return whether the primary agent's asset is a static target of the inject
   */
  public boolean isPrimaryAgentAssetStaticallyTargetedByInject(
      @NotBlank final String agentId, @NotBlank final String injectId) {
    return agentRepository.isPrimaryAgentAssetStaticallyTargetedByInject(agentId, injectId);
  }

  /**
   * True when the agent is a primary agent that was granted the inject at launch, i.e. it has an
   * expectation or an execution trace on it. Unlike the target check, this does not change when the
   * inject's targets are edited afterwards.
   *
   * @param agentId the agent id
   * @param injectId the inject id
   * @return whether the primary agent holds an expectation or a trace on the inject
   */
  public boolean isPrimaryAgentGrantedInject(
      @NotBlank final String agentId, @NotBlank final String injectId) {
    return agentRepository.isPrimaryAgentGrantedInject(agentId, injectId);
  }

  /**
   * Find the asset of an agent, only when it is a primary agent (no parent and not created for a
   * specific inject).
   *
   * @param agentId the agent id
   * @return the agent's asset, or empty if the agent does not exist, is not a primary agent or has
   *     no asset
   */
  public Optional<Asset> findPrimaryAgentAsset(@NotBlank final String agentId) {
    return agentRepository.findPrimaryAgentAssetId(agentId).flatMap(assetRepository::findById);
  }

  public List<Agent> getAgentsByExecutorId(String executorId) {
    return agentRepository.findByExecutorId(executorId);
  }

  public List<Agent> getAgentsByExecutorIdAndTenantId(
      @NotBlank String executorId, @NotBlank String tenantId) {
    return agentRepository.findByExecutorIdAndTenantId(executorId, tenantId);
  }

  public Agent createOrUpdateAgent(@NotNull final Agent agent) {
    return this.agentRepository.save(agent);
  }

  /**
   * Sets the agents of these assets {@code INACTIVE} at once, for machines known to be gone: no
   * heartbeat will come, and waiting an hour for the inactivity monitor would leave them active.
   */
  @Transactional
  public void deactivateAgentsOfAssets(
      @NotBlank final String tenantId, @NotNull final Collection<String> assetIds) {
    List<Agent> agents = agentRepository.findByTenantIdAndAssetIdIn(tenantId, assetIds);
    agents.forEach(agent -> agent.setStatus(AgentStatus.INACTIVE));
    agentRepository.saveAll(agents);
  }

  @Transactional
  public List<Agent> saveAllAgents(List<Agent> agents) {
    List<Agent> agentsSaved = new ArrayList<>();
    // Improve perfs for save all
    for (int i = 0; i < agents.size(); i++) {
      agentsSaved.add(agentRepository.save(agents.get(i)));
      // Flush and clear the session every 50 (batch_size property) inserts
      if (i % 50 == 0) {
        entityManager.flush();
        entityManager.clear();
      }
    }
    return agentsSaved;
  }

  public void deleteAgent(@NotBlank final String agentId) {
    // Touch first (the subselect needs the agent row), so the search engine re-feeds the
    // endpoint documents that denormalize this agent's data once it is gone.
    this.agentRepository.touchAssetOfAgent(agentId);
    this.agentRepository.deleteByAgentId(agentId);
  }

  public List<Agent> findByExternalReference(String externalReference, String tenantId) {
    return agentRepository.findByExternalReferenceAndTenantId(externalReference, tenantId);
  }
}
