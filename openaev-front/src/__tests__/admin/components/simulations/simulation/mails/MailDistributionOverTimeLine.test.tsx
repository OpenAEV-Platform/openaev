import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, render } from '@testing-library/react';
import { type ReactNode } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { type Communication, type Inject, type Team } from '../../../../../../utils/api-types';

const { mockChart, mockSamplePreview, mockHelperState } = vi.hoisted(() => ({
  mockChart: vi.fn(),
  mockSamplePreview: vi.fn(),
  mockHelperState: {
    teams: [] as Team[],
    injects: [] as Inject[],
    communications: [] as Communication[],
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
    getExerciseInjects: () => mockHelperState.injects,
    getExerciseCommunications: () => mockHelperState.communications,
  }),
}));

vi.mock('../../../../../../utils/hooks', () => ({ useAppDispatch: () => vi.fn() }));

vi.mock('../../../../../../utils/hooks/useDataLoader', () => ({ default: () => {} }));

vi.mock('../../../../../../admin/components/workspaces/custom_dashboards/widgets/viz/sample/SamplePreview', () => ({
  default: ({ active, children }: {
    active: boolean;
    children: ReactNode;
  }) => {
    mockSamplePreview(active);
    return <>{children}</>;
  },
}));

import MailDistributionOverTimeLine from '../../../../../../admin/components/simulations/simulation/mails/MailDistributionOverTimeLine';

const team = (id: string, name: string) => ({
  team_id: id,
  team_name: name,
  team_exercises: ['exercise-1'],
} as unknown as Team);

const inject = (id: string, teams: string[], allTeams = false) => ({
  inject_id: id,
  inject_exercise: 'exercise-1',
  inject_teams: teams,
  inject_all_teams: allTeams,
} as unknown as Inject);

const communication = (id: string, injectId: string, receivedAt: string) => ({
  communication_id: id,
  communication_inject: injectId,
  communication_exercise: 'exercise-1',
  communication_received_at: receivedAt,
} as unknown as Communication);

describe('MailDistributionOverTimeLine', () => {
  afterEach(() => {
    cleanup();
    mockChart.mockClear();
    mockSamplePreview.mockClear();
  });

  it('given simulation teams without communications, should draw the cumulative mails of the injects that target each team (#10056)', () => {
    // Arrange: the simulation teams route returns no team_communications
    mockHelperState.teams = [team('team-1', 'Blue team'), team('team-2', 'SOC')];
    mockHelperState.injects = [inject('inject-1', ['team-1']), inject('inject-2', [], true)];
    mockHelperState.communications = [
      communication('mail-1', 'inject-1', '2026-01-01T12:00:00Z'),
      communication('mail-2', 'inject-1', '2026-01-01T10:00:00Z'),
      communication('mail-3', 'inject-2', '2026-01-01T11:00:00Z'),
    ];

    // Act
    render(
      <ThemeProvider theme={createTheme()}>
        <MailDistributionOverTimeLine exerciseId="exercise-1" />
      </ThemeProvider>,
    );

    // Assert
    const { series } = mockChart.mock.lastCall?.[0] as {
      series: {
        name: string;
        data: {
          x: string;
          y: number;
        }[];
      }[];
    };
    expect(series.map(({ name, data }) => ({
      name,
      data,
    }))).toEqual([
      {
        name: 'Blue team',
        data: [
          {
            x: '2026-01-01T10:00:00Z',
            y: 1,
          },
          {
            x: '2026-01-01T11:00:00Z',
            y: 2,
          },
          {
            x: '2026-01-01T12:00:00Z',
            y: 3,
          },
        ],
      },
      {
        name: 'SOC',
        data: [
          {
            x: '2026-01-01T11:00:00Z',
            y: 1,
          },
        ],
      },
    ]);
    expect(mockSamplePreview).not.toHaveBeenCalled();
  });
});
