import '@testing-library/jest-dom/vitest';

import { TooltipProvider } from '@filigran/design-system';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import OrganizationForm from '../../../../../admin/components/settings/organizations/OrganizationForm';

vi.mock('../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (key: string) => key }) }));
// The tag picker reads the tags of the store and can open the tag creation form
vi.mock('../../../../../components/fields/TagFieldController', () => ({ default: () => <div data-testid="tag-field" /> }));

// What postReferential resolves with on a refusal: the API field messages plus the form-level one.
const FORM_ERROR_KEY = 'FINAL_FORM/form-error';

const renderForm = (props: Partial<Parameters<typeof OrganizationForm>[0]> = {}) => {
  const onSubmit = vi.fn();
  const handleClose = vi.fn();
  render(
    <TooltipProvider>
      <OrganizationForm
        initialValues={{ organization_tags: [] }}
        onSubmit={onSubmit}
        handleClose={handleClose}
        {...props}
      />
    </TooltipProvider>,
  );
  return {
    onSubmit,
    handleClose,
  };
};

const fillName = (value: string) => fireEvent.change(screen.getByRole('textbox', { name: /Name/ }), { target: { value } });

describe('settings OrganizationForm', () => {
  afterEach(cleanup);

  it('given_validValues_should_submitTheApiInput', async () => {
    // Arrange
    const { onSubmit } = renderForm();
    // Act
    fillName('ACME');
    fireEvent.change(screen.getByRole('textbox', { name: /Description/ }), { target: { value: 'Customer' } });
    fireEvent.click(screen.getByRole('button', { name: 'Create' }));
    // Assert
    await waitFor(() => expect(onSubmit).toHaveBeenCalledTimes(1));
    expect(onSubmit.mock.calls[0][0]).toEqual({
      organization_name: 'ACME',
      organization_description: 'Customer',
      organization_tags: [],
    });
  });

  it('given_noDescription_should_leaveItOutOfThePayload', async () => {
    // Arrange
    const { onSubmit } = renderForm();
    // Act
    fillName('ACME');
    fireEvent.click(screen.getByRole('button', { name: 'Create' }));
    // Assert
    await waitFor(() => expect(onSubmit).toHaveBeenCalledTimes(1));
    expect(onSubmit.mock.calls[0][0].organization_description).toBeUndefined();
  });

  it('given_aMissingName_should_showTheRequiredMessageAndNotSubmit', async () => {
    // Arrange
    const { onSubmit } = renderForm({
      initialValues: { organization_name: 'ACME' },
      editing: true,
    });
    // Act
    fillName('');
    fireEvent.change(screen.getByRole('textbox', { name: /Description/ }), { target: { value: 'x' } });
    fireEvent.click(screen.getByRole('button', { name: 'Update' }));
    // Assert
    expect(await screen.findByText('This field is required.')).toBeInTheDocument();
    expect(onSubmit).not.toHaveBeenCalled();
  });

  it('given_aNullDescriptionFromTheApi_should_stillSubmit', async () => {
    // Arrange
    const { onSubmit } = renderForm({
      initialValues: {
        organization_name: 'ACME',
        organization_description: null as unknown as string,
      },
      editing: true,
    });
    // Act
    fillName('ACME 2');
    fireEvent.click(screen.getByRole('button', { name: 'Update' }));
    // Assert
    await waitFor(() => expect(onSubmit).toHaveBeenCalledTimes(1));
  });

  it('given_aPristineForm_should_disableTheSubmitButton', () => {
    // Arrange / Act
    renderForm({ initialValues: { organization_name: 'ACME' } });
    // Assert
    expect(screen.getByRole('button', { name: 'Create' })).toBeDisabled();
  });

  it('given_theApiRefusesTheName_should_showItsMessageUnderTheField', async () => {
    // Arrange
    const onSubmit = vi.fn().mockResolvedValue({
      organization_name: 'Organization name already exists',
      [FORM_ERROR_KEY]: 'Validation failed',
    });
    renderForm({ onSubmit });
    // Act
    fillName('ACME');
    fireEvent.click(screen.getByRole('button', { name: 'Create' }));
    // Assert
    expect(await screen.findByText('Organization name already exists')).toBeInTheDocument();
  });

  it('given_aRefusalNamingNoField_should_showNothingUnderTheFields', async () => {
    // Arrange: the toast of the error handler reports it, as before
    const onSubmit = vi.fn().mockResolvedValue({ [FORM_ERROR_KEY]: 'Forbidden' });
    renderForm({ onSubmit });
    // Act
    fillName('ACME');
    fireEvent.click(screen.getByRole('button', { name: 'Create' }));
    // Assert
    await waitFor(() => expect(onSubmit).toHaveBeenCalledTimes(1));
    expect(screen.queryByText('Forbidden')).not.toBeInTheDocument();
  });

  it('given_cancel_should_callHandleClose', () => {
    // Arrange
    const { handleClose } = renderForm();
    // Act
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    // Assert
    expect(handleClose).toHaveBeenCalledTimes(1);
  });
});
