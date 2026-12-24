import { TooltipProvider } from '@filigran/design-system';
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import PlatformGroupPopover from '../../../../../../admin/components/settings/groups/platform_groups/PlatformGroupPopover';

const { mockDelete, mockFindUsers, GROUP } = vi.hoisted(() => ({
  mockDelete: vi.fn(),
  mockFindUsers: vi.fn(),
  GROUP: {
    platform_group_id: 'group-1',
    platform_group_name: 'test-group',
  },
}));

vi.mock('../../../../../../actions/platform/platform-group/platform-group-action', () => ({
  deletePlatformGroup: mockDelete,
  fetchPlatformGroupUserIds: () => Promise.resolve({ data: ['user-1'] }),
  updatePlatformGroupRoles: vi.fn(),
  updatePlatformGroupUsers: vi.fn(),
}));
vi.mock('../../../../../../actions/platform/users/platform-user-action', () => ({ findPlatformUsers: mockFindUsers }));
vi.mock('../../../../../../utils/hooks', () => ({ useAppDispatch: () => vi.fn() }));
vi.mock('../../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (value: string) => value }) }));
vi.mock('../../../../../../utils/permissions/permissionsContext', () => ({ useAbility: () => ({ can: () => true }) }));

const openDeleteDialog = () => {
  render(
    <TooltipProvider>
      <PlatformGroupPopover platformGroup={GROUP} actions={['Delete']} />
    </TooltipProvider>,
  );
  fireEvent.click(screen.getByRole('button', { name: 'More actions' }));
  fireEvent.click(screen.getByRole('menuitem', { name: 'Delete' }));
  return screen.getByRole('dialog');
};

const member = (type: 'STANDARD' | 'SERVICE') => ({
  data: [{
    user_id: 'user-1',
    user_email: 'member@filigran.io',
    user_type: type,
  }],
});

describe('PlatformGroupPopover deletion', () => {
  beforeEach(() => {
    mockDelete.mockReset();
    mockFindUsers.mockReset();
  });

  afterEach(() => {
    cleanup();
  });

  it('given_service_account_should_warn_before_deleting_the_group', async () => {
    // Arrange
    mockFindUsers.mockResolvedValue(member('SERVICE'));
    const dialog = openDeleteDialog();

    // Act
    const deleteAnyway = await within(dialog).findByRole('button', { name: 'Delete anyway' });

    // Assert
    expect(within(dialog).getByText('Integrations affected')).toBeTruthy();
    expect(within(dialog).getByRole('listitem').textContent).toBe('member@filigran.io');
    expect(mockDelete).not.toHaveBeenCalled();

    fireEvent.click(deleteAnyway);
    expect(mockDelete).toHaveBeenCalledWith(GROUP.platform_group_id);
  });

  it('given_no_service_account_should_show_the_usual_confirmation', async () => {
    // Arrange
    mockFindUsers.mockResolvedValue(member('STANDARD'));

    // Act
    const dialog = openDeleteDialog();
    await within(dialog).findByRole('button', { name: 'Delete' });

    // Assert
    expect(within(dialog).getByText('Do you want to delete this platform group?')).toBeTruthy();
    expect(within(dialog).queryByRole('list')).toBeNull();
  });
});
