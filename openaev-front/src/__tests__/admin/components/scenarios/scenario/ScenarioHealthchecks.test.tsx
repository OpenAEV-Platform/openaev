import { cleanup, render, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { type Agent, type Inject } from '../../../../../utils/api-types';

const mocks = vi.hoisted(() => ({
  agents: [] as Partial<Agent>[],
  injects: [] as Partial<Inject>[],
  searchScenarioHealthcheks: vi.fn(),
}));

vi.mock('../../../../../store', () => {
  const helper: Record<string, () => unknown> = {
    getScenario: () => ({
      scenario_id: 'scenario-1',
      scenario_updated_at: '2026-01-01T00:00:00Z',
    }),
    getPlatformSettings: () => ({}),
    getScenarioInjects: () => mocks.injects,
    getAgents: () => mocks.agents,
  };
  return { useHelper: <T,>(selector: (stub: Record<string, () => unknown>) => T): T => selector(new Proxy(helper, { get: (target, key: string) => target[key] ?? (() => []) })) };
});
vi.mock('../../../../../actions/scenarios/scenario-actions', () => ({ searchScenarioHealthcheks: mocks.searchScenarioHealthcheks }));

const { default: ScenarioHealthchecks } = await import('../../../../../admin/components/scenarios/scenario/ScenarioHealthchecks');

const agentOnEndpoint = (agent: Partial<Agent>) => ({
  agent_id: 'agent-1',
  agent_asset: 'endpoint-1',
  agent_active: true,
  agent_executor: 'executor-1',
  agent_last_seen: '2026-01-01T00:00:00Z',
  ...agent,
});

const renderWith = (agent: Partial<Agent>) => {
  mocks.agents = [agentOnEndpoint(agent)];
  return render(<ScenarioHealthchecks scenarioId="scenario-1">{null}</ScenarioHealthchecks>);
};

describe('ScenarioHealthchecks', () => {
  beforeEach(() => {
    mocks.injects = [{
      inject_id: 'inject-1',
      inject_assets: ['endpoint-1'],
      inject_asset_groups: [],
    }];
    mocks.searchScenarioHealthcheks.mockResolvedValue({ data: [] });
  });

  afterEach(() => {
    cleanup();
    vi.clearAllMocks();
  });

  it('given an agent only seen again, should not load the checks again', async () => {
    // Arrange
    const { rerender } = renderWith({});
    await waitFor(() => expect(mocks.searchScenarioHealthcheks).toHaveBeenCalledTimes(1));

    // Act
    mocks.agents = [agentOnEndpoint({ agent_last_seen: '2026-01-01T00:01:00Z' })];
    rerender(<ScenarioHealthchecks scenarioId="scenario-1">{null}</ScenarioHealthchecks>);

    // Assert
    expect(mocks.searchScenarioHealthcheks).toHaveBeenCalledTimes(1);
  });

  describe.each([
    ['going inactive', { agent_active: false }],
    ['moving to another executor', { agent_executor: 'executor-2' }],
  ])('given a targeted agent %s', (_, change) => {
    it('should load the checks again', async () => {
      // Arrange
      const { rerender } = renderWith({});
      await waitFor(() => expect(mocks.searchScenarioHealthcheks).toHaveBeenCalledTimes(1));

      // Act
      mocks.agents = [agentOnEndpoint(change)];
      rerender(<ScenarioHealthchecks scenarioId="scenario-1">{null}</ScenarioHealthchecks>);

      // Assert
      await waitFor(() => expect(mocks.searchScenarioHealthcheks).toHaveBeenCalledTimes(2));
    });
  });

  it('given an inject targeting a group, should follow an agent on any endpoint', async () => {
    // Arrange
    mocks.injects = [{
      inject_id: 'inject-1',
      inject_assets: [],
      inject_asset_groups: ['group-1'],
    }];
    const { rerender } = renderWith({ agent_asset: 'endpoint-2' });
    await waitFor(() => expect(mocks.searchScenarioHealthcheks).toHaveBeenCalledTimes(1));

    // Act
    mocks.agents = [agentOnEndpoint({
      agent_asset: 'endpoint-2',
      agent_active: false,
    })];
    rerender(<ScenarioHealthchecks scenarioId="scenario-1">{null}</ScenarioHealthchecks>);

    // Assert
    await waitFor(() => expect(mocks.searchScenarioHealthcheks).toHaveBeenCalledTimes(2));
  });
});
