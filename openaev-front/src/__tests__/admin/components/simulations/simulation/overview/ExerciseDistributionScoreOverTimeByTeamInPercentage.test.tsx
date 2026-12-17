import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, render } from '@testing-library/react';
import { type ReactNode } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { type InjectExpectationOutput, type TeamOutput } from '../../../../../../utils/api-types';

const { mockChart, mockHelperState } = vi.hoisted(() => ({
  mockChart: vi.fn(),
  mockHelperState: {
    teams: [] as TeamOutput[],
    injectExpectations: [] as InjectExpectationOutput[],
  },
}));

vi.mock('../../../../../../components/Chart', () => ({
  default: (props: unknown) => {
    mockChart(props);
    return null;
  },
}));

vi.mock('../../../../../../components/i18n', () => ({ useFormatter: () => ({ nsdt: (value: string) => value }) }));

vi.mock('../../../../../../store', () => ({
  useHelper: (selector: (helper: unknown) => unknown) => selector({
    getExerciseTeams: () => mockHelperState.teams,
    getExerciseInjectExpectations: () => mockHelperState.injectExpectations,
    getTeamsMap: () => Object.fromEntries(mockHelperState.teams.map(t => [t.team_id, t])),
  }),
}));

vi.mock('../../../../../../admin/components/workspaces/custom_dashboards/widgets/viz/sample/SamplePreview', () => ({ default: ({ children }: { children: ReactNode }) => <>{children}</> }));

import ExerciseDistributionScoreOverTimeByTeamInPercentage from '../../../../../../admin/components/simulations/simulation/overview/ExerciseDistributionScoreOverTimeByTeamInPercentage';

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

describe('ExerciseDistributionScoreOverTimeByTeamInPercentage', () => {
  afterEach(() => {
    cleanup();
    mockChart.mockClear();
  });

  it('given simulation teams without expected score fields, should divide each team score by the expected score of its team expectations (#10057)', () => {
    // Arrange: the simulation teams route returns TeamOutput, without any score field
    mockHelperState.teams = [team('team-1', 'Blue team')];
    mockHelperState.injectExpectations = [
      expectation({
        inject_expectation_team: 'team-1',
        inject_expectation_expected_score: 100,
        inject_expectation_score: 50,
        inject_expectation_updated_at: '2026-01-01T10:00:00Z',
      }),
      expectation({
        inject_expectation_team: 'team-1',
        inject_expectation_expected_score: 100,
        inject_expectation_score: 100,
        inject_expectation_updated_at: '2026-01-01T11:00:00Z',
      }),
      // Not evaluated yet: part of the expected score, not of the reached one
      expectation({
        inject_expectation_team: 'team-1',
        inject_expectation_expected_score: 200,
      }),
      // A player expectation rolls up into its team expectation: counted in neither total
      expectation({
        inject_expectation_team: 'team-1',
        inject_expectation_user: 'user-1',
        inject_expectation_expected_score: 100,
        inject_expectation_score: 100,
        inject_expectation_updated_at: '2026-01-01T10:30:00Z',
      }),
    ];

    // Act
    render(
      <ThemeProvider theme={createTheme()}>
        <ExerciseDistributionScoreOverTimeByTeamInPercentage exerciseId="exercise-1" />
      </ThemeProvider>,
    );

    // Assert: 50 / 400 then 150 / 400
    const { series } = mockChart.mock.lastCall?.[0] as {
      series: {
        name: string;
        data: { y: number }[];
      }[];
    };
    expect(series).toHaveLength(1);
    expect(series[0].name).toBe('Blue team');
    expect(series[0].data.map(({ y }) => y)).toEqual([13, 38]);
  });
});
