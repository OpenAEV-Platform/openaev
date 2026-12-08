import '@testing-library/jest-dom/vitest';

import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { FORM_ERROR } from 'final-form';
import { IntlProvider } from 'react-intl';
import { afterEach, describe, expect, it, vi } from 'vitest';

import LoginForm from '../../../../public/components/login/LoginForm';
import en from '../../../../utils/lang/en.json';

const renderForm = (onSubmit = vi.fn()) => {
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

const refusingSubmit = () => vi.fn(() => Promise.resolve({
  username: 'Invalid user or password',
  [FORM_ERROR]: 'AUTHENTICATION_FAILED',
}));

describe('LoginForm', () => {
  afterEach(() => {
    cleanup();
  });

  it('given pristine form should disable the sign in button', () => {
    // Arrange
    renderForm();

    // Assert
    expect(screen.getByRole('button', { name: 'Sign in' })).toBeDisabled();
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

  it('given credentials refused by the API should show its message under the login field and keep the values', async () => {
    // Arrange: the API answers with its error bag, keyed by the backend name of the login field
    renderForm(refusingSubmit());

    // Act
    fireEvent.change(screen.getByLabelText('Login'), { target: { value: 'admin@example.com' } });
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'wrong' } });
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));

    // Assert
    await waitFor(() => expect(screen.getByLabelText('Login')).toHaveAccessibleDescription('Invalid user or password'));
    expect(screen.getByLabelText('Login')).toHaveValue('admin@example.com');
    expect(screen.getByLabelText('Password')).toHaveValue('wrong');
  });

  // Intended difference with main (final-form kept the message until the next submit)
  it('given a refused login then an edit of the login should clear the message and submit again', async () => {
    // Arrange
    const { onSubmit } = renderForm(refusingSubmit());
    fireEvent.change(screen.getByLabelText('Login'), { target: { value: 'admin@example.com' } });
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'wrong' } });
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));
    await waitFor(() => expect(screen.getByLabelText('Login')).toHaveAccessibleDescription('Invalid user or password'));

    // Act: edit the login
    fireEvent.change(screen.getByLabelText('Login'), { target: { value: 'admin@example.co' } });

    // Assert: the message is gone before any new request
    await waitFor(() => expect(screen.queryByText('Invalid user or password')).toBeNull());
    expect(onSubmit).toHaveBeenCalledTimes(1);

    // Act: submit again
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));

    // Assert: a new request is sent with the edited login
    await waitFor(() => expect(onSubmit).toHaveBeenCalledTimes(2));
    expect(onSubmit.mock.calls[1][0]).toEqual({
      login: 'admin@example.co',
      password: 'wrong',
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
