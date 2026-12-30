import { TooltipProvider } from '@filigran/design-system';
import { cleanup, render, screen, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import GroupDetail from '../../../../../admin/components/settings/security_detail/GroupDetail';

const { USERS, mockScope, mockFindUsers } = vi.hoisted(() => {
  const users = [
    {
      user_id: 'standard-1',
      user_email: 'standard@filigran.io',
      user_type: 'STANDARD',
      user_admin: true,
    },
    {
      user_id: 'service-1',
      user_email: 'service@filigran.io',
      user_type: 'SERVICE',
    },
  ];
  return {
    USERS: users,
    mockScope: vi.fn(),
    mockFindUsers: vi.fn(),
  };
});

vi.mock('../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (value: string) => value }) }));
// Read by the pagination toolbar.
vi.mock('../../../../../store', () => ({ useHelper: () => ({ killChainPhases: [] }) }));
vi.mock('../../../../../utils/utils', async importOriginal => ({
  ...await importOriginal<object>(),
  useIsFeatureEnabled: () => false,
}));
vi.mock('../../../../../admin/components/settings/useSecurityScope', () => ({ default: () => ({ scope: mockScope() }) }));

vi.mock('../../../../../actions/security/securityDetail-actions', () => ({
  fetchGroupById: () => Promise.resolve({
    data: {
      group_id: 'group-1',
      group_name: 'test-group',
      group_users: USERS.map(user => user.user_id),
    },
  }),
  fetchAllRoles: () => Promise.resolve({ data: [] }),
}));
vi.mock('../../../../../actions/users/User', () => ({ findUsers: mockFindUsers }));
vi.mock('../../../../../actions/platform/platform-group/platform-group-action', () => ({
  fetchPlatformGroupById: () => Promise.resolve({
    data: {
      platform_group_id: 'group-1',
      platform_group_name: 'test-group',
    },
  }),
  fetchPlatformGroupUserIds: () => Promise.resolve({ data: USERS.map(user => user.user_id) }),
  fetchPlatformGroupRoleIds: () => Promise.resolve({ data: [] }),
}));
vi.mock('../../../../../actions/platform/users/platform-user-action', () => ({ findPlatformUsers: mockFindUsers }));
vi.mock('../../../../../actions/platform/platform-role/platform-role-action', () => ({ findPlatformRoles: vi.fn() }));

vi.mock('../../../../../components/Breadcrumbs', () => ({ default: () => null }));
// Vitest resolves this import to the empty Empty.jsx, the app build to Empty.tsx.
vi.mock('../../../../../components/Empty', () => ({ default: ({ message }: { message: string }) => <p>{message}</p> }));
vi.mock('../../../../../admin/components/settings/SecurityMenu', () => ({ default: () => null }));
vi.mock('../../../../../admin/components/settings/groups/tenant_groups/GroupPopover', () => ({ default: () => null }));
vi.mock('../../../../../admin/components/settings/groups/platform_groups/PlatformGroupPopover', () => ({ default: () => null }));

const renderGroupDetail = () => render(
  <TooltipProvider>
    <MemoryRouter initialEntries={['/groups/group-1']}>
      <Routes>
        <Route path="/groups/:groupId" element={<GroupDetail />} />
      </Routes>
    </MemoryRouter>
  </TooltipProvider>,
);

const findMemberRow = async (email: string) => (await screen.findByText(email)).closest('a') as HTMLElement;

describe('GroupDetail members', () => {
  beforeEach(() => {
    localStorage.clear();
    mockFindUsers.mockReset().mockResolvedValue({ data: USERS });
  });

  afterEach(() => {
    cleanup();
  });

  describe.each([
    {
      scope: 'TENANT',
      suffix: '',
    },
    {
      scope: 'PLATFORM',
      suffix: '?scope=platform',
    },
  ])('in the $scope scope', ({ scope, suffix }) => {
    beforeEach(() => {
      mockScope.mockReturnValue(scope);
    });

    it('given_standard_and_service_members_should_show_the_icon_of_their_type', async () => {
      // Act
      renderGroupDetail();

      // Assert
      const standardRow = await findMemberRow('standard@filigran.io');
      const serviceRow = await findMemberRow('service@filigran.io');
      expect(within(standardRow).getByRole('img', { name: 'Standard user' })).toBeTruthy();
      expect(within(serviceRow).getByRole('img', { name: 'Service account' })).toBeTruthy();
    });

    it('given_members_still_loading_should_not_count_them', async () => {
      // Arrange
      mockFindUsers.mockReturnValue(new Promise(() => {}));

      // Act
      renderGroupDetail();

      // Assert
      expect(await screen.findByText('{count} roles')).toBeTruthy();
      expect(screen.queryByText('{count} members')).toBeNull();
    });

    it('given_members_that_fail_to_load_should_say_so', async () => {
      // Arrange
      mockFindUsers.mockRejectedValue(new Error('unavailable'));

      // Act
      renderGroupDetail();

      // Assert
      expect(await screen.findByText('The members of this group could not be loaded.')).toBeTruthy();
      expect(screen.queryByText('{count} members')).toBeNull();
    });

    it('given_an_administrator_member_should_flag_its_row', async () => {
      // Act
      renderGroupDetail();

      // Assert
      const standardRow = await findMemberRow('standard@filigran.io');
      expect(within(standardRow).getByText('Administrator')).toBeTruthy();
    });

    it('given_members_should_link_each_row_to_the_user_details', async () => {
      // Act
      renderGroupDetail();

      // Assert
      const serviceRow = await findMemberRow('service@filigran.io');
      expect(serviceRow.getAttribute('href')).toMatch(new RegExp(`/users/service-1${suffix.replace('?', '\\?')}$`));
    });
  });
});
