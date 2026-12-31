import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { FORM_ERROR } from 'final-form';
import { afterEach, describe, expect, it, vi } from 'vitest';

import PasswordChangeRequired from '../../components/PasswordChangeRequired';

const { updateMeRequiredPassword } = vi.hoisted(() => ({ updateMeRequiredPassword: vi.fn((): Record<string, string> => ({})) }));

vi.mock('../../components/i18n', () => ({ useFormatter: () => ({ t: (value: string) => value }) }));
vi.mock('../../utils/hooks', () => ({ useAppDispatch: () => (action: unknown) => Promise.resolve(action) }));
vi.mock('../../actions/Application', () => ({ logout: vi.fn() }));
vi.mock('../../actions/users/User', () => ({ updateMeRequiredPassword }));

describe('PasswordChangeRequired', () => {
  afterEach(cleanup);

  const submit = () => {
    const [current, next, confirmation] = Array.from(document.querySelectorAll('input[type="password"]'));
    fireEvent.change(current, { target: { value: 'given' } });
    fireEvent.change(next, { target: { value: 'chosen' } });
    fireEvent.change(confirmation, { target: { value: 'chosen' } });
    fireEvent.click(screen.getByRole('button', { name: 'Update' }));
  };

  it('says why the password must change and sends the new one', async () => {
    render(<PasswordChangeRequired />);
    expect(screen.getByText('An administrator set your password. Choose a new one to continue.')).toBeDefined();
    expect(screen.getByRole('button', { name: 'Logout' })).toBeDefined();

    submit();

    await waitFor(() => expect(updateMeRequiredPassword).toHaveBeenCalledWith('given', 'chosen'));
  });

  it('shows the reason of a refusal under its field', async () => {
    updateMeRequiredPassword.mockReturnValueOnce({
      user_current_password: 'Bad current password',
      [FORM_ERROR]: 'Validation Failed',
    });
    render(<PasswordChangeRequired />);

    submit();

    expect(await screen.findByText('Bad current password')).toBeDefined();
  });
});
