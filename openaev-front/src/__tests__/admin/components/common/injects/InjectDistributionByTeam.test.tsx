import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, render } from '@testing-library/react';
import { type ReactNode } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { type InjectExpectationOutput, type TeamOutput } from '../../../../../utils/api-types';

const { mockChart, mockSamplePreview, mockHelperState } = vi.hoisted(() => ({
  mockChart: vi.fn(),
  mockSamplePreview: vi.fn(),
  mockHelperState: {
    teams: [] as TeamOutput[],
    injectExpectations: [] as InjectExpectationOutput[],
  },
}));

vi.mock('../../../../../components/Chart', () => ({
  default: (props: unknown) => {
    mockChart(props);
    return null;
  },
}));

vi.mock('../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (value: string) => value }) }));

vi.mock('../../../../../store', () => ({
  useHelper: (selector: (helper: unknown) => unknown) => selector({
    getExerciseTeams: () => mockHelperState.teams,
    getExerciseInjectExpectations: () => mockHelperState.injectExpectations,
  }),
}));

vi.mock('../../../../../utils/hooks', () => ({ useAppDispatch: () => vi.fn() }));

vi.mock('../../../../../utils/hooks/useDataLoader', () => ({ default: () => {} }));

vi.mock('../../../../../admin/components/workspaces/custom_dashboards/widgets/viz/sample/SamplePreview', () => ({
  default: ({ active, children }: {
    active: boolean;
    children: ReactNode;
  }) => {
    mockSamplePreview(active);
    return <>{children}</>;
  },
}));

import InjectDistributionByTeam from '../../../../../admin/components/common/injects/InjectDistributionByTeam';

const team = (id: string, name: string) => ({
  team_id: id,
  team_name: name,
  team_exercises: ['exercise-1'],
  team_scenarios: [],
  team_updated_at: '2026-01-01T00:00:00Z',
  team_users: [],
} as unknown as TeamOutput);

const expectation = (overrides: Partial<InjectExpectationOutput>): InjectExpectationOutput => ({
  inject_expectation_id: 'expectation',
  inject_expectation_type: 'MANUAL',
  inject_expectation_expected_score: 100,
  inject_expiration_time: 3600,
  inject_expectation_group: false,
  inject_expectation_user: null,
  ...overrides,
} as unknown as InjectExpectationOutput);

describe('InjectDistributionByTeam', () => {
  afterEach(() => {
    cleanup();
    mockChart.mockClear();
    mockSamplePreview.mockClear();
  });

  it('given simulation teams without expected score fields, should draw one bar per team with the expected score of its team expectations (#10057)', () => {
    // Arrange: the simulation teams route returns TeamOutput, without any score field
    mockHelperState.teams = [team('team-1', 'Blue team'), team('team-2', 'SOC')];
    mockHelperState.injectExpectations = [
      expectation({
        inject_expectation_team: 'team-1',
        inject_expectation_expected_score: 100,
      }),
      // A player expectation rolls up into its team expectation: not counted twice
      expectation({
        inject_expectation_team: 'team-1',
        inject_expectation_user: 'user-1',
        inject_expectation_expected_score: 100,
      }),
      expectation({
        inject_expectation_team: 'team-2',
        inject_expectation_expected_score: 200,
      }),
      expectation({
        inject_expectation_team: 'team-2',
        inject_expectation_expected_score: 100,
      }),
    ];

    // Act
    render(
      <ThemeProvider theme={createTheme()}>
        <InjectDistributionByTeam exerciseId="exercise-1" />
      </ThemeProvider>,
    );

    // Assert
    const { series } = mockChart.mock.lastCall?.[0] as {
      series: {
        data: {
          x: string;
          y: number;
        }[];
      }[];
    };
    expect(series[0].data.map(({ x, y }) => ({
      x,
      y,
    }))).toEqual([
      {
        x: 'SOC',
        y: 300,
      },
      {
        x: 'Blue team',
        y: 100,
      },
    ]);
    expect(mockSamplePreview).toHaveBeenLastCalledWith(false);
  });

  it('given simulation teams without any expectation yet, should render the sample preview instead of empty bars', () => {
    // Arrange: simulation not started, no expectation created
    mockHelperState.teams = [team('team-1', 'Blue team'), team('team-2', 'SOC')];
    mockHelperState.injectExpectations = [];

    // Act
    render(
      <ThemeProvider theme={createTheme()}>
        <InjectDistributionByTeam exerciseId="exercise-1" />
      </ThemeProvider>,
    );

    // Assert
    expect(mockSamplePreview).toHaveBeenLastCalledWith(true);
  });
});
