import { type FunctionComponent, useCallback } from 'react';

import { setPlatformUserPassword } from '../../../../../actions/platform/users/platform-user-action';
import Drawer from '../../../../../components/common/Drawer';
import { useFormatter } from '../../../../../components/i18n';
import { isReferentialError } from '../../../../../utils/Action';
import { type AdminPasswordInput, type UserOutput } from '../../../../../utils/api-types';
import { useAppDispatch } from '../../../../../utils/hooks';
import UserPasswordForm from './UserPasswordForm';

interface UserPasswordUpdateProps {
  user: UserOutput;
  open: boolean;
  onClose: () => void;
}

const UserPasswordUpdate: FunctionComponent<UserPasswordUpdateProps> = ({ user, open, onClose }) => {
  const { t } = useFormatter();
  const dispatch = useAppDispatch();

  const handleSubmit = useCallback(async (data: AdminPasswordInput) => {
    const result: unknown = await dispatch(setPlatformUserPassword(user.user_id, data));
    if (!isReferentialError(result)) onClose();
  }, [dispatch, user.user_id, onClose]);

  return (
    <Drawer open={open} handleClose={onClose} title={t('Update password')}>
      <UserPasswordForm email={user.user_email} onSubmit={handleSubmit} handleClose={onClose} />
    </Drawer>
  );
};

export default UserPasswordUpdate;
