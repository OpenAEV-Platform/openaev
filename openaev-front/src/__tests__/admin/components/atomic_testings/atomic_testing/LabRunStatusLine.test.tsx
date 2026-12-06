import '@testing-library/jest-dom/vitest';

import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import LabRunStatusLine from '../../../../../admin/components/atomic_testings/atomic_testing/LabRunStatusLine';
import { type LabRunOutput } from '../../../../../utils/api-types';

vi.mock('../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (message: string) => message }) }));

const labRun = (mode: LabRunOutput['lab_run_mode']): LabRunOutput => ({
  lab_run_id: 'run-1',
  lab_run_mode: mode,
  lab_run_status: 'CREATING',
  lab_run_inject: 'copy-1',
  lab_run_vms: [],
});

describe('Lab run line under the title of its copy', () => {
  afterEach(cleanup);

  it.each([
    {
      mode: 'DISPOSABLE_VMS' as const,
      label: 'Dry run',
    },
    {
      mode: 'LAB_VMS' as const,
      label: 'Lab run',
    },
  ])('names the run: $mode', ({ mode, label }) => {
    // Act
    render(<LabRunStatusLine labRun={labRun(mode)} inProgress={false} />);

    // Assert
    expect(screen.getByText(label)).toBeInTheDocument();
  });

  it.each([
    {
      inProgress: true,
      spinners: 1,
    },
    {
      inProgress: false,
      spinners: 0,
    },
  ])('spins until the copy has executed: in progress $inProgress', ({ inProgress, spinners }) => {
    // Act
    render(<LabRunStatusLine labRun={labRun('DISPOSABLE_VMS')} inProgress={inProgress} />);

    // Assert
    expect(screen.queryAllByRole('status')).toHaveLength(spinners);
  });
});
