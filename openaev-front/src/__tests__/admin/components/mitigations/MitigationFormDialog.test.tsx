import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { type MitigationInput, type MitigationOutput } from '../../../../utils/api-types';

vi.mock('../../../../components/i18n', () => ({ useFormatter: () => ({ t: (key: string) => key }) }));

const { default: MitigationFormDialog } = await import('../../../../admin/components/mitigations/MitigationFormDialog');

const MITIGATION: MitigationOutput = {
  mitigation_id: 'mitigation',
  mitigation_name: 'Block the tool',
  mitigation_type: 'INJECT',
  mitigation_control_type: 'HARDENING',
  mitigation_security_platform: 'crowdstrike',
  mitigation_platform: 'iOS',
  mitigation_os_version: '18',
  mitigation_asset_id: 'asset',
  mitigation_details: {
    mitigation_source_license: 'MIT',
    mitigation_rule_level: 'high',
  },
  mitigation_content: {
    guidance_steps: [{ step_title: 'Open the console' }],
    guidance_rules: [{ rule_content: 'first' }, { rule_content: 'second' }],
  },
  mitigation_updated_at: '2026-12-01T00:00:00Z',
};

const renderDialog = (mitigation?: MitigationOutput) => {
  const onSubmit = vi.fn<(input: MitigationInput) => Promise<unknown>>().mockResolvedValue(undefined);
  render(
    <ThemeProvider theme={createTheme()}>
      <TooltipProvider>
        <MitigationFormDialog open vendorId="crowdstrike" mitigation={mitigation} onClose={vi.fn()} onSubmit={onSubmit} />
      </TooltipProvider>
    </ThemeProvider>,
  );
  return onSubmit;
};

const typeTitle = (value: string) => fireEvent.change(screen.getByRole('textbox', { name: /Title/ }), { target: { value } });

describe('MitigationFormDialog', () => {
  afterEach(() => {
    cleanup();
  });

  it('given_aMitigationWithFieldsTheFormDoesNotShow_should_sendThemBackUnchanged', async () => {
    // Arrange
    const onSubmit = renderDialog(MITIGATION);

    // Act
    typeTitle('Block the tool everywhere');
    fireEvent.click(screen.getByRole('button', { name: 'Update' }));

    // Assert
    await waitFor(() => expect(onSubmit).toHaveBeenCalledOnce());
    expect(onSubmit.mock.calls[0][0]).toMatchObject({
      mitigation_name: 'Block the tool everywhere',
      mitigation_control_type: 'HARDENING',
      mitigation_platform: 'iOS',
      mitigation_os_version: '18',
      mitigation_asset_id: 'asset',
      mitigation_details: MITIGATION.mitigation_details,
      mitigation_content: MITIGATION.mitigation_content,
    });
  });

  it('given_aNameLongerThanTheApiAccepts_should_showTheErrorAndNotSubmit', async () => {
    // Arrange
    const onSubmit = renderDialog();

    // Act
    typeTitle('a'.repeat(256));
    fireEvent.click(screen.getByRole('button', { name: 'Create' }));

    // Assert
    expect(await screen.findByText('Should not exceed {max_length} characters')).toBeTruthy();
    expect(onSubmit).not.toHaveBeenCalled();
  });

  it('given_aNameOfTheLongestSizeTheApiAccepts_should_submitIt', async () => {
    // Arrange
    const onSubmit = renderDialog();

    // Act
    typeTitle('a'.repeat(255));
    fireEvent.click(screen.getByRole('button', { name: 'Create' }));

    // Assert
    await waitFor(() => expect(onSubmit).toHaveBeenCalledOnce());
    expect(onSubmit.mock.calls[0][0].mitigation_control_type).toBe('DETECTION');
  });
});
