import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { IntlProvider } from 'react-intl';
import { afterEach, describe, expect, it, vi } from 'vitest';

import LoginForm from '../../../../public/components/login/LoginForm';
import en from '../../../../utils/lang/en.json';

const renderForm = () => {
  const onSubmit = vi.fn();
  const onResetPassword = vi.fn();
  render(
    <ThemeProvider theme={createTheme()}>
      <TooltipProvider>
        <IntlProvider locale="en" defaultLocale="en" messages={en} onError={() => {}}>
          <LoginForm onSubmit={onSubmit} onResetPassword={onResetPassword} />
        </IntlProvider>
      </TooltipProvider>
    </ThemeProvider>,
  );
  return {
    onSubmit,
    onResetPassword,
  };
};

describe('LoginForm', () => {
  afterEach(() => {
    cleanup();
  });

  it('given pristine form should disable the sign in button', () => {
    // Arrange
    renderForm();

    // Assert
    expect((screen.getByRole('button', { name: 'Sign in' }) as HTMLButtonElement).disabled).toBe(true);
  });

  it('given a missing password should show the required error and not submit', async () => {
    // Arrange
    const { onSubmit } = renderForm();

    // Act
    fireEvent.change(screen.getByLabelText('Login'), { target: { value: 'admin@example.com' } });
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));

    // Assert
    expect(await screen.findByText('This field is required.')).toBeTruthy();
    expect(onSubmit).not.toHaveBeenCalled();
  });

  it('given both fields filled should submit login and password', async () => {
    // Arrange
    const { onSubmit } = renderForm();

    // Act
    fireEvent.change(screen.getByLabelText('Login'), { target: { value: 'admin@example.com' } });
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'secret' } });
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));

    // Assert
    await waitFor(() => expect(onSubmit).toHaveBeenCalledTimes(1));
    expect(onSubmit.mock.calls[0][0]).toEqual({
      login: 'admin@example.com',
      password: 'secret',
    });
  });

  it('given a click on forgot password should call onResetPassword', () => {
    // Arrange
    const { onResetPassword } = renderForm();

    // Act
    fireEvent.click(screen.getByRole('button', { name: 'I forgot my password' }));

    // Assert
    expect(onResetPassword).toHaveBeenCalledTimes(1);
  });
});
