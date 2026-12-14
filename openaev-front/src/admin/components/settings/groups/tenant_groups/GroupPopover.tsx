import { Button } from '@filigran/design-system';
import { Dialog, DialogActions, DialogContent, DialogContentText } from '@mui/material';
import { Component, type ComponentType } from 'react';
import { connect } from 'react-redux';

import { deleteGroup, fetchGroup, updateGroupInformation, updateGroupMarkings, updateGroupRoles, updateGroupUsers } from '../../../../../actions/Group';
import ButtonPopover, { type VariantButtonPopover } from '../../../../../components/common/ButtonPopover';
import Drawer from '../../../../../components/common/Drawer';
import Transition from '../../../../../components/common/Transition';
import inject18n from '../../../../../components/i18n';
import type { TenantGroupOutput } from '../../../../../utils/api-types';
import { pick } from '../../../../../utils/object';
import type { AppAbility } from '../../../../../utils/permissions/ability';
import { withAbility } from '../../../../../utils/permissions/permissionsContext';
import { ACTIONS, PERMISSION_REQUIRED, SUBJECTS } from '../../../../../utils/permissions/types';
import RoleScopeProvider from '../../roles/RoleScopeProvider';
import GroupManageMarkings from '../GroupManageMarkings';
import GroupManageRoles from '../GroupManageRoles';
import GroupManageUsers from '../GroupManageUsers';
import PROTECTED_GROUP_MESSAGE from '../protectedGroupMessage';
import GroupManageGrants from './grants/GroupManageGrants';
import GroupForm, { type TenantGroupFormInput } from './GroupForm';

// The group actions are untyped thunks of actions/Group.js: each resolves to the normalized result
interface NormalizedGroupResult {
  result?: string;
  entities: { groups: Record<string, TenantGroupOutput> };
}

type GroupAction<A extends unknown[]> = (...args: A) => Promise<NormalizedGroupResult>;

interface OwnProps {
  /** `toggle` in a detail header — the 36px kebab that lines up with the header controls. */
  variant?: VariantButtonPopover;
  group: TenantGroupOutput;
  groupUsersIds: string[];
  groupRolesIds: string[];
  groupMarkingIds: string[];
  markingEnabled?: boolean;
  onUpdate?: (group: TenantGroupOutput) => void;
  onDelete?: (groupId: string) => void;
}

interface DispatchProps {
  fetchGroup: GroupAction<[string]>;
  updateGroupInformation: GroupAction<[string, TenantGroupFormInput]>;
  updateGroupUsers: GroupAction<[string, { group_users: string[] }]>;
  updateGroupRoles: GroupAction<[string, { group_roles: string[] }]>;
  updateGroupMarkings: GroupAction<[string, {
    group_markings: string[];
    group_auto_new_marking: boolean;
  }]>;
  deleteGroup: GroupAction<[string]>;
}

type Props = OwnProps & DispatchProps & {
  t: (key: string) => string;
  ability: AppAbility;
};

interface State {
  openDelete: boolean;
  openEdit: boolean;
  openUsers: boolean;
  openGrants: boolean;
  openRoles?: boolean;
  openMarkings: boolean;
  keyword: string;
  tags: string[];
  usersIds: string[];
  rolesIds: string[];
  markingIds: string[];
}

class GroupPopoverComponent extends Component<Props, State> {
  constructor(props: Props) {
    super(props);
    this.state = {
      openDelete: false,
      openEdit: false,
      openUsers: false,
      openGrants: false,
      openMarkings: false,
      keyword: '',
      tags: [],
      usersIds: props.groupUsersIds,
      rolesIds: props.groupRolesIds,
      markingIds: props.groupMarkingIds,
    };
  }

  handleOpenEdit() {
    this.setState({ openEdit: true });
  }

  handleCloseEdit() {
    this.setState({ openEdit: false });
  }

  async onSubmitEdit(data: TenantGroupFormInput) {
    return this.props
      .updateGroupInformation(this.props.group.group_id, data)
      .then((result) => {
        if (result.result && this.props.onUpdate) {
          const groupUpdated = result.entities.groups[result.result];
          this.props.onUpdate(groupUpdated);
        }
        return (result.result ? this.setState({ openEdit: false }) : result);
      });
  }

  handleOpenUsers() {
    this.setState({
      openUsers: true,
      usersIds: this.props.groupUsersIds,
    });
  }

  handleAddTag(value: string) {
    if (value) {
      this.setState({ tags: [value] });
    }
  }

  handleCloseUsers() {
    this.setState({
      openUsers: false,
      keyword: '',
    });
  }

  submitUpdateUsers(userIds: string[]) {
    this.props.updateGroupUsers(this.props.group.group_id, { group_users: userIds }).then(this.fetchAndUpdateGroup.bind(this));
    this.handleCloseUsers();
  }

  handleOpenGrants() {
    this.setState({ openGrants: true });
  }

  handleCloseGrants() {
    this.setState({ openGrants: false });
  }

  handleOpenRoles() {
    this.setState({
      openRoles: true,
      rolesIds: this.props.groupRolesIds,
    });
  }

  submitUpdateRoles(roleIds: string[]) {
    this.props.updateGroupRoles(this.props.group.group_id, { group_roles: roleIds }).then(this.fetchAndUpdateGroup.bind(this));
    this.handleCloseRoles();
  }

  handleCloseRoles() {
    this.setState({ openRoles: false });
  }

  handleOpenMarkings() {
    this.setState({
      openMarkings: true,
      markingIds: this.props.groupMarkingIds,
    });
  }

  submitUpdateMarkings(markingIds: string[], autoNewMarking: boolean) {
    this.props.updateGroupMarkings(this.props.group.group_id, {
      group_markings: markingIds,
      group_auto_new_marking: autoNewMarking,
    }).then(this.fetchAndUpdateGroup.bind(this));
    this.handleCloseMarkings();
  }

  handleCloseMarkings() {
    this.setState({ openMarkings: false });
  }

  fetchAndUpdateGroup() {
    this.props.fetchGroup(this.props.group.group_id).then((result) => {
      if (this.props.onUpdate) {
        this.props.onUpdate(result.entities.groups[this.props.group.group_id]);
      }
    });
  }

  handleOpenDelete() {
    this.setState({ openDelete: true });
  }

  handleCloseDelete() {
    this.setState({ openDelete: false });
  }

  submitDelete() {
    this.props.deleteGroup(this.props.group.group_id).then(
      () => {
        if (this.props.onDelete) {
          this.props.onDelete(this.props.group.group_id);
        }
      },
    );
    this.handleCloseDelete();
  }

  render() {
    const { t, group, ability } = this.props;
    // Reading the group is enough to open the menu; the actions inside are greyed out instead,
    // each carrying the shared "Permission required" tooltip.
    const canManage = ability.can(ACTIONS.MANAGE, SUBJECTS.TENANT_USERS_GROUPS_AND_ROLES);
    const canDelete = ability.can(ACTIONS.DELETE, SUBJECTS.TENANT_USERS_GROUPS_AND_ROLES);
    const entries = [
      {
        label: 'Update',
        action: this.handleOpenEdit.bind(this),
        disabled: !canManage,
      },
      {
        label: 'Manage users',
        action: this.handleOpenUsers.bind(this),
        disabled: !canManage,
      },
      {
        label: 'Manage grants',
        action: this.handleOpenGrants.bind(this),
        disabled: !canManage,
      },
      {
        label: 'Manage roles',
        action: this.handleOpenRoles.bind(this),
        disabled: !canManage,
      },
      // With the MARKING feature flag off, this entry must not even be rendered - not merely
      // disabled - so no marking-related UI leaks anywhere in the app.
      ...(this.props.markingEnabled
        ? [{
            label: 'Manage markings',
            action: this.handleOpenMarkings.bind(this),
            disabled: !canManage,
          }]
        : []),
      {
        label: 'Delete',
        action: this.handleOpenDelete.bind(this),
        disabled: !canDelete || !!group.group_protected,
        // The administrators group is never deleted, whatever the caller may do
        disabledMessage: group.group_protected ? PROTECTED_GROUP_MESSAGE : undefined,
      },
    ].map(entry => ({
      ...entry,
      userRight: true,
      disabledMessage: entry.disabledMessage ?? PERMISSION_REQUIRED,
    }));
    const initialValues = pick(group, [
      'group_name',
      'group_description',
      'group_default_user_assign',
    ]);
    return (
      <>

        <ButtonPopover entries={entries} variant={this.props.variant ?? 'icon'} />
        <Dialog
          open={this.state.openDelete}
          onClose={this.handleCloseDelete.bind(this)}
          slots={{ transition: Transition }}
          slotProps={{ paper: { elevation: 1 } }}
        >
          <DialogContent>
            <DialogContentText>
              {t('Do you want to delete this group?')}
            </DialogContentText>
          </DialogContent>
          <DialogActions>
            <Button type="button" priority="secondary" onClick={this.handleCloseDelete.bind(this)}>
              {t('Cancel')}
            </Button>
            <Button type="button" variant="destructive" onClick={this.submitDelete.bind(this)}>
              {t('Delete')}
            </Button>
          </DialogActions>
        </Dialog>
        <Drawer
          open={this.state.openEdit}
          handleClose={this.handleCloseEdit.bind(this)}
          title={`${t('Update')} ${group.group_name}`}
        >
          <GroupForm
            initialValues={initialValues}
            editing
            onSubmit={this.onSubmitEdit.bind(this)}
            onCancel={this.handleCloseEdit.bind(this)}
          />
        </Drawer>
        <RoleScopeProvider scope="TENANT">
          <GroupManageUsers
            initialState={this.state.usersIds}
            groupRoleIds={this.state.rolesIds}
            groupName={group.group_name}
            open={this.state.openUsers}
            onClose={this.handleCloseUsers.bind(this)}
            onSubmit={this.submitUpdateUsers.bind(this)}
          />
          <GroupManageRoles
            initialState={this.state.rolesIds}
            groupName={group.group_name}
            open={!!this.state.openRoles}
            onClose={this.handleCloseRoles.bind(this)}
            onSubmit={this.submitUpdateRoles.bind(this)}
          />
        </RoleScopeProvider>
        {this.props.markingEnabled && (
          <GroupManageMarkings
            initialState={this.state.markingIds}
            initialAutoNewMarking={!!group.group_auto_new_marking}
            groupName={group.group_name}
            open={this.state.openMarkings}
            onClose={this.handleCloseMarkings.bind(this)}
            onSubmit={this.submitUpdateMarkings.bind(this)}
          />
        )}
        <GroupManageGrants
          group={group}
          openGrants={this.state.openGrants}
          handleCloseGrants={this.handleCloseGrants.bind(this)}
          fetchAndUpdateGroup={this.fetchAndUpdateGroup.bind(this)}
        />
      </>
    );
  }
}

const select = () => {
  return {};
};

const GroupPopover = connect(select, {
  fetchGroup,
  updateGroupInformation,
  updateGroupUsers,
  updateGroupRoles,
  updateGroupMarkings,
  deleteGroup,
})(inject18n(withAbility(GroupPopoverComponent)));

export default GroupPopover as unknown as ComponentType<OwnProps>;
