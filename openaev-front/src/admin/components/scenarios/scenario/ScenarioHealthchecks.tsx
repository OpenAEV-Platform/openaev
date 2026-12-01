import { type ReactNode } from 'react';

import { type AgentHelper } from '../../../../actions/agents/agent-helper';
import { type WorkflowConfigurationHelper } from '../../../../actions/chaining/workflow-helper';
import { type CollectorHelper } from '../../../../actions/collectors/collector-helper';
import { type LoggedHelper } from '../../../../actions/helper';
import { type InjectHelper } from '../../../../actions/injects/inject-helper';
import { searchScenarioHealthcheks } from '../../../../actions/scenarios/scenario-actions';
import { type ScenariosHelper } from '../../../../actions/scenarios/scenario-helper';
import { type TeamsHelper } from '../../../../actions/teams/team-helper';
import { useHelper } from '../../../../store';
import { type Agent, type Collector, type Inject, type Scenario, type Team } from '../../../../utils/api-types';
import useHealthchecks, { latestInjectUpdate } from '../../common/healthchecks/useHealthchecks';
import ScenarioHealthchecksContext from './ScenarioHealthchecksContext';

type Helper = ScenariosHelper & LoggedHelper & InjectHelper & TeamsHelper & CollectorHelper & AgentHelper;

interface Props {
  scenarioId: Scenario['scenario_id'];
  children: ReactNode;
}

// Loads the healthchecks of a scenario once for the header and the overview. The store subscriptions
// live here, not in the page: an agent or inject update re-renders this provider, and its consumers
// only when the checks change.
const ScenarioHealthchecks = ({ scenarioId, children }: Props) => {
  const { scenario, settings, injects, teams, collectors, agents } = useHelper((helper: Helper) => ({
    scenario: helper.getScenario(scenarioId),
    settings: helper.getPlatformSettings(),
    injects: helper.getScenarioInjects(scenarioId),
    teams: helper.getScenarioTeams(scenarioId),
    collectors: helper.getExistingCollectors(),
    agents: helper.getAgents(),
  }));
  const scenarioWorkflowId = (scenario as unknown as Record<string, unknown>).scenario_workflow_id as string | undefined;
  const { workflowConfiguration } = useHelper((helper: WorkflowConfigurationHelper) => ({
    workflowConfiguration: scenarioWorkflowId
      ? helper.getWorkflowConfiguration(scenarioWorkflowId)
      : undefined,
  }));

  // An asset group is resolved by the server: any agent may be one of its members.
  const targetsAGroup = injects.some((inject: Inject) => (inject.inject_asset_groups ?? []).length > 0);
  const injectAssetIds = new Set(injects.flatMap((inject: Inject) => inject.inject_assets ?? []));
  const targetedAgents = agents
    .filter((agent: Agent) => targetsAGroup || injectAssetIds.has(agent.agent_asset))
    .map((agent: Agent) => [agent.agent_id, agent.agent_asset, agent.agent_active, agent.agent_executor])
    .sort();
  const securityPlatformCollectors = collectors
    .map((collector: Collector) => [collector.collector_id, collector.collector_security_platform, collector.collector_supported_expectation_types])
    .sort();

  const healthchecks = useHealthchecks(scenarioId, searchScenarioHealthcheks, [
    scenario.scenario_updated_at,
    scenario.scenario_teams_users ?? [],
    teams.map((team: Team) => team.team_id).sort(),
    settings?.smtp_service_available,
    settings?.imap_service_available,
    injects.length,
    latestInjectUpdate(injects),
    securityPlatformCollectors,
    targetedAgents,
    workflowConfiguration ?? null,
  ]);

  return (
    <ScenarioHealthchecksContext.Provider value={healthchecks}>
      {children}
    </ScenarioHealthchecksContext.Provider>
  );
};

export default ScenarioHealthchecks;
