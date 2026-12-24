import { type FunctionComponent, useState } from 'react';

import { deleteGroup, fetchGroup, updateGroupInformation, updateGroupMarkings, updateGroupRoles, updateGroupUsers } from '../../../../../actions/Group';
import { type UserHelper } from '../../../../../actions/helper';
import { fetchUsers } from '../../../../../actions/users/User';
import ButtonPopover, { type VariantButtonPopover } from '../../../../../components/common/ButtonPopover';
import Drawer from '../../../../../components/common/Drawer';
import { useFormatter } from '../../../../../components/i18n';
import { useHelper } from '../../../../../store';
import { type TenantGroupOutput } from '../../../../../utils/api-types';
import { useAppDispatch } from '../../../../../utils/hooks';
import { pick } from '../../../../../utils/object';
import { useAbility } from '../../../../../utils/permissions/permissionsContext';
import { ACTIONS, PERMISSION_REQUIRED, SUBJECTS } from '../../../../../utils/permissions/types';
import RoleScopeProvider from '../../roles/RoleScopeProvider';
import GroupDeleteDialog from '../GroupDeleteDialog';
import GroupManageMarkings from '../GroupManageMarkings';
import GroupManageRoles from '../GroupManageRoles';
import GroupManageUsers from '../GroupManageUsers';
import GroupManageGrants from './grants/GroupManageGrants';
import GroupForm, { type TenantGroupFormInput } from './GroupForm';

interface Props {
  group: TenantGroupOutput;
  groupUsersIds: string[];
  groupRolesIds: string[];
  groupMarkingIds: string[];
  markingEnabled?: boolean;
  /** `toggle` in a detail header — the 36px kebab that lines up with the header controls. */
  variant?: VariantButtonPopover;
  onUpdate?: (group: TenantGroupOutput) => void;
  onDelete?: (groupId: string) => void;
}

// The group actions are not typed: they resolve to the normalized entities of the store.
interface GroupActionResult {
  result?: string;
  entities: { groups: Record<string, TenantGroupOutput> };
}

const GroupPopover: FunctionComponent<Props> = ({
  group,
  groupUsersIds,
  groupRolesIds,
  groupMarkingIds,
  markingEnabled,
  variant = 'icon',
  onUpdate,
  onDelete,
}) => {
  // Standard hooks
  const { t } = useFormatter();
  const dispatch = useAppDispatch();
  const ability = useAbility();
  const { usersMap } = useHelper((helper: UserHelper) => ({ usersMap: helper.getUsersMap() }));

  const [openDelete, setOpenDelete] = useState(false);
  const [usersLoaded, setUsersLoaded] = useState(false);
  const [openEdit, setOpenEdit] = useState(false);
  const [openUsers, setOpenUsers] = useState(false);
  const [openRoles, setOpenRoles] = useState(false);
  const [openGrants, setOpenGrants] = useState(false);
  const [openMarkings, setOpenMarkings] = useState(false);
  const [usersIds, setUsersIds] = useState(groupUsersIds);
  const [rolesIds, setRolesIds] = useState(groupRolesIds);
  const [markingIds, setMarkingIds] = useState(groupMarkingIds);

  const handleOpenUsers = () => {
    setUsersIds(groupUsersIds);
    setOpenUsers(true);
  };

  const handleOpenRoles = () => {
    setRolesIds(groupRolesIds);
    setOpenRoles(true);
  };

  const handleOpenMarkings = () => {
    setMarkingIds(groupMarkingIds);
    setOpenMarkings(true);
  };

  // Loaded on each opening: the Groups list does not load the users, and they may have changed.
  const handleOpenDelete = () => {
    setUsersLoaded(false);
    setOpenDelete(true);
    dispatch(fetchUsers())
      .then(() => setUsersLoaded(true))
      // Already notified by the action: the deletion is just not offered.
      .catch(() => {});
  };

  const fetchAndUpdateGroup = () => {
    dispatch(fetchGroup(group.group_id)).then((result: GroupActionResult) => {
      onUpdate?.(result.entities.groups[group.group_id]);
    });
  };

  const onSubmitEdit = (data: TenantGroupFormInput) => dispatch(updateGroupInformation(group.group_id, data))
    .then((result: GroupActionResult) => {
      if (!result.result) {
        return result;
      }
      onUpdate?.(result.entities.groups[result.result]);
      return setOpenEdit(false);
    });

  const submitUpdateUsers = (userIds: string[]) => {
    dispatch(updateGroupUsers(group.group_id, { group_users: userIds })).then(fetchAndUpdateGroup);
    setOpenUsers(false);
  };

  const submitUpdateRoles = (roleIds: string[]) => {
    dispatch(updateGroupRoles(group.group_id, { group_roles: roleIds })).then(fetchAndUpdateGroup);
    setOpenRoles(false);
  };

  const submitUpdateMarkings = (newMarkingIds: string[], autoNewMarking: boolean) => {
    dispatch(updateGroupMarkings(group.group_id, {
      group_markings: newMarkingIds,
      group_auto_new_marking: autoNewMarking,
    })).then(fetchAndUpdateGroup);
    setOpenMarkings(false);
  };

  const submitDelete = () => {
    dispatch(deleteGroup(group.group_id)).then(() => {
      onDelete?.(group.group_id);
    });
    setOpenDelete(false);
  };

  // Reading the group is enough to open the menu; the actions inside are greyed out instead,
  // each carrying the shared "Permission required" tooltip.
  const canManage = ability.can(ACTIONS.MANAGE, SUBJECTS.TENANT_USERS_GROUPS_AND_ROLES);
  const canDelete = ability.can(ACTIONS.DELETE, SUBJECTS.TENANT_USERS_GROUPS_AND_ROLES);
  const entries = [
    {
      label: 'Update',
      action: () => setOpenEdit(true),
      disabled: !canManage,
    },
    {
      label: 'Manage users',
      action: handleOpenUsers,
      disabled: !canManage,
    },
    {
      label: 'Manage grants',
      action: () => setOpenGrants(true),
      disabled: !canManage,
    },
    {
      label: 'Manage roles',
      action: handleOpenRoles,
      disabled: !canManage,
    },
    // With the MARKING feature flag off, this entry must not even be rendered - not merely
    // disabled - so no marking-related UI leaks anywhere in the app.
    ...(markingEnabled
      ? [{
          label: 'Manage markings',
          action: handleOpenMarkings,
          disabled: !canManage,
        }]
      : []),
    {
      label: 'Delete',
      action: handleOpenDelete,
      disabled: !canDelete,
    },
  ].map(entry => ({
    ...entry,
    userRight: true,
    disabledMessage: PERMISSION_REQUIRED,
  }));

  return (
    <>
      <ButtonPopover entries={entries} variant={variant} />
      <GroupDeleteDialog
        open={openDelete}
        groupName={group.group_name}
        members={usersLoaded ? groupUsersIds.flatMap(userId => usersMap[userId] ?? []) : null}
        confirmationText={t('Do you want to delete this group?')}
        confirmationColor="error"
        onClose={() => setOpenDelete(false)}
        onDelete={submitDelete}
      />
      <Drawer
        open={openEdit}
        handleClose={() => setOpenEdit(false)}
        title={`${t('Update')} ${group.group_name}`}
      >
        <GroupForm
          initialValues={pick(group, ['group_name', 'group_description', 'group_default_user_assign'])}
          editing
          onSubmit={onSubmitEdit}
          onCancel={() => setOpenEdit(false)}
        />
      </Drawer>
      <RoleScopeProvider scope="TENANT">
        <GroupManageUsers
          initialState={usersIds}
          groupRoleIds={rolesIds}
          groupName={group.group_name}
          open={openUsers}
          onClose={() => setOpenUsers(false)}
          onSubmit={submitUpdateUsers}
        />
        <GroupManageRoles
          initialState={rolesIds}
          groupName={group.group_name}
          open={openRoles}
          onClose={() => setOpenRoles(false)}
          onSubmit={submitUpdateRoles}
        />
      </RoleScopeProvider>
      {markingEnabled && (
        <GroupManageMarkings
          initialState={markingIds}
          initialAutoNewMarking={!!group.group_auto_new_marking}
          groupName={group.group_name}
          open={openMarkings}
          onClose={() => setOpenMarkings(false)}
          onSubmit={submitUpdateMarkings}
        />
      )}
      <GroupManageGrants
        group={group}
        openGrants={openGrants}
        handleCloseGrants={() => setOpenGrants(false)}
        fetchAndUpdateGroup={fetchAndUpdateGroup}
      />
    </>
  );
};

export default GroupPopover;
