import '@testing-library/jest-dom/vitest';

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

// The API answers a refused reset with its error bag, keyed by field
const refuseReset = () => dispatch.mockImplementation((action: unknown) => Promise.resolve((action as { kind: string }).kind === 'reset'
  ? {
      password_validation: 'Bad password validation',
      [FORM_ERROR]: 'Bad password validation',
    }
  : action));

const goToPasswordStep = async () => {
  fireEvent.click(screen.getByRole('button', { name: 'I already have a code' }));
  fireEvent.change(await screen.findByLabelText('Enter code'), { target: { value: '123456' } });
  fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
  await screen.findByLabelText('Password');
};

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

  it('given passwords refused by the API should show its message under the validation field and keep the values', async () => {
    // Arrange
    refuseReset();
    renderReset();
    await goToPasswordStep();

    // Act
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'newpass' } });
    fireEvent.change(screen.getByLabelText('Password validation'), { target: { value: 'other' } });
    fireEvent.click(screen.getByRole('button', { name: 'Change your password' }));

    // Assert
    await waitFor(() => expect(screen.getByLabelText('Password validation')).toHaveAccessibleDescription('Bad password validation'));
    expect(screen.getByLabelText('Password')).toHaveValue('newpass');
    expect(screen.getByLabelText('Password validation')).toHaveValue('other');
  });

  // Intended difference with main (final-form kept the message until the next submit)
  it('given refused passwords then an edit of the validation should clear the message and submit again', async () => {
    // Arrange
    refuseReset();
    renderReset();
    await goToPasswordStep();
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'newpass' } });
    fireEvent.change(screen.getByLabelText('Password validation'), { target: { value: 'other' } });
    fireEvent.click(screen.getByRole('button', { name: 'Change your password' }));
    await waitFor(() => expect(screen.getByLabelText('Password validation')).toHaveAccessibleDescription('Bad password validation'));

    // Act: edit the validation
    fireEvent.change(screen.getByLabelText('Password validation'), { target: { value: 'newpass' } });

    // Assert: the message is gone before any new request
    await waitFor(() => expect(screen.queryByText('Bad password validation')).toBeNull());
    expect(resetPassword).toHaveBeenCalledTimes(1);

    // Act: submit again
    fireEvent.click(screen.getByRole('button', { name: 'Change your password' }));

    // Assert: a new request is sent with the edited validation
    await waitFor(() => expect(resetPassword).toHaveBeenCalledTimes(2));
    expect(resetPassword).toHaveBeenLastCalledWith('123456', {
      password: 'newpass',
      password_validation: 'newpass',
    });
  });

  // Each step has its own form: each one must refuse an empty field before calling the API
  describe.each([
    {
      label: 'Email address',
      action: askReset,
      goToStep: async () => {},
    },
    {
      label: 'Enter code',
      action: validateResetToken,
      goToStep: async () => {
        fireEvent.click(screen.getByRole('button', { name: 'I already have a code' }));
        await screen.findByLabelText('Enter code');
      },
    },
    {
      label: 'Password',
      action: resetPassword,
      goToStep: goToPasswordStep,
    },
    {
      label: 'Password validation',
      action: resetPassword,
      goToStep: goToPasswordStep,
    },
  ])('given an empty $label', ({ label, action, goToStep }) => {
    it('should show the required error under the field and not call the API', async () => {
      // Arrange
      renderReset();
      await goToStep();

      // Act: touch then leave the field empty
      const input = screen.getByLabelText(label);
      fireEvent.change(input, { target: { value: 'a' } });
      fireEvent.change(input, { target: { value: '' } });
      fireEvent.blur(input);

      // Assert
      await waitFor(() => expect(screen.getByLabelText(label)).toHaveAccessibleDescription('This field is required.'));
      expect(action).not.toHaveBeenCalled();
    });
  });
});
