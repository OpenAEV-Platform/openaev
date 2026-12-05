import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import PasswordForm from '../../../../admin/components/profile/PasswordForm';

vi.mock('../../../../components/i18n', () => ({ useFormatter: () => ({ t: (s: string) => s }) }));

const renderForm = (updated = true) => {
  const onSubmit = vi.fn().mockResolvedValue(updated);
  const { container } = render(
    <ThemeProvider theme={createTheme()}>
      <TooltipProvider>
        <PasswordForm onSubmit={onSubmit} />
      </TooltipProvider>
    </ThemeProvider>,
  );
  const input = (name: string) => container.querySelector(`input[name="${name}"]`) as HTMLInputElement;
  const fill = (current: string, next: string, confirmation: string) => {
    fireEvent.change(input('user_current_password'), { target: { value: current } });
    fireEvent.change(input('user_plain_password'), { target: { value: next } });
    fireEvent.change(input('password_confirmation'), { target: { value: confirmation } });
  };
  return {
    onSubmit,
    fill,
    input,
  };
};

describe('PasswordForm', () => {
  afterEach(cleanup);

  it('given a matching confirmation should submit the current and new passwords', async () => {
    // Arrange
    const { onSubmit, fill } = renderForm();

    // Act
    fill('old-secret', 'new-secret', 'new-secret');
    fireEvent.click(screen.getByRole('button', { name: 'Update' }));

    // Assert
    await waitFor(() => expect(onSubmit).toHaveBeenCalled());
    expect(onSubmit.mock.calls[0][0]).toMatchObject({
      user_current_password: 'old-secret',
      user_plain_password: 'new-secret',
    });
  });

  it.each([
    ['saved', true, ''],
    ['refused', false, 'old-secret'],
  ] as const)('given a password %s by the API should leave the current password as %j', async (_label, updated, expected) => {
    // Arrange
    const { onSubmit, fill, input } = renderForm(updated);

    // Act
    fill('old-secret', 'new-secret', 'new-secret');
    fireEvent.click(screen.getByRole('button', { name: 'Update' }));

    // Assert
    await waitFor(() => expect(onSubmit).toHaveBeenCalled());
    await waitFor(() => expect(input('user_current_password').value).toBe(expected));
  });

  it.each([
    ['a different confirmation', ['old-secret', 'new-secret', 'other-secret'], 'Passwords do no match'],
    ['an empty current password', ['', 'new-secret', 'new-secret'], 'Should not be empty'],
  ] as const)('given %s should show the error and not submit', async (_label, [current, next, confirmation], error) => {
    // Arrange
    const { onSubmit, fill } = renderForm();

    // Act
    fill(current, next, confirmation);
    fireEvent.click(screen.getByRole('button', { name: 'Update' }));

    // Assert
    expect(await screen.findByText(error)).toBeDefined();
    expect(onSubmit).not.toHaveBeenCalled();
  });
});
