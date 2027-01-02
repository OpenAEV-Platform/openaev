import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import UserForm from '../../../../../admin/components/settings/users/tenant_users/UserForm';

vi.mock('../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (value: string) => value }) }));
vi.mock('../../../../../components/fields/OrganizationFieldController', () => ({ default: () => null }));
vi.mock('../../../../../components/fields/PhoneFieldController', () => ({ default: () => null }));
vi.mock('../../../../../components/fields/TenantFieldController', () => ({ default: () => null }));
vi.mock('../../../../../components/fields/TagFieldController', () => ({ default: () => null }));

const { me } = vi.hoisted(() => ({ me: { user_is_platform_administrator: false } }));
vi.mock('../../../../../utils/hooks/useAuth', () => ({ default: () => ({ me }) }));

const MESSAGE = 'A user with this email already exists.';
const form = (errorMessage: string | null) => (
  <UserForm editing={false} scope="TENANT" onSubmit={() => {}} handleClose={() => {}} errorMessage={errorMessage} />
);

describe('UserForm', () => {
  afterEach(() => {
    cleanup();
    me.user_is_platform_administrator = false;
  });

  it('RFC-OAEV-0025/TST-007 shows a refusal as the error of the email field', async () => {
    const { rerender } = render(form(null));

    rerender(form(MESSAGE));

    const email = screen.getByRole('textbox', { name: /Email address/ });
    expect(await screen.findByText(MESSAGE)).toBeDefined();
    expect(email.getAttribute('aria-invalid')).toBe('true');
    expect(screen.queryByRole('alert', { name: MESSAGE })).toBeNull();
  });

  it('RFC-OAEV-0025/TST-009 clears a refusal when the account type changes', async () => {
    const { rerender } = render(form(null));
    rerender(form(MESSAGE));
    await screen.findByText(MESSAGE);

    fireEvent.click(screen.getByRole('button', { name: /Service account/ }));

    await waitFor(() => expect(screen.queryByText(MESSAGE)).toBeNull());
  });

  it('RFC-OAEV-0025/TST-009 clears a refusal when the email is corrected after a submission', async () => {
    const onSubmit = vi.fn();
    const view = (errorMessage: string | null) => (
      <UserForm editing={false} scope="TENANT" onSubmit={onSubmit} handleClose={() => {}} errorMessage={errorMessage} />
    );
    const { rerender } = render(view(null));
    const email = screen.getByRole('textbox', { name: /Email address/ });
    fireEvent.change(email, { target: { value: 'bob@example.com' } });
    fireEvent.click(screen.getByRole('button', { name: 'Create' }));
    await waitFor(() => expect(onSubmit).toHaveBeenCalled());
    rerender(view(MESSAGE));
    await screen.findByText(MESSAGE);

    fireEvent.change(email, { target: { value: 'alice@example.com' } });

    await waitFor(() => expect(screen.queryByText(MESSAGE)).toBeNull());
  });

  it('offers an initial password to a platform administrator only', () => {
    const { unmount } = render(form(null));
    expect(screen.queryByRole('switch', { name: 'Set an initial password' })).toBeNull();
    unmount();

    me.user_is_platform_administrator = true;
    render(form(null));

    expect(screen.getByRole('switch', { name: 'Set an initial password' })).toBeDefined();
  });

  it('sends the initial password with its change required by default', async () => {
    me.user_is_platform_administrator = true;
    const onSubmit = vi.fn();
    render(<UserForm editing={false} scope="PLATFORM" onSubmit={onSubmit} handleClose={() => {}} />);
    fireEvent.change(screen.getByRole('textbox', { name: /Email address/ }), { target: { value: 'bob@example.com' } });
    fireEvent.click(screen.getByRole('switch', { name: 'Set an initial password' }));
    fireEvent.change(await screen.findByLabelText(/^Password/), { target: { value: 'first' } });
    fireEvent.change(screen.getByLabelText(/^Confirmation/), { target: { value: 'other' } });
    fireEvent.click(screen.getByRole('button', { name: 'Create' }));
    expect(await screen.findByText('Passwords do no match')).toBeDefined();
    expect(onSubmit).not.toHaveBeenCalled();

    fireEvent.change(screen.getByLabelText(/^Confirmation/), { target: { value: 'first' } });
    fireEvent.click(screen.getByRole('button', { name: 'Create' }));

    await waitFor(() => expect(onSubmit).toHaveBeenCalledWith(expect.objectContaining({
      user_plain_password: 'first',
      user_password_change_required: true,
    })));
    expect(onSubmit.mock.calls[0][0]).not.toHaveProperty('password_confirmation');
  });

  it('sends no password when the emailed code is kept', async () => {
    me.user_is_platform_administrator = true;
    const onSubmit = vi.fn();
    render(<UserForm editing={false} scope="PLATFORM" onSubmit={onSubmit} handleClose={() => {}} />);
    fireEvent.change(screen.getByRole('textbox', { name: /Email address/ }), { target: { value: 'bob@example.com' } });
    fireEvent.click(screen.getByRole('button', { name: 'Create' }));

    await waitFor(() => expect(onSubmit).toHaveBeenCalled());
    expect(onSubmit.mock.calls[0][0]).not.toHaveProperty('user_plain_password');
  });
});
