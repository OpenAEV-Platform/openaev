import { TooltipProvider } from '@filigran/design-system';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { useState } from 'react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';

const mocks = vi.hoisted(() => ({
  launchScenario: vi.fn(),
  scenario: {} as Record<string, unknown>,
}));

// A real hook, so a flag read outside render fails the way it does in the browser.
vi.mock('../../../../../store', async () => {
  const { useRef } = await import('react');
  const helper: Record<string, () => unknown> = {
    getScenario: () => ({
      scenario_id: 'chained',
      scenario_name: 'Chained',
      scenario_workflow_id: 'workflow',
      ...mocks.scenario,
    }),
    getPlatformSettings: () => ({ enabled_dev_features: [] }),
    logged: () => ({}),
    getWorkflowConfiguration: () => undefined,
  };
  return {
    useHelper: <T,>(selector: (stub: Record<string, () => unknown>) => T): T => {
      useRef(null);
      return selector(new Proxy(helper, { get: (target, key: string) => target[key] ?? (() => []) }));
    },
  };
});
vi.mock('../../../../../components/i18n', () => ({
  useFormatter: () => ({
    t: (key: string) => key,
    locale: 'en',
    fld: (date: string) => date,
  }),
}));
vi.mock('../../../../../actions/scenarios/scenario-actions', () => ({
  dismissScenarioExpectationsDrift: vi.fn(),
  fetchScenario: vi.fn(),
  fetchScenarioExpectationsDrift: vi.fn().mockResolvedValue(null),
  fetchScenarioTeams: vi.fn(),
  launchScenario: mocks.launchScenario,
  realignScenarioExpectations: vi.fn(),
  searchScenarioHealthcheks: vi.fn().mockResolvedValue({ data: [] }),
  updateScenarioRecurrence: vi.fn(),
  fetchScenarioLaunchCheck: vi.fn().mockResolvedValue({
    launch_check_injects: [],
    launch_check_missing_requirements: [],
    launch_check_revoked_injects: [],
  }),
}));
vi.mock('../../../../../actions/chaining/chaining-actions', () => ({ fetchSteps: vi.fn().mockResolvedValue({ data: [] }) }));
vi.mock('../../../../../utils/hooks', () => ({ useAppDispatch: () => vi.fn() }));
vi.mock('../../../../../utils/hooks/useAuth', () => ({ default: () => ({ settings: {} }) }));
vi.mock('../../../../../utils/hooks/useDataLoader', () => ({ default: () => undefined }));
vi.mock('../../../../../utils/hooks/useEnterpriseEdition', () => ({
  default: () => ({
    isValidated: true,
    openDialog: vi.fn(),
    setEEFeatureDetectedInfo: vi.fn(),
  }),
}));
vi.mock('../../../../../utils/permissions/useScenarioPermissions', () => ({
  default: () => ({
    canLaunch: true,
    canManage: true,
    canDelete: true,
  }),
}));
vi.mock('../../../../../admin/components/scenarios/launch/useOpenLaunchedSimulation', () => ({ default: () => vi.fn() }));
vi.mock('../../../../../admin/components/scenarios/scenario/ScenarioPopover', () => ({ default: () => null }));
vi.mock('../../../../../admin/components/scenarios/scenario/ScenarioConfiguration', () => ({ default: () => null }));
vi.mock('../../../../../admin/components/autonomous/AutonomousRunConfigDrawer', () => ({ default: () => null }));
vi.mock('../../../../../admin/components/common/injects/expectations/ExpectationsDriftIndicator', () => ({ default: () => null }));
vi.mock('../../../../../admin/components/graph/ExploreInGraphButton', () => ({ default: () => null }));
vi.mock('../../../../../admin/components/profile/triggers/TriggerSubscribeButton', () => ({ default: () => null }));
vi.mock('../../../../../admin/components/reporting/EntityReportsPanel', () => ({ default: () => null }));

const { default: ScenarioHeader } = await import('../../../../../admin/components/scenarios/scenario/ScenarioHeader');

const Header = () => {
  const [open, setOpen] = useState(false);
  return <ScenarioHeader openInstantiateSimulationAndStart={open} setOpenInstantiateSimulationAndStart={setOpen} />;
};

const renderHeader = (scenario: Record<string, unknown> = {}) => {
  mocks.scenario = scenario;
  mocks.launchScenario.mockResolvedValue({ simulation_id: 'simulation' });
  return render(
    <TooltipProvider>
      <MemoryRouter initialEntries={['/admin/scenarios/chained']}>
        <Routes>
          <Route path="/admin/scenarios/:scenarioId" element={<Header />} />
        </Routes>
      </MemoryRouter>
    </TooltipProvider>,
  );
};

describe('ScenarioHeader normal launch of a chained scenario', () => {
  afterEach(() => {
    cleanup();
    vi.clearAllMocks();
  });

  it('opens the launch check and starts the simulation', async () => {
    // Arrange
    renderHeader();

    // Act
    fireEvent.click(screen.getByRole('button', { name: 'Normal' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Launch now' }));

    // Assert
    expect(mocks.launchScenario).toHaveBeenCalledWith('chained', expect.anything(), false);
  });
});

describe('ScenarioHeader status of a scheduled scenario', () => {
  afterEach(() => {
    cleanup();
    vi.clearAllMocks();
  });

  const scheduled = {
    scenario_recurrence: '0 0 8 * * *',
    scenario_scheduled_by: 'connector',
    scenario_scheduled_by_user: {
      user_id: 'connector',
      user_name: 'OpenCTI connector',
    },
  };

  it('shows a waiting scenario as awaiting approval, without its scheduler', () => {
    // Arrange + Act
    renderHeader({
      ...scheduled,
      scenario_awaiting_approval: true,
    });

    // Assert
    expect(screen.getByText('Awaiting approval')).toBeTruthy();
    expect(screen.queryByText('Scheduled by OpenCTI connector')).toBeNull();
  });

  it('shows the scheduler of a scenario that is not waiting', () => {
    // Arrange + Act
    renderHeader({
      ...scheduled,
      scenario_awaiting_approval: false,
    });

    // Assert
    expect(screen.queryByText('Awaiting approval')).toBeNull();
    expect(screen.getByText('Scheduled by OpenCTI connector')).toBeTruthy();
  });

  it('shows an approved scenario without schedule as not planned, as the list does', () => {
    // Arrange + Act
    renderHeader({ scenario_awaiting_approval: false });

    // Assert
    expect(screen.getByText('Not planned')).toBeTruthy();
  });

  it('hides the scheduler of a scenario whose schedule was stopped', () => {
    // Arrange + Act
    renderHeader({
      ...scheduled,
      scenario_recurrence: undefined,
      scenario_awaiting_approval: false,
    });

    // Assert
    expect(screen.getByText('Not planned')).toBeTruthy();
    expect(screen.queryByText('Scheduled by OpenCTI connector')).toBeNull();
  });
});
