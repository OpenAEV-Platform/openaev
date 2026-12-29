import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { type LaunchTarget } from '../../../../../admin/components/scenarios/launch/launchTarget';
import ScenarioLaunchButton from '../../../../../admin/components/scenarios/launch/ScenarioLaunchButton';
import { SCENARIO_TYPE_TIME_BASED } from '../../../../../admin/components/scenarios/scenario/ScenarioType';

const mocks = vi.hoisted(() => ({ drawer: vi.fn() }));

vi.mock('../../../../../admin/components/scenarios/launch/ScenarioLaunchCheckDrawer', () => ({
  default: (props: { scenario: unknown }) => {
    mocks.drawer(props.scenario);
    return <div role="dialog" />;
  },
}));
vi.mock('../../../../../admin/components/scenarios/launch/useOpenLaunchedSimulation', () => ({ default: () => vi.fn() }));

describe('ScenarioLaunchButton', () => {
  afterEach(() => {
    cleanup();
    vi.clearAllMocks();
  });

  it('given_aClick_should_openTheLaunchCheckOfTheScenario', () => {
    // Arrange
    const scenario: LaunchTarget = {
      scenarioId: 'phishing',
      name: 'Phishing',
      type: SCENARIO_TYPE_TIME_BASED,
      isAwaitingApproval: true,
    };
    render(<ScenarioLaunchButton scenario={scenario} label="Launch simulation now" />);

    // Act
    fireEvent.click(screen.getByRole('button', { name: 'Launch simulation now' }));

    // Assert
    expect(screen.getByRole('dialog')).toBeTruthy();
    expect(mocks.drawer).toHaveBeenCalledWith(scenario);
  });
});
