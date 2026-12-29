import { TooltipProvider } from '@filigran/design-system';
import { cleanup, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import AtomicTestingTabs from '../../../../../admin/components/atomic_testings/atomic_testing/AtomicTestingTabs';
import { type InjectResultOverviewOutput } from '../../../../../utils/api-types';

const remediationEnabled = vi.hoisted(() => ({ value: true }));

vi.mock('../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (s: string) => s }) }));
vi.mock('../../../../../utils/utils', () => ({ useIsFeatureEnabled: () => remediationEnabled.value }));
vi.mock('../../../../../utils/hooks/useEnterpriseEdition', () => ({ default: () => ({ isValidated: true }) }));
vi.mock('../../../../../admin/components/atomic_testings/atomic_testing/useEnterpriseTabClick', () => ({ default: () => () => undefined }));

const anInject = (overrides: Partial<InjectResultOverviewOutput>) => ({
  inject_id: 'inject-1',
  ...overrides,
}) as InjectResultOverviewOutput;

const renderTabs = (inject: InjectResultOverviewOutput) => render(
  <MemoryRouter>
    <TooltipProvider>
      <AtomicTestingTabs injectResultOverview={inject} />
    </TooltipProvider>
  </MemoryRouter>,
);

describe('AtomicTestingTabs', () => {
  beforeEach(() => {
    remediationEnabled.value = true;
  });
  afterEach(cleanup);

  // Every action has a remediation: the tab does not depend on the kind of action.
  it('given an email should show the Remediation tab but not the Findings tab', () => {
    // Act
    renderTabs(anInject({ inject_type: 'openaev_email' }));

    // Assert
    expect(screen.getByRole('tab', { name: 'Remediation' })).toBeTruthy();
    expect(screen.queryByRole('tab', { name: 'Findings' })).toBeNull();
  });

  it('given a scan injector should show the Remediation and Findings tabs', () => {
    // Act
    renderTabs(anInject({ inject_type: 'openaev_nmap' }));

    // Assert
    expect(screen.getByRole('tab', { name: 'Remediation' })).toBeTruthy();
    expect(screen.getByRole('tab', { name: 'Findings' })).toBeTruthy();
  });

  it('given the remediation feature off should not show the Remediation tab', () => {
    // Arrange
    remediationEnabled.value = false;

    // Act
    renderTabs(anInject({ inject_type: 'openaev_email' }));

    // Assert
    expect(screen.queryByRole('tab', { name: 'Remediation' })).toBeNull();
  });
});
