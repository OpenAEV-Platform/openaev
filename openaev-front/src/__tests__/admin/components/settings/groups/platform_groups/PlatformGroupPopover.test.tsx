import { TooltipProvider } from '@filigran/design-system';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import PlatformGroupPopover from '../../../../../../admin/components/settings/groups/platform_groups/PlatformGroupPopover';
import type { PlatformGroupOutput } from '../../../../../../utils/api-types';

vi.mock('../../../../../../actions/platform/platform-group/platform-group-action', () => ({
  deletePlatformGroup: vi.fn(),
  updatePlatformGroupRoles: vi.fn(),
  updatePlatformGroupUsers: vi.fn(),
}));

vi.mock('../../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (value: string) => value }) }));

vi.mock('../../../../../../utils/hooks', () => ({ useAppDispatch: () => vi.fn() }));

vi.mock('../../../../../../utils/permissions/permissionsContext', () => ({ useAbility: () => ({ can: () => true }) }));

// The drawers and dialogs are closed and out of scope here.
vi.mock('../../../../../../admin/components/settings/groups/platform_groups/PlatformGroupUpdate', () => ({ default: () => null }));
vi.mock('../../../../../../admin/components/settings/groups/platform_groups/PlatformGroupManageUsers', () => ({ default: () => null }));
vi.mock('../../../../../../admin/components/settings/groups/platform_groups/PlatformGroupManageRoles', () => ({ default: () => null }));
vi.mock('../../../../../../components/common/DialogDelete', () => ({ default: () => null }));

const PLATFORM_GROUP: PlatformGroupOutput = {
  platform_group_id: 'platform-group-1',
  platform_group_name: 'Administrators',
};

const openMenu = (platformGroup: PlatformGroupOutput) => {
  render(
    <TooltipProvider>
      <PlatformGroupPopover platformGroup={platformGroup} actions={['Update', 'Delete']} inList />
    </TooltipProvider>,
  );
  fireEvent.click(screen.getByRole('button', { name: 'More actions' }));
};

describe('PlatformGroupPopover', () => {
  afterEach(() => {
    cleanup();
  });

  describe('when the group is the protected administrators group', () => {
    it.each([
      [true, 'true'],
      [false, 'false'],
    ])('given_protected_%s_should_set_delete_disabled_%s', (isProtected, expectedDisabled) => {
      // Arrange
      const platformGroup = {
        ...PLATFORM_GROUP,
        platform_group_protected: isProtected,
      };

      // Act
      openMenu(platformGroup);

      // Assert
      expect(screen.getByRole('menuitem', { name: 'Delete' }).getAttribute('aria-disabled') ?? 'false').toBe(expectedDisabled);
      expect(screen.getByRole('menuitem', { name: 'Update' }).getAttribute('aria-disabled') ?? 'false').toBe('false');
    });
  });
});
