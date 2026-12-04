import '@testing-library/jest-dom/vitest';

import { TooltipProvider } from '@filigran/design-system';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import TagForm from '../../../../../admin/components/settings/tags/TagForm';

vi.mock('../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (key: string) => key }) }));

// What postReferential resolves with on a refusal: the API field messages plus the form-level one.
const FORM_ERROR_KEY = 'FINAL_FORM/form-error';

const renderForm = (props: Partial<Parameters<typeof TagForm>[0]> = {}) => {
  const onSubmit = vi.fn();
  const handleClose = vi.fn();
  render(
    <TooltipProvider>
      <TagForm onSubmit={onSubmit} handleClose={handleClose} {...props} />
    </TooltipProvider>,
  );
  return {
    onSubmit,
    handleClose,
  };
};

const fill = (name: string, color: string) => {
  fireEvent.change(screen.getByRole('textbox', { name: /Value/ }), { target: { value: name } });
  fireEvent.change(screen.getByRole('textbox', { name: /Color/ }), { target: { value: color } });
};

describe('TagForm', () => {
  afterEach(cleanup);

  it('given_validValues_should_submitTheApiInput', async () => {
    // Arrange
    const { onSubmit } = renderForm();
    // Act
    fill('Phishing', '#4caf50');
    fireEvent.click(screen.getByRole('button', { name: 'Create' }));
    // Assert
    await waitFor(() => expect(onSubmit).toHaveBeenCalledTimes(1));
    expect(onSubmit.mock.calls[0][0]).toEqual({
      tag_name: 'Phishing',
      tag_color: '#4caf50',
    });
  });

  it('given_anInvalidColor_should_showTheMessageAndNotSubmit', async () => {
    // Arrange
    const { onSubmit } = renderForm();
    // Act
    fill('Phishing', 'not-a-color');
    fireEvent.click(screen.getByRole('button', { name: 'Create' }));
    // Assert
    expect(await screen.findByText('Color must be a valid hex value, e.g. #4CAF50')).toBeInTheDocument();
    expect(onSubmit).not.toHaveBeenCalled();
  });

  it('given_aMissingName_should_showTheRequiredMessage', async () => {
    // Arrange
    const { onSubmit } = renderForm();
    // Act
    fill('', '#4caf50');
    fireEvent.click(screen.getByRole('button', { name: 'Create' }));
    // Assert
    expect(await screen.findByText('This field is required.')).toBeInTheDocument();
    expect(onSubmit).not.toHaveBeenCalled();
  });

  it('given_anApiRefusalNamingAField_should_showItUnderThatField', async () => {
    // Arrange
    const { onSubmit } = renderForm();
    onSubmit.mockResolvedValue({
      tag_name: 'Tag name already exists',
      [FORM_ERROR_KEY]: 'Validation failed',
    });
    // Act
    fill('Phishing', '#4caf50');
    fireEvent.click(screen.getByRole('button', { name: 'Create' }));
    // Assert
    expect(await screen.findByText('Tag name already exists')).toBeInTheDocument();
    expect(screen.queryByText('Validation failed')).not.toBeInTheDocument();
  });

  it('given_aSuccessfulSubmit_should_showNoError', async () => {
    // Arrange
    const { onSubmit } = renderForm();
    onSubmit.mockResolvedValue(undefined);
    // Act
    fill('Phishing', '#4caf50');
    fireEvent.click(screen.getByRole('button', { name: 'Create' }));
    // Assert
    await waitFor(() => expect(onSubmit).toHaveBeenCalled());
    expect(screen.queryByText('This field is required.')).not.toBeInTheDocument();
  });

  it('given_cancel_should_callHandleClose', () => {
    // Arrange
    const { handleClose } = renderForm();
    // Act
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    // Assert
    expect(handleClose).toHaveBeenCalled();
  });

  it('given_editing_should_showUpdateAndKeepInitialValues', () => {
    // Act
    renderForm({
      editing: true,
      initialValues: {
        tag_name: 'Old',
        tag_color: '#112233',
      },
    });
    // Assert
    expect(screen.getByRole('button', { name: 'Update' })).toBeInTheDocument();
    expect(screen.getByRole('textbox', { name: /Value/ })).toHaveValue('Old');
  });
});
