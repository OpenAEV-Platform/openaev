import { useCallback, useRef, useState } from 'react';

import { addTenantUser } from '../../../../../../actions/users/User';
import { type UserResult } from '../../../../../../actions/users/users-helper';
import { type User, type UserInput } from '../../../../../../utils/api-types';
import { notifyErrorHandler } from '../../../../../../utils/error/errorHandlerUtil';
import { useAppDispatch } from '../../../../../../utils/hooks';

const OUTSIDE_TENANT = 'USER_EXISTS_OUTSIDE_TENANT';
const REFUSAL_MESSAGES: Record<string, string> = {
  'USER_ALREADY_MEMBER': 'A user with this email already exists.',
  'USER_TYPE_MISMATCH': 'This email is already used by an account of another type, outside this tenant. Change the account type to add it.',
  // The 403 of an account outside the tenant, whose message is its only code.
  'This account can only be added to this tenant or changed by a platform administrator.':
    'This account can only be added to this tenant or changed by a platform administrator.',
};

interface Confirmation {
  data: UserInput;
  close: (added: boolean) => void;
}

/**
 * Adds a user to the tenant, asking the API to refuse an existing account so that nobody is attached
 * without being told. `submit` resolves with whether the creation form can close: for an account
 * outside the tenant, only once the confirmation is answered. `discard` forgets the form being closed.
 */
const useAddTenantUser = (onCreate?: (user: User) => void) => {
  const dispatch = useAppDispatch();
  const [errorMessage, setErrorMessage] = useState<string | null>(null);
  const [confirmation, setConfirmation] = useState<Confirmation | null>(null);

  // Bumped when the form closes, so that a late answer does not act on the next one.
  const formRef = useRef(0);

  const add = useCallback(async (data: UserInput, rejectExisting: boolean) => {
    const result: UserResult = await dispatch(addTenantUser(data, rejectExisting));
    // A request retried after a 503 answers without the normalized entities.
    if (result?.entities?.users) onCreate?.(result.entities.users[result.result]);
  }, [dispatch, onCreate]);

  const submit = useCallback(async (data: UserInput): Promise<boolean> => {
    const form = formRef.current;
    setErrorMessage(null);
    try {
      await add(data, true);
      return form === formRef.current;
    } catch (error) {
      const code = (error as Error).message;
      const closed = form !== formRef.current;
      if (closed && (code === OUTSIDE_TENANT || REFUSAL_MESSAGES[code])) {
        return false;
      }
      if (code === OUTSIDE_TENANT) {
        return new Promise<boolean>(close => setConfirmation({
          data,
          close,
        }));
      }
      if (REFUSAL_MESSAGES[code]) {
        setErrorMessage(REFUSAL_MESSAGES[code]);
      } else {
        notifyErrorHandler(error as Parameters<typeof notifyErrorHandler>[0]);
      }
      return false;
    }
  }, [add]);

  const answer = useCallback((added: boolean) => {
    confirmation?.close(added);
    setConfirmation(null);
  }, [confirmation]);

  const confirm = useCallback(async () => {
    if (!confirmation) return;
    try {
      await add(confirmation.data, false);
      answer(true);
    } catch (error) {
      notifyErrorHandler(error as Parameters<typeof notifyErrorHandler>[0]);
      answer(false);
    }
  }, [add, answer, confirmation]);

  return {
    submit,
    confirm,
    cancel: useCallback(() => answer(false), [answer]),
    discard: useCallback(() => {
      formRef.current += 1;
      setErrorMessage(null);
    }, []),
    errorMessage,
    confirmationOpen: confirmation !== null,
  };
};

export default useAddTenantUser;
