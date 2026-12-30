import { type FunctionComponent, useCallback } from 'react';

import { addUser } from '../../../../../actions/users/User';
import { type UserResult } from '../../../../../actions/users/users-helper';
import { type User, type UserInput } from '../../../../../utils/api-types';
import { useAppDispatch } from '../../../../../utils/hooks';
import UserCreate from './UserCreate';

interface CreateUserProps {
  onCreate?: (user: User) => void;
  disabled?: boolean;
  disabledMessage?: string;
}

const CreateUser: FunctionComponent<CreateUserProps> = ({ onCreate, disabled, disabledMessage }) => {
  const dispatch = useAppDispatch();

  const handleSubmit = useCallback(
    (data: UserInput) => {
      const inputValues = { ...data };
      return dispatch(addUser(inputValues)).then((result: UserResult) => {
        if (result?.entities?.users && onCreate) {
          const userCreated = result.entities.users[result.result];
          onCreate(userCreated);
        }
      });
    },
    [dispatch, onCreate],
  );

  return (
    <UserCreate
      onSubmit={handleSubmit}
      scope="TENANT"
      disabled={disabled}
      disabledMessage={disabledMessage}
    />
  );
};

export default CreateUser;
