import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import RemediationView from '../../../../admin/components/remediations/RemediationView';
import { type ThreatArsenalRemediationOutput } from '../../../../utils/api-types';

vi.mock('../../../../components/i18n', () => ({ useFormatter: () => ({ t: (s: string) => s }) }));

const aRemediation = (overrides: Partial<ThreatArsenalRemediationOutput> = {}): ThreatArsenalRemediationOutput => ({
  threat_arsenal_remediation_id: 'remediation-1',
  threat_arsenal_remediation_author: 'HUMAN',
  threat_arsenal_remediation_updated_at: '2026-12-01T00:00:00Z',
  threat_arsenal_remediation_patch_status: 'PATCH',
  threat_arsenal_remediation_base_criticality: 'HIGH',
  threat_arsenal_remediation_title: 'Disable RC4 for Kerberos',
  threat_arsenal_remediation_steps: [],
  threat_arsenal_remediation_prerequisites: [],
  threat_arsenal_remediation_references: [],
  ...overrides,
});

const renderView = (remediation: ThreatArsenalRemediationOutput) => render(
  <ThemeProvider theme={createTheme()}><RemediationView remediation={remediation} /></ThemeProvider>,
);

describe('RemediationView', () => {
  afterEach(cleanup);

  it('given a patch should ask to verify it before applying', () => {
    // Act
    renderView(aRemediation());

    // Assert
    expect(screen.getByRole('heading', { name: 'Disable RC4 for Kerberos' })).toBeTruthy();
    expect(screen.getByText('Verify this remediation against your environment before applying it.')).toBeTruthy();
    expect(screen.queryByText('There is no patch or fix for this action.')).toBeNull();
  });

  it('given no patch should show why', () => {
    // Act
    renderView(aRemediation({
      threat_arsenal_remediation_patch_status: 'NO_PATCH',
      threat_arsenal_remediation_no_patch_reason: 'Kerberos works this way by design',
    }));

    // Assert
    expect(screen.getByText('There is no patch or fix for this action.')).toBeTruthy();
    expect(screen.getByText('Kerberos works this way by design')).toBeTruthy();
  });

  it('given an outdated remediation should warn that the action changed', () => {
    // Act
    renderView(aRemediation({ threat_arsenal_remediation_author: 'OUTDATED' }));

    // Assert
    expect(screen.getByText('The action changed after this remediation was written.')).toBeTruthy();
  });

  it('given an unknown criticality should not show it', () => {
    // Act
    renderView(aRemediation({ threat_arsenal_remediation_base_criticality: 'UNKNOWN' }));

    // Assert
    expect(screen.queryByText(/Criticality/)).toBeNull();
  });
});
