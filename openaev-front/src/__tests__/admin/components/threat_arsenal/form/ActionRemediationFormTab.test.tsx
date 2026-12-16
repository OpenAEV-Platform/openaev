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
  threat_arsenal_remediation_steps: [],
  threat_arsenal_remediation_prerequisites: [],
  threat_arsenal_remediation_references: [],
};

const Form = ({ remediation, children }: {
  remediation?: ThreatArsenalRemediationInput;
  children: ReactNode;
}) => {
  const methods = useForm({ defaultValues: { action_remediation: remediation } });
  return <FormProvider {...methods}>{children}</FormProvider>;
};

const renderTab = (remediation?: ThreatArsenalRemediationInput, onDeleted = vi.fn()) => render(
  <ThemeProvider theme={createTheme()}>
    <Form remediation={remediation}>
      <ActionRemediationFormTab actionId="action-1" savedRemediation={remediation && SAVED} onDeleted={onDeleted} />
    </Form>
  </ThemeProvider>,
);

describe('ActionRemediationFormTab', () => {
  beforeEach(() => vi.mocked(deleteThreatArsenalActionRemediation).mockClear());
  afterEach(cleanup);

  it('given no remediation should offer to write one', () => {
    // Arrange
    renderTab();

    // Act
    fireEvent.click(screen.getByRole('button', { name: 'Write a remediation' }));

    // Assert
    expect(screen.getByRole('textbox', { name: /Title/ })).toBeTruthy();
    expect(screen.queryByRole('textbox', { name: /Why there is no patch/ })).toBeNull();
  });

  it('given no patch should ask why', () => {
    // Act
    renderTab({
      ...EMPTY_REMEDIATION,
      threat_arsenal_remediation_patch_status: 'NO_PATCH',
    });

    // Assert
    expect(screen.getByRole('textbox', { name: /Why there is no patch/ })).toBeTruthy();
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
    expect(screen.getByRole('button', { name: 'Write a remediation' })).toBeTruthy();
  });
});
