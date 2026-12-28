import { type FunctionComponent, useCallback } from 'react';

import { type UserScope } from '../../../../../actions/users/users-helper';
import ButtonCreate from '../../../../../components/common/ButtonCreate';
import useDialog from '../../../../../components/common/dialog/useDialog';
import Drawer from '../../../../../components/common/Drawer';
import { useFormatter } from '../../../../../components/i18n';
import { type UserInput } from '../../../../../utils/api-types';
import UserForm from './UserForm';

interface UserCreateProps {
  onSubmit: (data: UserInput) => Promise<void> | void;
  scope: UserScope;
  disabled?: boolean;
  disabledMessage?: string;
}

const UserCreate: FunctionComponent<UserCreateProps> = ({
  onSubmit,
  scope,
  disabled,
  disabledMessage,
}) => {
  const { t } = useFormatter();
  const { open, handleOpen, handleClose } = useDialog();

  const handleSubmit = useCallback(
    (data: UserInput) => {
      return Promise.resolve(onSubmit(data)).then((result) => {
        handleClose();
        return result;
      });
    },
    [onSubmit, handleClose],
  );

  return (
    <>
      <ButtonCreate onClick={handleOpen} disabled={disabled} disabledMessage={disabledMessage} />
      <Drawer
        open={open}
        handleClose={handleClose}
        title={scope === 'TENANT' ? t('Create a new user') : t('Create a platform user')}
      >
        <UserForm
          editing={false}
          onSubmit={handleSubmit}
          handleClose={handleClose}
          initialValues={{
            user_tags: [],
            user_type: 'STANDARD',
          }}
          scope={scope}
        />
      </Drawer>
    </>
  );
};

export default UserCreate;
