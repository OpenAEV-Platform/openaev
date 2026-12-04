import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { FORM_ERROR } from 'final-form';
import { IntlProvider } from 'react-intl';
import { afterEach, describe, expect, it, vi } from 'vitest';

import en from '../../../../utils/lang/en.json';

const dispatch = vi.fn((action: unknown) => Promise.resolve(action));
vi.mock('../../../../utils/hooks', () => ({ useAppDispatch: () => dispatch }));
vi.mock('../../../../actions/Application', () => ({
  askReset: vi.fn((login: string, locale: string) => ({
    kind: 'askReset',
    login,
    locale,
  })),
  validateResetToken: vi.fn((code: string) => ({
    kind: 'validate',
    code,
  })),
  resetPassword: vi.fn((token: string, values: unknown) => ({
    kind: 'reset',
    token,
    values,
  })),
}));

const { default: Reset } = await import('../../../../public/components/login/Reset');
const { askReset, validateResetToken, resetPassword } = await import('../../../../actions/Application');

const renderReset = () => render(
  <ThemeProvider theme={createTheme()}>
    <TooltipProvider>
      <IntlProvider locale="en" defaultLocale="en" messages={en} onError={() => {}}>
        <Reset onCancel={vi.fn()} />
      </IntlProvider>
    </TooltipProvider>
  </ThemeProvider>,
);

describe('Reset', () => {
  afterEach(() => {
    cleanup();
    vi.clearAllMocks();
    dispatch.mockImplementation((action: unknown) => Promise.resolve(action));
  });

  it('given the three steps should send the login, the code then the passwords', async () => {
    // Arrange
    renderReset();

    // Act: ask for a code
    fireEvent.change(screen.getByLabelText('Email address'), { target: { value: 'user@example.com' } });
    fireEvent.click(screen.getByRole('button', { name: 'Send reset code' }));
    await waitFor(() => expect(askReset).toHaveBeenCalledWith('user@example.com', 'en'));

    // Act: validate the code
    fireEvent.change(await screen.findByLabelText('Enter code'), { target: { value: '123456' } });
    fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
    await waitFor(() => expect(validateResetToken).toHaveBeenCalledWith('123456'));

    // Act: change the password
    fireEvent.change(await screen.findByLabelText('Password'), { target: { value: 'newpass' } });
    fireEvent.change(screen.getByLabelText('Password validation'), { target: { value: 'newpass' } });
    fireEvent.click(screen.getByRole('button', { name: 'Change your password' }));

    // Assert
    await waitFor(() => expect(resetPassword).toHaveBeenCalledTimes(1));
    expect(resetPassword).toHaveBeenCalledWith('123456', {
      password: 'newpass',
      password_validation: 'newpass',
    });
  });

  it('given a code the API answers false for should still go to the password step', async () => {
    // Arrange: the token check answers 200 with false, which the form does not read; the code is checked on the final submit
    dispatch.mockImplementation((action: unknown) => Promise.resolve((action as { kind: string }).kind === 'validate' ? { data: false } : action));
    renderReset();
    fireEvent.click(screen.getByRole('button', { name: 'I already have a code' }));

    // Act
    fireEvent.change(await screen.findByLabelText('Enter code'), { target: { value: 'wrong' } });
    fireEvent.click(screen.getByRole('button', { name: 'Continue' }));

    // Assert
    expect(await screen.findByLabelText('Password')).toBeTruthy();
    expect(validateResetToken).toHaveBeenCalledWith('wrong');
  });

  it('given passwords refused by the API should show its message under the validation field', async () => {
    // Arrange: the API answers with its error bag, keyed by field
    dispatch.mockImplementation((action: unknown) => Promise.resolve((action as { kind: string }).kind === 'reset'
      ? {
          password_validation: 'Bad password validation',
          [FORM_ERROR]: 'Bad password validation',
        }
      : action));
    renderReset();
    fireEvent.click(screen.getByRole('button', { name: 'I already have a code' }));
    fireEvent.change(await screen.findByLabelText('Enter code'), { target: { value: '123456' } });
    fireEvent.click(screen.getByRole('button', { name: 'Continue' }));

    // Act
    fireEvent.change(await screen.findByLabelText('Password'), { target: { value: 'newpass' } });
    fireEvent.change(screen.getByLabelText('Password validation'), { target: { value: 'other' } });
    fireEvent.click(screen.getByRole('button', { name: 'Change your password' }));

    // Assert
    expect(await screen.findByText('Bad password validation')).toBeTruthy();
  });

  it('given an empty login should show the required error and not call the API', async () => {
    // Arrange
    renderReset();

    // Act: touch then leave the field empty
    const input = screen.getByLabelText('Email address');
    fireEvent.change(input, { target: { value: 'a' } });
    fireEvent.change(input, { target: { value: '' } });
    fireEvent.blur(input);

    // Assert
    expect(await screen.findByText('This field is required.')).toBeTruthy();
    expect(askReset).not.toHaveBeenCalled();
  });
});
