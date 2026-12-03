import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import EmailForm from '../../../../admin/components/profile/EmailForm';

vi.mock('../../../../components/i18n', () => ({ useFormatter: () => ({ t: (s: string) => s }) }));

const renderForm = (updated = true) => {
  const onSubmit = vi.fn().mockResolvedValue(updated);
  const { container } = render(
    <ThemeProvider theme={createTheme()}>
      <TooltipProvider>
        <EmailForm onSubmit={onSubmit} email="old@example.com" />
      </TooltipProvider>
    </ThemeProvider>,
  );
  const input = (name: string) => container.querySelector(`input[name="${name}"]`) as HTMLInputElement;
  const fill = (password: string, email: string) => {
    fireEvent.change(input('user_current_password'), { target: { value: password } });
    fireEvent.blur(input('user_current_password'));
    fireEvent.change(input('user_email'), { target: { value: email } });
    fireEvent.blur(input('user_email'));
  };
  const updateButton = () => screen.getByRole('button', { name: 'Update' }) as HTMLButtonElement;
  return {
    onSubmit,
    fill,
    input,
    updateButton,
  };
};

describe('EmailForm', () => {
  afterEach(cleanup);

  it('given a password and a new email should submit them', async () => {
    // Arrange
    const { onSubmit, fill, updateButton } = renderForm();

    // Act
    fill('secret', 'new@example.com');
    await waitFor(() => expect(updateButton().disabled).toBe(false));
    fireEvent.click(updateButton());

    // Assert
    await waitFor(() => expect(onSubmit).toHaveBeenCalled());
    expect(onSubmit.mock.calls[0][0]).toEqual({
      user_current_password: 'secret',
      user_email: 'new@example.com',
    });
  });

  it.each([
    ['saved', true, ''],
    ['refused', false, 'secret'],
  ] as const)('given an email %s by the API should leave the current password as %j', async (_label, updated, expected) => {
    // Arrange
    const { onSubmit, fill, input, updateButton } = renderForm(updated);

    // Act
    fill('secret', 'new@example.com');
    await waitFor(() => expect(updateButton().disabled).toBe(false));
    fireEvent.click(updateButton());

    // Assert
    await waitFor(() => expect(onSubmit).toHaveBeenCalled());
    await waitFor(() => expect(input('user_current_password').value).toBe(expected));
    expect(input('user_email').value).toBe('new@example.com');
  });

  it.each([
    ['an empty current password', ['', 'new@example.com'], 'Should not be empty'],
    ['an invalid email', ['secret', 'not-an-email'], 'Should be a valid email address'],
  ] as const)('given %s should show the error and not submit', async (_label, [password, email], error) => {
    // Arrange
    const { onSubmit, fill, updateButton } = renderForm();

    // Act
    fill(password, email);
    fireEvent.click(updateButton());

    // Assert
    expect(await screen.findByText(error)).toBeDefined();
    expect(updateButton().disabled).toBe(true);
    expect(onSubmit).not.toHaveBeenCalled();
  });
});
