import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { type ReactNode } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import UserPopover from '../../../../../admin/components/settings/users/tenant_users/UserPopover';
import { type UserOutput } from '../../../../../utils/api-types';

const { me, setPlatformUserPassword } = vi.hoisted(() => ({
  me: {
    user_id: 'me',
    user_is_platform_administrator: true,
  },
  setPlatformUserPassword: vi.fn(() => ({})),
}));

interface DrawerProps {
  open: boolean;
  children: ReactNode;
}

interface Entry {
  label: string;
  action: () => void;
  disabled?: boolean;
  disabledMessage?: string;
}

vi.mock('../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (value: string) => value }) }));
vi.mock('../../../../../utils/hooks/useAuth', () => ({ default: () => ({ me }) }));
vi.mock('../../../../../utils/hooks', () => ({ useAppDispatch: () => (action: unknown) => Promise.resolve(action) }));
vi.mock('../../../../../utils/permissions/permissionsContext', () => ({ useAbility: () => ({ can: () => true }) }));
vi.mock('../../../../../actions/platform/users/platform-user-action', () => ({ setPlatformUserPassword }));
vi.mock('../../../../../admin/components/settings/users/tenant_users/UserUpdate', () => ({ default: () => null }));
vi.mock('../../../../../components/common/DialogDelete', () => ({ default: () => null }));
vi.mock('../../../../../components/common/Drawer', () => ({ default: ({ open, children }: DrawerProps) => (open ? children : null) }));
vi.mock('../../../../../components/common/ButtonPopover', () => ({
  default: ({ entries }: { entries: Entry[] }) => entries.map(entry => (
    <button key={entry.label} type="button" disabled={entry.disabled} title={entry.disabledMessage} onClick={entry.action}>
      {entry.label}
    </button>
  )),
}));

const renderFor = (user: Partial<UserOutput>) => render(
  <UserPopover
    user={{
      user_id: 'u1',
      user_email: 'u1@example.com',
      user_type: 'STANDARD',
      ...user,
    } as UserOutput}
    actions={[]}
    onSubmitUpdate={() => {}}
    onSubmitDelete={() => {}}
    permissions={{
      manage: ['MANAGE', 'TENANT_USERS_GROUPS_AND_ROLES'],
      delete: ['DELETE', 'TENANT_USERS_GROUPS_AND_ROLES'],
    }}
  />,
);

describe('UserPopover password action', () => {
  afterEach(() => {
    cleanup();
    vi.clearAllMocks();
    me.user_is_platform_administrator = true;
  });

  it('is offered to a platform administrator only', () => {
    me.user_is_platform_administrator = false;
    renderFor({});

    expect(screen.queryByRole('button', { name: 'Update password' })).toBeNull();
  });

  it('is not offered on a service account nor on oneself', () => {
    renderFor({ user_type: 'SERVICE' });
    renderFor({ user_id: 'me' });

    expect(screen.queryByRole('button', { name: 'Update password' })).toBeNull();
  });

  it('is disabled with its reason on an account that signs in with SSO', () => {
    renderFor({ user_sso_managed: true });

    const action = screen.getByRole('button', { name: 'Update password' });
    expect(action.hasAttribute('disabled')).toBe(true);
    expect(action.getAttribute('title')).toContain('signs in with SSO');
  });

  it('sets the password and requires its change by default', async () => {
    renderFor({});
    fireEvent.click(screen.getByRole('button', { name: 'Update password' }));
    expect(await screen.findByText('u1@example.com')).toBeDefined();
    fireEvent.change(await screen.findByLabelText(/^New password/), { target: { value: 'first' } });
    fireEvent.change(screen.getByLabelText(/^Confirmation/), { target: { value: 'first' } });
    fireEvent.click(screen.getByRole('button', { name: 'Update' }));

    await waitFor(() => expect(setPlatformUserPassword).toHaveBeenCalledWith('u1', {
      password: 'first',
      password_validation: 'first',
      password_change_required: true,
    }));
  });
});
