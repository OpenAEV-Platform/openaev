import { type FunctionComponent, useCallback } from 'react';

import { type UserScope } from '../../../../../actions/users/users-helper';
import ButtonCreate from '../../../../../components/common/ButtonCreate';
import useDialog from '../../../../../components/common/dialog/useDialog';
import Drawer from '../../../../../components/common/Drawer';
import { useFormatter } from '../../../../../components/i18n';
import { type UserInput } from '../../../../../utils/api-types';
import UserForm from './UserForm';

interface UserCreateProps {
  /** Resolves with false to keep the form open. */
  onSubmit: (data: UserInput) => Promise<boolean | void> | void;
  onClose?: () => void;
  errorMessage?: string | null;
  scope: UserScope;
  disabled?: boolean;
  disabledMessage?: string;
}

const UserCreate: FunctionComponent<UserCreateProps> = ({
  onSubmit,
  onClose,
  errorMessage,
  scope,
  disabled,
  disabledMessage,
}) => {
  const { t } = useFormatter();
  const { open, handleOpen, handleClose } = useDialog();

  const handleDrawerClose = useCallback(() => {
    onClose?.();
    handleClose();
  }, [onClose, handleClose]);

  const handleSubmit = useCallback(
    (data: UserInput) => {
      return Promise.resolve(onSubmit(data)).then((shouldClose) => {
        if (shouldClose !== false) handleDrawerClose();
      });
    },
    [onSubmit, handleDrawerClose],
  );

  return (
    <>
      <ButtonCreate onClick={handleOpen} disabled={disabled} disabledMessage={disabledMessage} />
      <Drawer
        open={open}
        handleClose={handleDrawerClose}
        title={scope === 'TENANT' ? t('Create a new user') : t('Create a platform user')}
      >
        <UserForm
          editing={false}
          onSubmit={handleSubmit}
          handleClose={handleDrawerClose}
          errorMessage={errorMessage}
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
