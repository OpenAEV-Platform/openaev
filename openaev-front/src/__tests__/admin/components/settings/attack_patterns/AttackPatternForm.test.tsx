import '@testing-library/jest-dom/vitest';

import { TooltipProvider } from '@filigran/design-system';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import AttackPatternForm from '../../../../../admin/components/settings/attack_patterns/AttackPatternForm';

vi.mock('../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (key: string) => key }) }));

// The field reads the Redux store: a button stands in for it and writes ids into the form.
vi.mock('../../../../../components/fields/KillChainPhaseFieldController', async () => {
  const { useFormContext } = await import('react-hook-form');
  return {
    default: ({ name }: { name: string }) => {
      const { setValue } = useFormContext();
      return (
        <button type="button" aria-label="pick phases" onClick={() => setValue(name, ['phase-1', 'phase-2'], { shouldDirty: true })} />
      );
    },
  };
});

// What postReferential resolves with on a refusal.
const FORM_ERROR_KEY = 'FINAL_FORM/form-error';

const renderForm = (props: Partial<Parameters<typeof AttackPatternForm>[0]> = {}) => {
  const onSubmit = vi.fn();
  render(
    <TooltipProvider>
      <AttackPatternForm onSubmit={onSubmit} handleClose={vi.fn()} {...props} />
    </TooltipProvider>,
  );
  return { onSubmit };
};

const fillRequired = () => {
  fireEvent.change(screen.getByRole('textbox', { name: /External ID/ }), { target: { value: 'T1566' } });
  fireEvent.change(screen.getByRole('textbox', { name: /Name/ }), { target: { value: 'Phishing' } });
};

describe('AttackPatternForm', () => {
  afterEach(cleanup);

  it('given_validValues_should_submitPhaseIdsAndOmitAnEmptyDescription', async () => {
    // Arrange
    const { onSubmit } = renderForm();
    // Act
    fillRequired();
    fireEvent.click(screen.getByRole('button', { name: 'pick phases' }));
    fireEvent.click(screen.getByRole('button', { name: 'Create' }));
    // Assert
    await waitFor(() => expect(onSubmit).toHaveBeenCalledTimes(1));
    const payload = onSubmit.mock.calls[0][0];
    expect(payload.attack_pattern_external_id).toBe('T1566');
    expect(payload.attack_pattern_name).toBe('Phishing');
    expect(payload.attack_pattern_kill_chain_phases).toEqual(['phase-1', 'phase-2']);
    expect(payload.attack_pattern_description).toBeUndefined();
  });

  it('given_missingRequiredFields_should_showTheMessageAndNotSubmit', async () => {
    // Arrange
    const { onSubmit } = renderForm();
    // Act
    fireEvent.change(screen.getByRole('textbox', { name: /Description/ }), { target: { value: 'text' } });
    fireEvent.click(screen.getByRole('button', { name: 'Create' }));
    // Assert
    expect(await screen.findAllByText('This field is required.')).toHaveLength(2);
    expect(onSubmit).not.toHaveBeenCalled();
  });

  it('given_anApiRefusalNamingAField_should_showItUnderThatField', async () => {
    // Arrange
    const { onSubmit } = renderForm();
    onSubmit.mockResolvedValue({
      attack_pattern_external_id: 'External ID already exists',
      [FORM_ERROR_KEY]: 'Validation failed',
    });
    // Act
    fillRequired();
    fireEvent.click(screen.getByRole('button', { name: 'Create' }));
    // Assert
    expect(await screen.findByText('External ID already exists')).toBeInTheDocument();
    expect(screen.queryByText('Validation failed')).not.toBeInTheDocument();
  });

  it('given_initialValues_should_prefillTheFields', () => {
    // Act
    renderForm({
      editing: true,
      initialValues: {
        attack_pattern_external_id: 'T1',
        attack_pattern_name: 'Name',
      },
    });
    // Assert
    expect(screen.getByRole('textbox', { name: /External ID/ })).toHaveValue('T1');
    expect(screen.getByRole('button', { name: 'Update' })).toBeInTheDocument();
  });
});
