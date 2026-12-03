import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import ProfileForm from '../../../../admin/components/profile/ProfileForm';
import type { User } from '../../../../utils/api-types';

vi.mock('../../../../components/i18n', () => ({ useFormatter: () => ({ t: (s: string) => s }) }));
vi.mock('../../../../components/fields/OrganizationFieldController', () => ({ default: () => null }));
vi.mock('../../../../components/fields/CountryFieldController', () => ({ default: () => null }));

const user = {
  user_id: 'user-id',
  user_email: 'jane@example.com',
  user_firstname: 'Jane',
  user_lastname: 'Doe',
  user_country: 'FRA',
  user_phone: '+33612345678',
} as User;

const renderForm = (initialValues: User = user) => {
  const onSubmit = vi.fn();
  render(
    <ThemeProvider theme={createTheme()}>
      <TooltipProvider>
        <ProfileForm onSubmit={onSubmit} initialValues={initialValues} />
      </TooltipProvider>
    </ThemeProvider>,
  );
  return onSubmit;
};

describe('ProfileForm', () => {
  afterEach(cleanup);

  describe('phone number', () => {
    it('given a saved number should show the national part next to its dial code', () => {
      // Act
      renderForm();

      // Assert
      expect(screen.getByDisplayValue('612345678')).toBeDefined();
    });

    it('given a valid new number should submit it with its dial code', async () => {
      // Arrange
      const onSubmit = renderForm();

      // Act
      fireEvent.change(screen.getByDisplayValue('612345678'), { target: { value: '698765432' } });
      fireEvent.click(screen.getByRole('button', { name: 'Update' }));

      // Assert
      await waitFor(() => expect(onSubmit).toHaveBeenCalled());
      expect(onSubmit.mock.calls[0][0]).toMatchObject({
        user_firstname: 'Jane',
        user_lastname: 'Doe',
        user_phone: '+33698765432',
      });
    });

    it('given letters in the number should show the format error and not submit', async () => {
      // Arrange
      const onSubmit = renderForm();

      // Act
      fireEvent.change(screen.getByDisplayValue('612345678'), { target: { value: 'abc' } });
      fireEvent.click(screen.getByRole('button', { name: 'Update' }));

      // Assert
      expect(await screen.findByText('Pick a dial code and use digits only')).toBeDefined();
      expect(onSubmit).not.toHaveBeenCalled();
    });

    it('given an emptied number should submit it as absent', async () => {
      // Arrange
      const onSubmit = renderForm();

      // Act
      fireEvent.change(screen.getByDisplayValue('612345678'), { target: { value: '' } });
      fireEvent.click(screen.getByRole('button', { name: 'Update' }));

      // Assert
      await waitFor(() => expect(onSubmit).toHaveBeenCalled());
      expect(onSubmit.mock.calls[0][0].user_phone).toBeUndefined();
    });

    it('given a saved number without dial code should still save a new name', async () => {
      // Arrange: saved before the dial code picker existed
      const onSubmit = renderForm({
        ...user,
        user_phone: '0612345678',
      });

      // Act
      fireEvent.change(screen.getByDisplayValue('Jane'), { target: { value: 'Janet' } });
      fireEvent.click(screen.getByRole('button', { name: 'Update' }));

      // Assert
      await waitFor(() => expect(onSubmit).toHaveBeenCalled());
      expect(onSubmit.mock.calls[0][0]).toMatchObject({
        user_firstname: 'Janet',
        user_phone: '0612345678',
      });
    });
  });

  describe('required fields', () => {
    it('given an emptied first name should show the error and not submit', async () => {
      // Arrange
      const onSubmit = renderForm();

      // Act
      fireEvent.change(screen.getByDisplayValue('Jane'), { target: { value: '' } });
      fireEvent.click(screen.getByRole('button', { name: 'Update' }));

      // Assert
      expect(await screen.findByText('Should not be empty')).toBeDefined();
      expect(onSubmit).not.toHaveBeenCalled();
    });
  });
});
