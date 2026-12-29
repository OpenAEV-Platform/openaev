import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import AtomicTestingRemediation from '../../../../../admin/components/atomic_testings/atomic_testing/AtomicTestingRemediation';
import { InjectResultOverviewOutputContext } from '../../../../../admin/components/atomic_testings/InjectResultOverviewOutputContext';
import { type InjectResultOverviewOutput } from '../../../../../utils/api-types';

const license = vi.hoisted(() => ({ validated: true }));

vi.mock('../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (s: string) => s }) }));
vi.mock('../../../../../utils/hooks/useEnterpriseEdition', () => ({
  default: () => ({
    isValidated: license.validated,
    openDialog: () => undefined,
  }),
}));

const renderPage = (overview: Partial<InjectResultOverviewOutput>) => render(
  <MemoryRouter>
    <ThemeProvider theme={createTheme()}>
      <TooltipProvider>
        <InjectResultOverviewOutputContext.Provider value={{
          injectResultOverviewOutput: overview as InjectResultOverviewOutput,
          updateInjectResultOverviewOutput: () => undefined,
        }}
        >
          <AtomicTestingRemediation />
        </InjectResultOverviewOutputContext.Provider>
      </TooltipProvider>
    </ThemeProvider>
  </MemoryRouter>,
);

describe('AtomicTestingRemediation', () => {
  beforeEach(() => {
    license.validated = true;
  });
  afterEach(cleanup);

  // The backend hides the remediation without a license: the page must not say there is none.
  it('given no license should show the Enterprise Edition message only, without the empty state or the link', () => {
    // Arrange
    license.validated = false;

    // Act
    renderPage({ inject_injector_contract: { injector_contract_id: 'action-1' } as InjectResultOverviewOutput['inject_injector_contract'] });

    // Assert
    expect(screen.getByText('This feature requires an Enterprise Edition license.')).toBeTruthy();
    expect(screen.queryByText('No remediation was written for this action yet.')).toBeNull();
    expect(screen.queryByRole('link', { name: 'Open in Threat Arsenal' })).toBeNull();
  });

  it('given a license and no remediation should show the empty state', () => {
    // Act
    renderPage({ inject_injector_contract: { injector_contract_id: 'action-1' } as InjectResultOverviewOutput['inject_injector_contract'] });

    // Assert
    expect(screen.getByText('No remediation was written for this action yet.')).toBeTruthy();
  });

  it('given an action should link to the edit of its remediation in the Threat Arsenal', () => {
    // Act
    renderPage({ inject_injector_contract: { injector_contract_id: 'action 1' } as InjectResultOverviewOutput['inject_injector_contract'] });

    // Assert
    expect(screen.getByRole('link', { name: 'Open in Threat Arsenal' }).getAttribute('href')).toContain('?action=action%201&tab=remediation');
  });
});
