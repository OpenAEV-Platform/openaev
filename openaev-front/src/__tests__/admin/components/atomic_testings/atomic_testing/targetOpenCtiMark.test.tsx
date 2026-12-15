import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, render, screen } from '@testing-library/react';
import { type ReactElement } from 'react';
import { MemoryRouter } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';

import NewTargetListItem from '../../../../../admin/components/atomic_testings/atomic_testing/NewTargetListItem';
import TargetResultsHeader from '../../../../../admin/components/atomic_testings/atomic_testing/target_result/TargetResultsHeader';
import type { InjectTarget } from '../../../../../utils/api-types';

// The asset's OpenCTI counterpart lives on the asset line (the target row and the selected-target
// header), never on an expectation card (Sam, 15 Dec 2026).
vi.mock('../../../../../components/xtm/XtmPivot', () => ({
  OpenCtiRowMark: ({ kind, objectKey }: {
    kind: string;
    objectKey: string;
  }) => <span data-testid="opencti-mark" data-kind={kind} data-key={objectKey} />,
}));
vi.mock('../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (s: string) => s }) }));
vi.mock('../../../../../utils/utils', () => ({ useIsFeatureEnabled: () => false }));
vi.mock('../../../../../admin/components/atomic_testings/atomic_testing/NewAtomicTestingResult', () => ({ default: () => null }));
vi.mock('../../../../../admin/components/atomic_testings/atomic_testing/TargetIcon', () => ({ default: () => null }));

const renderIn = (element: ReactElement) => render(
  <MemoryRouter>
    <ThemeProvider theme={createTheme()}><TooltipProvider>{element}</TooltipProvider></ThemeProvider>
  </MemoryRouter>,
);

const asset = {
  target_id: 'asset-1',
  target_name: 'srv-01',
  target_type: 'ASSETS',
} as InjectTarget;
const team = {
  target_id: 'team-1',
  target_name: 'Blue team',
  target_type: 'TEAMS',
} as InjectTarget;

describe('OpenCTI mark on the asset line', () => {
  afterEach(cleanup);

  it('given an asset target, the target row should carry the asset mark keyed by its name', () => {
    renderIn(<NewTargetListItem target={asset} onClick={() => {}} />);
    const mark = screen.getByTestId('opencti-mark');
    expect(mark.getAttribute('data-kind')).toBe('assets');
    expect(mark.getAttribute('data-key')).toBe('srv-01');
  });

  it('given a team target, the target row should carry no OpenCTI mark', () => {
    renderIn(<NewTargetListItem target={team} onClick={() => {}} />);
    expect(screen.queryByTestId('opencti-mark')).toBeNull();
  });

  it('given an asset target, the target header should carry the asset mark keyed by its name', () => {
    renderIn(<TargetResultsHeader target={asset} />);
    const mark = screen.getByTestId('opencti-mark');
    expect(mark.getAttribute('data-kind')).toBe('assets');
    expect(mark.getAttribute('data-key')).toBe('srv-01');
  });

  it('given a team target, the target header should carry no OpenCTI mark', () => {
    renderIn(<TargetResultsHeader target={team} />);
    expect(screen.queryByTestId('opencti-mark')).toBeNull();
  });
});
