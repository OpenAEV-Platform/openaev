import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, render } from '@testing-library/react';
import { type ReactNode } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { type Communication, type Inject } from '../../../../../../utils/api-types';

const { mockChart, mockSamplePreview, mockHelperState } = vi.hoisted(() => ({
  mockChart: vi.fn(),
  mockSamplePreview: vi.fn(),
  mockHelperState: {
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

vi.mock('../../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (value: string) => value }) }));

vi.mock('../../../../../../store', () => ({
  useHelper: (selector: (helper: unknown) => unknown) => selector({
    getExerciseInjects: () => mockHelperState.injects,
    getExerciseCommunications: () => mockHelperState.communications,
    // A simulation id is not a scenario id: no scenario inject matches it
    getScenarioInjects: () => [],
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

import MailDistributionByInject from '../../../../../../admin/components/simulations/simulation/mails/MailDistributionByInject';

const inject = (id: string, title: string, communicationsNumber: number | null) => ({
  inject_id: id,
  inject_title: title,
  inject_exercise: 'exercise-1',
  inject_communications_number: communicationsNumber,
} as unknown as Inject);

const communications = (injectId: string, count: number) => Array.from({ length: count }, (_, index) => ({
  communication_id: `${injectId}-mail-${index}`,
  communication_inject: injectId,
  communication_exercise: 'exercise-1',
} as unknown as Communication));

const renderedBars = () => (mockChart.mock.lastCall?.[0] as {
  series: {
    data: {
      x: string;
      y: number;
    }[];
  }[];
}).series[0].data;

describe('MailDistributionByInject', () => {
  afterEach(() => {
    cleanup();
    mockChart.mockClear();
    mockSamplePreview.mockClear();
  });

  it('given simulation injects with mails, should draw one bar per inject with its number of mails (#10056)', () => {
    // Arrange
    mockHelperState.injects = [inject('inject-1', 'Phishing mail', 2), inject('inject-2', 'Ransom note', 5)];
    mockHelperState.communications = [...communications('inject-1', 2), ...communications('inject-2', 5)];

    // Act
    render(
      <ThemeProvider theme={createTheme()}>
        <MailDistributionByInject exerciseId="exercise-1" />
      </ThemeProvider>,
    );

    // Assert
    expect(renderedBars()).toEqual([
      {
        x: 'Ransom note',
        y: 5,
      },
      {
        x: 'Phishing mail',
        y: 2,
      },
    ]);
    expect(mockSamplePreview).not.toHaveBeenCalled();
  });

  it('given injects loaded without their number of mails, should count the simulation mails of each inject (#10056)', () => {
    // Arrange: the simple injects route leaves inject_communications_number empty and can overwrite the full injects
    mockHelperState.injects = [
      inject('inject-1', 'Phishing mail', null),
      inject('inject-2', 'Ransom note', null),
      inject('inject-3', 'Silent inject', null),
    ];
    mockHelperState.communications = [...communications('inject-1', 2), ...communications('inject-2', 1)];

    // Act
    render(
      <ThemeProvider theme={createTheme()}>
        <MailDistributionByInject exerciseId="exercise-1" />
      </ThemeProvider>,
    );

    // Assert
    expect(renderedBars()).toEqual([
      {
        x: 'Phishing mail',
        y: 2,
      },
      {
        x: 'Ransom note',
        y: 1,
      },
      {
        x: 'Silent inject',
        y: 0,
      },
    ]);
    expect(mockSamplePreview).not.toHaveBeenCalled();
  });

  it('given simulation injects without any mail, should preview sample data (#10056)', () => {
    // Arrange
    mockHelperState.injects = [inject('inject-1', 'Phishing mail', 0)];
    mockHelperState.communications = [];

    // Act
    render(
      <ThemeProvider theme={createTheme()}>
        <MailDistributionByInject exerciseId="exercise-1" />
      </ThemeProvider>,
    );

    // Assert
    expect(mockSamplePreview).toHaveBeenCalledWith(true);
  });
});
