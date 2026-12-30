import { TooltipProvider } from '@filigran/design-system';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { Fragment, type ReactNode } from 'react';
import { Provider } from 'react-redux';
import { applyMiddleware, createStore } from 'redux';
import { thunk } from 'redux-thunk';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import GroupPopover from '../../../../../../admin/components/settings/groups/tenant_groups/GroupPopover';

const { mockDeleteGroup, mockFetchGroup, mockFindUsers, USERS, GROUP } = vi.hoisted(() => ({
  mockDeleteGroup: vi.fn(),
  mockFetchGroup: vi.fn(),
  mockFindUsers: vi.fn(),
  USERS: [
    {
      user_id: 'standard-1',
      user_email: 'standard@filigran.io',
      user_type: 'STANDARD',
    },
    {
      user_id: 'service-1',
      user_email: 'service@filigran.io',
      user_firstname: 'Ingest',
      user_lastname: 'Bot',
      user_type: 'SERVICE',
    },
    {
      user_id: 'service-2',
      user_email: 'unnamed@filigran.io',
      user_type: 'SERVICE',
    },
  ],
  GROUP: {
    group_id: 'group-1',
    group_name: 'test-group',
  },
}));

vi.mock('../../../../../../actions/Group', () => ({
  updateGroupInformation: vi.fn(),
  fetchGroup: vi.fn(),
  updateGroupUsers: vi.fn(),
  updateGroupRoles: vi.fn(),
  updateGroupMarkings: vi.fn(),
  deleteGroup: mockDeleteGroup,
}));
vi.mock('../../../../../../actions/security/securityDetail-actions', () => ({ fetchGroupById: mockFetchGroup }));
vi.mock('../../../../../../actions/users/User', () => ({ findUsers: mockFindUsers }));
vi.mock('../../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (message: string, values?: Record<string, ReactNode>) => !values ? message : message.split(/\{(\w+)\}/).map((part, index) => <Fragment key={part}>{index % 2 ? values?.[part] : part}</Fragment>) }) }));
vi.mock('../../../../../../utils/permissions/permissionsContext', () => ({ useAbility: () => ({ can: () => true }) }));

// The drawers and management dialogs are closed and out of scope here.
vi.mock('../../../../../../components/common/Drawer', () => ({ default: () => null }));
vi.mock('../../../../../../admin/components/settings/groups/GroupManageUsers', () => ({ default: () => null }));
vi.mock('../../../../../../admin/components/settings/groups/GroupManageRoles', () => ({ default: () => null }));
vi.mock('../../../../../../admin/components/settings/groups/tenant_groups/grants/GroupManageGrants', () => ({ default: () => null }));

const openDeleteDialog = (memberIds: string[], idsOnThePage: string[] = memberIds) => {
  mockFetchGroup.mockResolvedValue({
    data: {
      ...GROUP,
      group_users: memberIds,
    },
  });
  const store = createStore((state: object = {}) => state, applyMiddleware(thunk));
  render(
    <Provider store={store}>
      <TooltipProvider>
        <GroupPopover group={GROUP} groupUsersIds={idsOnThePage} groupRolesIds={[]} groupMarkingIds={[]} />
      </TooltipProvider>
    </Provider>,
  );
  fireEvent.click(screen.getByRole('button', { name: 'More actions' }));
  fireEvent.click(screen.getByRole('menuitem', { name: 'Delete' }));
  return screen.getByRole('dialog');
};

const buttonNames = (dialog: HTMLElement) => within(dialog).getAllByRole('button').map(button => button.textContent);

describe('GroupPopover deletion', () => {
  beforeEach(() => {
    mockFindUsers.mockReset().mockImplementation((userIds: string[]) => Promise.resolve({ data: USERS.filter(user => userIds.includes(user.user_id)) }));
    mockDeleteGroup.mockReset().mockReturnValue(() => Promise.resolve());
  });

  afterEach(() => {
    cleanup();
  });

  describe('when the group holds a service account', () => {
    it('given_service_accounts_should_warn_and_delete_only_after_confirmation', async () => {
      // Arrange
      const dialog = openDeleteDialog(['standard-1', 'service-1', 'service-2']);

      // Act
      const deleteAnyway = await within(dialog).findByRole('button', { name: 'Delete anyway' });

      // Assert
      expect(within(dialog).getByText('Integrations affected')).toBeTruthy();
      expect(within(dialog).getByText('test-group', { selector: 'strong' }).parentElement?.textContent)
        .toBe('Deleting test-group will stop the integrations that use it. They will no longer be able to connect.');
      expect(within(dialog).getByText('Service accounts concerned (2):')).toBeTruthy();
      expect(within(dialog).getAllByRole('listitem').map(item => item.textContent)).toEqual(['Ingest Bot', 'unnamed@filigran.io']);
      expect(within(dialog).getAllByRole('img', { name: 'Service account' })).toHaveLength(2);
      expect(buttonNames(dialog)).toEqual(['Cancel', 'Delete anyway']);
      expect(mockDeleteGroup).not.toHaveBeenCalled();

      fireEvent.click(deleteAnyway);
      expect(mockDeleteGroup).toHaveBeenCalledWith(GROUP.group_id);
    });

    it('given_cancel_should_not_delete_the_group', async () => {
      // Arrange
      const dialog = openDeleteDialog(['service-1']);
      await within(dialog).findByRole('button', { name: 'Delete anyway' });

      // Act
      fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));

      // Assert
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
      expect(mockDeleteGroup).not.toHaveBeenCalled();
    });
  });

  describe('when a service account joined the group after the page was loaded', () => {
    it('given_outdated_member_ids_should_still_warn', async () => {
      // Act
      const dialog = openDeleteDialog(['standard-1', 'service-1'], ['standard-1']);

      // Assert
      expect(await within(dialog).findByRole('button', { name: 'Delete anyway' })).toBeTruthy();
    });
  });

  describe('when the group holds no service account', () => {
    it('given_standard_members_should_show_the_usual_confirmation', async () => {
      // Act
      const dialog = openDeleteDialog(['standard-1']);
      await within(dialog).findByRole('button', { name: 'Delete' });

      // Assert
      expect(within(dialog).getByText('Do you want to delete this group?')).toBeTruthy();
      expect(within(dialog).queryByText('Integrations affected')).toBeNull();
      expect(within(dialog).queryByRole('list')).toBeNull();
      expect(buttonNames(dialog)).toEqual(['Cancel', 'Delete']);
    });
  });

  describe('when the members are not known', () => {
    it.each([
      {
        state: 'still loading',
        response: () => new Promise(() => {}),
        message: 'Checking for service accounts...',
      },
      {
        state: 'failed to load',
        response: () => Promise.reject(new Error('unavailable')),
        message: 'Service accounts could not be checked, so this group cannot be deleted. Close this window and try again.',
      },
    ])('given_members_$state should_say_so_and_not_offer_the_deletion', async ({ response, message }) => {
      // Arrange
      mockFindUsers.mockImplementation(response);

      // Act
      const dialog = openDeleteDialog(['service-1']);

      // Assert
      expect(await within(dialog).findByText(message)).toBeTruthy();
      expect(buttonNames(dialog)).toEqual(['Cancel']);
    });
  });
});
