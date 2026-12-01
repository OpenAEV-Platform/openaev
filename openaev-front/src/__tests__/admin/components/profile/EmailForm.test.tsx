import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import EmailForm from '../../../../admin/components/profile/EmailForm';

vi.mock('../../../../components/i18n', () => ({ useFormatter: () => ({ t: (s: string) => s }) }));

describe('EmailForm', () => {
  afterEach(cleanup);

  it('given a password and a new email should submit them and clear the password', async () => {
    // Arrange
    const onSubmit = vi.fn().mockResolvedValue(true);
    const { container } = render(
      <ThemeProvider theme={createTheme()}>
        <TooltipProvider>
          <EmailForm onSubmit={onSubmit} email="old@example.com" />
        </TooltipProvider>
      </ThemeProvider>,
    );
    const input = (name: string) => container.querySelector(`input[name="${name}"]`) as HTMLInputElement;

    // Act
    fireEvent.change(input('user_current_password'), { target: { value: 'secret' } });
    fireEvent.change(input('user_email'), { target: { value: 'new@example.com' } });
    await waitFor(() => expect((screen.getByRole('button', { name: 'Update' }) as HTMLButtonElement).disabled).toBe(false));
    fireEvent.click(screen.getByRole('button', { name: 'Update' }));

    // Assert
    await waitFor(() => expect(onSubmit).toHaveBeenCalled());
    expect(onSubmit.mock.calls[0][0]).toEqual({
      user_current_password: 'secret',
      user_email: 'new@example.com',
    });
    await waitFor(() => expect(input('user_current_password').value).toBe(''));
    expect(input('user_email').value).toBe('new@example.com');
  });
});
