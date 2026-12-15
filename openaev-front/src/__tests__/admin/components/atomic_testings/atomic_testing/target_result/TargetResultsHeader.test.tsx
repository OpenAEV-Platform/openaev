import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';

import TargetResultsHeader from '../../../../../../admin/components/atomic_testings/atomic_testing/target_result/TargetResultsHeader';
import type { InjectTarget } from '../../../../../../utils/api-types';

vi.mock('../../../../../../components/xtm/XtmPivot', () => ({
  OpenCtiRowMark: ({ kind, objectKey }: {
    kind: string;
    objectKey: string;
  }) => <span data-testid="opencti-mark" data-kind={kind} data-key={objectKey} />,
}));
vi.mock('../../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (s: string) => s }) }));
vi.mock('../../../../../../utils/utils', () => ({ useIsFeatureEnabled: () => false }));
vi.mock('../../../../../../admin/components/atomic_testings/atomic_testing/TargetIcon', () => ({ default: () => null }));

const renderHeader = (target: InjectTarget) => render(
  <MemoryRouter>
    <ThemeProvider theme={createTheme()}>
      <TooltipProvider>
        <TargetResultsHeader target={target} />
      </TooltipProvider>
    </ThemeProvider>
  </MemoryRouter>,
);

describe('TargetResultsHeader', () => {
  afterEach(cleanup);

  it('given an asset target, should carry the OpenCTI asset mark keyed by its name', () => {
    // Arrange
    const asset = {
      target_id: 'asset-1',
      target_name: 'srv-01',
      target_type: 'ASSETS',
    } as InjectTarget;

    // Act
    renderHeader(asset);

    // Assert
    const mark = screen.getByTestId('opencti-mark');
    expect(mark.getAttribute('data-kind')).toBe('assets');
    expect(mark.getAttribute('data-key')).toBe('srv-01');
  });

  it('given a team target, should carry no OpenCTI mark', () => {
    // Arrange
    const team = {
      target_id: 'team-1',
      target_name: 'Blue team',
      target_type: 'TEAMS',
    } as InjectTarget;

    // Act
    renderHeader(team);

    // Assert
    expect(screen.queryByTestId('opencti-mark')).toBeNull();
  });
});
