import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';

import NewTargetListItem from '../../../../../admin/components/atomic_testings/atomic_testing/NewTargetListItem';
import type { InjectTarget } from '../../../../../utils/api-types';

vi.mock('../../../../../components/xtm/XtmOnePivot', () => ({
  XtmOneRowMark: ({ kind, objectKey, sourceUrl }: {
    kind: string;
    objectKey?: string;
    sourceUrl?: string;
  }) => <span data-testid="xtm-one-mark" data-kind={kind} data-key={objectKey} data-source={sourceUrl} />,
}));
vi.mock('../../../../../components/xtm/XtmPivot', () => ({
  OpenCtiRowMark: ({ kind, objectKey, sourceUrl }: {
    kind: string;
    objectKey?: string;
    sourceUrl?: string;
  }) => <span data-testid="opencti-mark" data-kind={kind} data-key={objectKey} data-source={sourceUrl} />,
}));
vi.mock('../../../../../components/xtm/XtmOpenCrq', () => ({
  OpenCrqRowMark: ({ kind, objectKey, sourceUrl }: {
    kind: string;
    objectKey?: string;
    sourceUrl?: string;
  }) => <span data-testid="opencrq-mark" data-kind={kind} data-key={objectKey} data-source={sourceUrl} />,
}));
vi.mock('../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (s: string) => s }) }));
vi.mock('../../../../../utils/utils', () => ({ useIsFeatureEnabled: () => false }));
vi.mock('../../../../../admin/components/atomic_testings/atomic_testing/NewAtomicTestingResult', () => ({ default: () => null }));
vi.mock('../../../../../admin/components/atomic_testings/atomic_testing/TargetIcon', () => ({ default: () => null }));

const renderItem = (target: InjectTarget) => render(
  <MemoryRouter>
    <ThemeProvider theme={createTheme()}>
      <TooltipProvider>
        <NewTargetListItem target={target} onClick={() => {}} />
      </TooltipProvider>
    </ThemeProvider>
  </MemoryRouter>,
);

const MARK_TEST_IDS = ['xtm-one-mark', 'opencti-mark', 'opencrq-mark'];

describe('NewTargetListItem', () => {
  afterEach(cleanup);

  it('given an asset target, should key the XTM One, OpenCTI and OpenCRQ marks by its hostname with its source link', () => {
    // Arrange
    const asset = {
      target_id: 'asset-1',
      target_name: 'Front web server',
      target_hostname: 'srv-web-01',
      target_external_reference: 'https://cmdb.example.com/assets/srv-web-01',
      target_type: 'ASSETS',
    } as InjectTarget;

    // Act
    renderItem(asset);

    // Assert
    MARK_TEST_IDS.forEach((testId) => {
      const mark = screen.getByTestId(testId);
      expect(mark.getAttribute('data-kind')).toBe('assets');
      expect(mark.getAttribute('data-key')).toBe('srv-web-01');
      expect(mark.getAttribute('data-source')).toBe('https://cmdb.example.com/assets/srv-web-01');
    });
  });

  it('given an asset target without hostname, should not key the marks by its name', () => {
    // Arrange
    const asset = {
      target_id: 'asset-2',
      target_name: 'srv-02',
      target_type: 'ASSETS',
    } as InjectTarget;

    // Act
    renderItem(asset);

    // Assert
    MARK_TEST_IDS.forEach((testId) => {
      expect(screen.getByTestId(testId).getAttribute('data-key')).toBeNull();
    });
  });

  it('given a team target, should carry no mark', () => {
    // Arrange
    const team = {
      target_id: 'team-1',
      target_name: 'Blue team',
      target_type: 'TEAMS',
    } as InjectTarget;

    // Act
    renderItem(team);

    // Assert
    MARK_TEST_IDS.forEach((testId) => {
      expect(screen.queryByTestId(testId)).toBeNull();
    });
  });
});
