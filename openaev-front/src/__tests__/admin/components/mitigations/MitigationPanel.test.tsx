import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { type Vendor } from '../../../../admin/components/mitigations/mitigationUtils';
import { type MitigationOutput } from '../../../../utils/api-types';

vi.mock('../../../../components/i18n', () => ({ useFormatter: () => ({ t: (key: string) => key }) }));
vi.mock('../../../../utils/hooks/useEnterpriseEdition', () => ({ default: () => ({ isValidated: true }) }));
vi.mock('../../../../store', () => ({
  useHelper: () => ({
    attackPatternsMap: {
      known: {
        attack_pattern_id: 'known',
        attack_pattern_external_id: 'T1033',
        attack_pattern_name: 'System Owner/User Discovery',
      },
    },
  }),
}));

const { default: MitigationPanel } = await import('../../../../admin/components/mitigations/MitigationPanel');

const SIGMA_RULE: MitigationOutput = {
  mitigation_id: 'sigma',
  mitigation_name: 'Whoami execution',
  mitigation_type: 'COLLECTOR',
  mitigation_source: 'Sigma',
  mitigation_attack_patterns: ['known', 'not-loaded'],
  mitigation_content: {},
  mitigation_updated_at: '2026-12-01T00:00:00Z',
};

const renderPanel = (vendors: Vendor[], mitigations: MitigationOutput[] = []) => render(
  <ThemeProvider theme={createTheme()}>
    <TooltipProvider>
      <MitigationPanel mitigations={mitigations} vendors={vendors} />
    </TooltipProvider>
  </ThemeProvider>,
);

describe('MitigationPanel', () => {
  afterEach(cleanup);

  it.each([
    ['its type when it is known', 'SIEM', 1],
    ['no type when only an old detection rule names it', undefined, 0],
  ] as const)('given a vendor should show %s', (_, type, shown) => {
    // Act
    renderPanel([{
      asset_id: 'vendor',
      asset_name: 'Splunk',
      security_platform_type: type,
    }]);

    // Assert
    expect(screen.getByRole('heading', { name: 'Splunk' })).toBeTruthy();
    expect(screen.queryAllByText('SIEM')).toHaveLength(shown);
  });

  it('given a collector mitigation should show its known techniques', () => {
    // Arrange
    renderPanel([], [SIGMA_RULE]);

    // Act
    const generic = screen.getByRole('tab', { name: 'Generic' });
    fireEvent.mouseDown(generic);
    fireEvent.click(generic);

    // Assert
    expect(screen.getByText('[T1033] System Owner/User Discovery')).toBeTruthy();
    expect(screen.queryByText(/undefined/)).toBeNull();
  });
});
