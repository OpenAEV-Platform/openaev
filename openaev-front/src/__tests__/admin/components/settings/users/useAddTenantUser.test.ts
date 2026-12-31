import { act, renderHook } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';

import useAddTenantUser from '../../../../../admin/components/settings/users/tenant_users/hooks/useAddTenantUser';

const { mockAddTenantUser, mockNotifyError } = vi.hoisted(() => ({
  mockAddTenantUser: vi.fn(),
  mockNotifyError: vi.fn(),
}));

vi.mock('../../../../../actions/users/User', () => ({ addTenantUser: mockAddTenantUser }));
vi.mock('../../../../../utils/hooks', () => ({ useAppDispatch: () => (action: unknown) => action }));
vi.mock('../../../../../utils/error/errorHandlerUtil', () => ({ notifyErrorHandler: mockNotifyError }));

const INPUT = { user_email: 'bob@example.com' };
const CREATED = { user_id: 'bob' };
const SAVED = {
  entities: { users: { bob: CREATED } },
  result: 'bob',
};
const refusal = (message: string) => Promise.reject(Object.assign(new Error(message), { status: 409 }));

const setup = () => {
  const onCreate = vi.fn();
  const { result } = renderHook(() => useAddTenantUser(onCreate));
  return {
    onCreate,
    result,
  };
};

describe('useAddTenantUser', () => {
  beforeEach(() => vi.clearAllMocks());

  it('RFC-OAEV-0025/TST-006 asks to reject an existing account and lists a new one once', async () => {
    mockAddTenantUser.mockResolvedValue(SAVED);
    const { result, onCreate } = setup();

    let close;
    await act(async () => {
      close = await result.current.submit(INPUT);
    });

    expect(mockAddTenantUser).toHaveBeenCalledWith(INPUT, true);
    expect(onCreate).toHaveBeenCalledExactlyOnceWith(CREATED);
    expect(close).toBe(true);
  });

  it.each([
    ['USER_ALREADY_MEMBER', 'A user with this email already exists.'],
    ['USER_TYPE_MISMATCH', 'This email is already used by an account of another type, outside this tenant. Change the account type to add it.'],
    [
      'This account can only be added to this tenant or changed by a platform administrator.',
      'This account can only be added to this tenant or changed by a platform administrator.',
    ],
  ])('RFC-OAEV-0025/TST-007 keeps the form open with a message on %s', async (code, message) => {
    mockAddTenantUser.mockImplementation(() => refusal(code));
    const { result, onCreate } = setup();

    let close;
    await act(async () => {
      close = await result.current.submit(INPUT);
    });

    expect(close).toBe(false);
    expect(result.current.errorMessage).toBe(message);
    expect(onCreate).not.toHaveBeenCalled();
    expect(mockNotifyError).not.toHaveBeenCalled();
  });

  it('RFC-OAEV-0025/TST-005 adds the account once after the confirmation', async () => {
    mockAddTenantUser.mockImplementationOnce(() => refusal('USER_EXISTS_OUTSIDE_TENANT')).mockResolvedValue(SAVED);
    const { result, onCreate } = setup();

    let submitted: Promise<boolean> | undefined;
    await act(async () => {
      submitted = result.current.submit(INPUT);
    });
    expect(result.current.confirmationOpen).toBe(true);
    await act(async () => {
      await result.current.confirm();
    });

    expect(mockAddTenantUser).toHaveBeenLastCalledWith(INPUT, false);
    expect(onCreate).toHaveBeenCalledExactlyOnceWith(CREATED);
    expect(await submitted).toBe(true);
    expect(result.current.confirmationOpen).toBe(false);
  });

  it('RFC-OAEV-0025/TST-005 keeps the form open when the confirmation is cancelled', async () => {
    mockAddTenantUser.mockImplementation(() => refusal('USER_EXISTS_OUTSIDE_TENANT'));
    const { result, onCreate } = setup();

    let submitted: Promise<boolean> | undefined;
    await act(async () => {
      submitted = result.current.submit(INPUT);
    });
    act(() => result.current.cancel());

    expect(await submitted).toBe(false);
    expect(mockAddTenantUser).toHaveBeenCalledTimes(1);
    expect(onCreate).not.toHaveBeenCalled();
  });

  it('RFC-OAEV-0025/TST-005 notifies and keeps the form open when the confirmed add fails', async () => {
    mockAddTenantUser.mockImplementationOnce(() => refusal('USER_EXISTS_OUTSIDE_TENANT'))
      .mockImplementation(() => refusal('boom'));
    const { result, onCreate } = setup();

    let submitted: Promise<boolean> | undefined;
    await act(async () => {
      submitted = result.current.submit(INPUT);
    });
    await act(async () => {
      await result.current.confirm();
    });

    expect(await submitted).toBe(false);
    expect(mockNotifyError).toHaveBeenCalledTimes(1);
    expect(onCreate).not.toHaveBeenCalled();
  });

  it('RFC-OAEV-0025/TST-005 notifies and keeps the form open when the creation fails otherwise', async () => {
    mockAddTenantUser.mockImplementation(() => refusal('boom'));
    const { result, onCreate } = setup();

    let close;
    await act(async () => {
      close = await result.current.submit(INPUT);
    });

    expect(close).toBe(false);
    expect(mockNotifyError).toHaveBeenCalledTimes(1);
    expect(result.current.errorMessage).toBeNull();
    expect(onCreate).not.toHaveBeenCalled();
  });

  it.each(['USER_EXISTS_OUTSIDE_TENANT', 'USER_ALREADY_MEMBER'])('RFC-OAEV-0025/TST-005 ignores a %s answered after the form was closed', async (code) => {
    let answer: () => void = () => {};
    mockAddTenantUser.mockImplementation(() => new Promise((_, reject) => {
      answer = () => reject(new Error(code));
    }));
    const { result } = setup();

    let submitted: Promise<boolean> | undefined;
    act(() => {
      submitted = result.current.submit(INPUT);
    });
    act(() => result.current.discard());
    await act(async () => answer());

    expect(result.current.confirmationOpen).toBe(false);
    expect(result.current.errorMessage).toBeNull();
    expect(await submitted).toBe(false);
  });

  it('RFC-OAEV-0025/TST-006 lists a user created after the form was closed without closing the next form', async () => {
    let answer: () => void = () => {};
    mockAddTenantUser.mockImplementation(() => new Promise((resolve) => {
      answer = () => resolve(SAVED);
    }));
    const { result, onCreate } = setup();

    let submitted: Promise<boolean> | undefined;
    act(() => {
      submitted = result.current.submit(INPUT);
    });
    act(() => result.current.discard());
    await act(async () => answer());

    expect(onCreate).toHaveBeenCalledExactlyOnceWith(CREATED);
    expect(await submitted).toBe(false);
  });

  it('RFC-OAEV-0025/TST-006 closes the form without an error when a retried request answers in another format', async () => {
    mockAddTenantUser.mockResolvedValue({ user_id: 'bob' });
    const { result, onCreate } = setup();

    let close;
    await act(async () => {
      close = await result.current.submit(INPUT);
    });

    expect(close).toBe(true);
    expect(onCreate).not.toHaveBeenCalled();
    expect(mockNotifyError).not.toHaveBeenCalled();
  });

  it('RFC-OAEV-0025/TST-010 still lists the account when the dialog is closed while Add is pending', async () => {
    let answer: () => void = () => {};
    mockAddTenantUser.mockImplementationOnce(() => refusal('USER_EXISTS_OUTSIDE_TENANT'))
      .mockImplementation(() => new Promise((resolve) => {
        answer = () => resolve(SAVED);
      }));
    const { result, onCreate } = setup();

    let submitted: Promise<boolean> | undefined;
    await act(async () => {
      submitted = result.current.submit(INPUT);
    });
    let confirmed: Promise<void> | undefined;
    act(() => {
      confirmed = result.current.confirm();
    });
    act(() => result.current.cancel());
    await act(async () => {
      answer();
      await confirmed;
    });

    expect(onCreate).toHaveBeenCalledExactlyOnceWith(CREATED);
    expect(result.current.confirmationOpen).toBe(false);
    expect(await submitted).toBe(false);
  });
});
