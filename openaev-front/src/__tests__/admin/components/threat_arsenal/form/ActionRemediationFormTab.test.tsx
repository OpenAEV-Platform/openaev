import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { type ReactNode } from 'react';
import { FormProvider, useForm } from 'react-hook-form';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { deleteThreatArsenalActionRemediation } from '../../../../../actions/threat_arsenals/threatArsenal-actions';
import ActionRemediationFormTab from '../../../../../admin/components/threat_arsenal/form/ActionRemediationFormTab';
import { EMPTY_REMEDIATION } from '../../../../../admin/components/threat_arsenal/utils/actionFormValues';
import { type ThreatArsenalRemediationInput, type ThreatArsenalRemediationOutput } from '../../../../../utils/api-types';

vi.mock('../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (s: string) => s }) }));
vi.mock('../../../../../actions/threat_arsenals/threatArsenal-actions', () => ({ deleteThreatArsenalActionRemediation: vi.fn(() => Promise.resolve()) }));

const SAVED: ThreatArsenalRemediationOutput = {
  threat_arsenal_remediation_id: 'remediation-1',
  threat_arsenal_remediation_author: 'AI',
  threat_arsenal_remediation_updated_at: '2026-12-01T00:00:00Z',
  threat_arsenal_remediation_patch_status: 'PATCH',
  threat_arsenal_remediation_base_criticality: 'HIGH',
  threat_arsenal_remediation_title: 'Disable RC4 for Kerberos',
  threat_arsenal_remediation_content: {},
  threat_arsenal_remediation_outdated: false,
};

const Form = ({ remediation, children }: {
  remediation?: ThreatArsenalRemediationInput;
  children: ReactNode;
}) => {
  const methods = useForm({ defaultValues: { action_remediation: remediation } });
  return <FormProvider {...methods}>{children}</FormProvider>;
};

const renderTab = (remediation?: ThreatArsenalRemediationInput, onDeleted = vi.fn(), saved: ThreatArsenalRemediationOutput = SAVED) => render(
  <ThemeProvider theme={createTheme()}>
    <Form remediation={remediation}>
      <ActionRemediationFormTab actionId="action-1" savedRemediation={remediation && saved} onDeleted={onDeleted} />
    </Form>
  </ThemeProvider>,
);

describe('ActionRemediationFormTab', () => {
  beforeEach(() => vi.mocked(deleteThreatArsenalActionRemediation).mockClear());
  afterEach(cleanup);

  it('given no remediation should offer to add one without a patch choice', () => {
    // Arrange
    renderTab();

    // Act
    fireEvent.click(screen.getByRole('button', { name: 'Add a remediation' }));

    // Assert
    expect(screen.getByRole('textbox', { name: /Title/ })).toBeTruthy();
    expect(screen.queryByText('Patch')).toBeNull();
    expect(screen.queryByRole('button', { name: 'New step' })).toBeNull();
  });

  it('given a saved remediation should delete it after confirmation', async () => {
    // Arrange
    const onDeleted = vi.fn();
    renderTab({
      ...EMPTY_REMEDIATION,
      threat_arsenal_remediation_title: 'Disable RC4 for Kerberos',
    }, onDeleted);

    // Act
    fireEvent.click(screen.getByRole('button', { name: 'Delete the remediation' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Delete' }));

    // Assert
    await waitFor(() => expect(onDeleted).toHaveBeenCalledOnce());
    expect(deleteThreatArsenalActionRemediation).toHaveBeenCalledWith('action-1');
    expect(screen.getByRole('button', { name: 'Add a remediation' })).toBeTruthy();
  });

  // The form edits neither the steps nor the patch status: it shows them, so the user sees what a save keeps.
  it('given a saved no patch remediation should show its reason and warn that a change makes it a patch', () => {
    // Arrange
    const saved: ThreatArsenalRemediationOutput = {
      ...SAVED,
      threat_arsenal_remediation_patch_status: 'NO_PATCH',
      threat_arsenal_remediation_no_patch_reason: 'The vendor no longer supports this product',
    };

    // Act
    renderTab({
      ...EMPTY_REMEDIATION,
      threat_arsenal_remediation_title: 'Disable RC4 for Kerberos',
    }, vi.fn(), saved);

    // Assert
    expect(screen.getByText('No patch')).toBeTruthy();
    // Exact texts: each sentence is on its own line, so a reason without a final period stays readable.
    expect(screen.getByText('The vendor no longer supports this product')).toBeTruthy();
    expect(screen.getByText('Changing this remediation makes it a patch and removes this reason.')).toBeTruthy();
  });

  it('given saved steps should show them read only', () => {
    // Arrange
    const saved: ThreatArsenalRemediationOutput = {
      ...SAVED,
      threat_arsenal_remediation_content: {
        guidance_steps: [{
          step_title: 'Set AES only',
          step_command: 'reg add ...',
        }],
      },
    };

    // Act
    renderTab({
      ...EMPTY_REMEDIATION,
      threat_arsenal_remediation_title: 'Disable RC4 for Kerberos',
    }, vi.fn(), saved);

    // Assert
    expect(screen.getByText('Set AES only')).toBeTruthy();
    expect(screen.queryByRole('textbox', { name: /Set AES only/ })).toBeNull();
  });

  it('given a saved patch remediation without steps should show no steps section', () => {
    // Act
    renderTab({
      ...EMPTY_REMEDIATION,
      threat_arsenal_remediation_title: 'Disable RC4 for Kerberos',
    });

    // Assert
    expect(screen.queryByText('Steps')).toBeNull();
    expect(screen.queryByText(/Changing this remediation makes it a patch/)).toBeNull();
  });
});
