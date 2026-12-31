import { type FunctionComponent, useCallback, useMemo, useState } from 'react';

import { type UserScope } from '../../../../../actions/users/users-helper';
import ButtonPopover from '../../../../../components/common/ButtonPopover';
import DialogDelete from '../../../../../components/common/DialogDelete';
import { useFormatter } from '../../../../../components/i18n';
import { type UserInput, type UserOutput } from '../../../../../utils/api-types';
import useAuth from '../../../../../utils/hooks/useAuth';
import { useAbility } from '../../../../../utils/permissions/permissionsContext';
import { type Actions, PERMISSION_REQUIRED, type Subjects } from '../../../../../utils/permissions/types';
import passwordNotManagedHere from './passwordNotManagedHere';
import UserPasswordUpdate from './UserPasswordUpdate';
import UserUpdate from './UserUpdate';

type ActionType = 'Update' | 'Delete';

interface UserPopoverProps {
  user: UserOutput;
  actions?: ActionType[];
  onSubmitUpdate: (data: UserInput) => void;
  onSubmitDelete: () => void;
  deleteMessage?: string;
  scope?: UserScope;
  permissions: {
    manage: [Actions, Subjects];
    delete: [Actions, Subjects];
  };
  inList?: boolean;
}

const UserPopover: FunctionComponent<UserPopoverProps> = ({
  user,
  actions = [],
  onSubmitUpdate,
  onSubmitDelete,
  deleteMessage,
  scope = 'TENANT',
  permissions,
  inList = false,
}) => {
  const { t } = useFormatter();
  const ability = useAbility();
  const { me } = useAuth();

  // Edition
  const [isEditOpen, setIsEditOpen] = useState(false);
  const handleOpenEdit = useCallback(() => setIsEditOpen(true), []);
  const handleCloseEdit = useCallback(() => setIsEditOpen(false), []);

  const handleUpdate = useCallback((data: UserInput) => {
    onSubmitUpdate(data);
    handleCloseEdit();
  }, [onSubmitUpdate, handleCloseEdit]);

  // Password: only a platform administrator sets it, whatever the scope of the screen.
  const canSetPassword = me.user_is_platform_administrator === true
    && user.user_type !== 'SERVICE'
    && user.user_id !== me.user_id;
  const [isPasswordOpen, setIsPasswordOpen] = useState(false);
  const handleOpenPassword = useCallback(() => setIsPasswordOpen(true), []);
  const handleClosePassword = useCallback(() => setIsPasswordOpen(false), []);

  // Deletion
  const [isDeleteOpen, setIsDeleteOpen] = useState(false);
  const handleOpenDelete = useCallback(() => setIsDeleteOpen(true), []);
  const handleCloseDelete = useCallback(() => setIsDeleteOpen(false), []);

  const handleDelete = useCallback(() => {
    onSubmitDelete();
    handleCloseDelete();
  }, [onSubmitDelete, handleCloseDelete]);

  // Entries
  const entries = useMemo(() => {
    const canManage = ability.can(permissions.manage[0], permissions.manage[1]);
    const canDelete = ability.can(permissions.delete[0], permissions.delete[1]);
    const result: {
      label: string;
      action: () => void;
      userRight: boolean;
      disabled: boolean;
      disabledMessage: string;
    }[] = [];
    if (actions.includes('Update')) {
      result.push({
        label: t('Update'),
        action: handleOpenEdit,
        userRight: true,
        disabled: !canManage,
        disabledMessage: PERMISSION_REQUIRED,
      });
    }
    if (canSetPassword) {
      const reason = passwordNotManagedHere(user);
      result.push({
        label: t('Update password'),
        action: handleOpenPassword,
        userRight: true,
        disabled: reason !== null,
        disabledMessage: reason ?? '',
      });
    }
    if (actions.includes('Delete')) {
      result.push({
        label: t('Delete'),
        action: handleOpenDelete,
        userRight: true,
        disabled: !canDelete,
        disabledMessage: PERMISSION_REQUIRED,
      });
    }
    return result;
  }, [actions, ability, permissions, user, canSetPassword, handleOpenEdit, handleOpenPassword, handleOpenDelete, t]);

  return (
    <>
      {entries.length > 0 && <ButtonPopover entries={entries} variant={inList ? 'icon' : 'toggle'} />}
      {actions.includes('Update') && (
        <UserUpdate
          user={user}
          open={isEditOpen}
          onClose={handleCloseEdit}
          onSubmit={handleUpdate}
          scope={scope}
        />
      )}
      {canSetPassword && (
        <UserPasswordUpdate
          userId={user.user_id}
          open={isPasswordOpen}
          onClose={handleClosePassword}
        />
      )}
      {actions.includes('Delete') && (
        <DialogDelete
          open={isDeleteOpen}
          handleClose={handleCloseDelete}
          handleSubmit={handleDelete}
          text={deleteMessage ?? t('Do you want to delete this user?')}
        />
      )}
    </>
  );
};

export default UserPopover;
