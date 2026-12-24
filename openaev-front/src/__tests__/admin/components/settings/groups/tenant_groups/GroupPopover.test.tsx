import { TooltipProvider } from '@filigran/design-system';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { FORM_ERROR } from 'final-form';
import { type ComponentType, type ReactNode } from 'react';
import { Provider } from 'react-redux';
import { applyMiddleware, createStore } from 'redux';
import { thunk } from 'redux-thunk';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import GroupPopover from '../../../../../../admin/components/settings/groups/tenant_groups/GroupPopover';

const { mockUpdateGroupInformation, submission, GROUP } = vi.hoisted(() => ({
  mockUpdateGroupInformation: vi.fn(),
  submission: { done: Promise.resolve() },
  GROUP: {
    group_id: 'group-1',
    group_name: 'test-group',
    group_description: '',
    group_default_user_assign: false,
  },
}));

vi.mock('../../../../../../actions/Group', () => ({
  updateGroupInformation: mockUpdateGroupInformation,
  fetchGroup: vi.fn(),
  updateGroupUsers: vi.fn(),
  updateGroupRoles: vi.fn(),
  updateGroupMarkings: vi.fn(),
  deleteGroup: vi.fn(),
}));

vi.mock('../../../../../../components/i18n', () => ({
  default: (Wrapped: ComponentType<{ t: (value: string) => string }>) => (props: object) => <Wrapped {...props} t={(value: string) => value} />,
  useFormatter: () => ({ t: (value: string) => value }),
}));

vi.mock('../../../../../../utils/permissions/permissionsContext', () => ({ withAbility: (Wrapped: ComponentType<{ ability: { can: () => boolean } }>) => (props: object) => <Wrapped {...props} ability={{ can: () => true }} /> }));

vi.mock('../../../../../../components/common/Drawer', () => ({
  default: ({ open, children }: {
    open: boolean;
    children: ReactNode;
  }) => (open ? <div data-testid="drawer">{children}</div> : null),
}));

// The management dialogs are closed and out of scope here.
vi.mock('../../../../../../admin/components/settings/groups/GroupManageUsers', () => ({ default: () => null }));
vi.mock('../../../../../../admin/components/settings/groups/GroupManageRoles', () => ({ default: () => null }));
vi.mock('../../../../../../admin/components/settings/groups/GroupManageMarkings', () => ({ default: () => null }));
vi.mock('../../../../../../admin/components/settings/groups/tenant_groups/grants/GroupManageGrants', () => ({ default: () => null }));

// The form is replaced by a button that submits fixed values. Like react-hook-form's handleSubmit,
// it waits for onSubmit and ignores what it returns, but a rejection still surfaces.
vi.mock('../../../../../../admin/components/settings/groups/tenant_groups/GroupForm', () => ({
  default: ({ onSubmit }: { onSubmit: (data: object) => unknown }) => (
    <button
      type="button"
      aria-label="submit"
      onClick={() => {
        submission.done = Promise.resolve(onSubmit({ group_name: GROUP.group_name })).then(() => undefined);
      }}
    />
  ),
}));

const renderAndSubmit = (onUpdate: () => void) => {
  const store = createStore((state: object = {}) => state, applyMiddleware(thunk));
  render(
    <Provider store={store}>
      <GroupPopover group={GROUP} groupUsersIds={[]} groupRolesIds={[]} groupMarkingIds={[]} onUpdate={onUpdate} />
    </Provider>,
  );
  fireEvent.click(screen.getByRole('button', { name: 'More actions' }));
  fireEvent.click(screen.getByRole('menuitem', { name: 'Update' }));
  fireEvent.click(screen.getByRole('button', { name: 'submit' }));
  return submission.done;
};

const openMenu = (group: typeof GROUP & { group_protected?: boolean }) => {
  const store = createStore((state: object = {}) => state, applyMiddleware(thunk));
  render(
    <Provider store={store}>
      <TooltipProvider>
        <GroupPopover group={group} groupUsersIds={[]} groupRolesIds={[]} groupMarkingIds={[]} />
      </TooltipProvider>
    </Provider>,
  );
  fireEvent.click(screen.getByRole('button', { name: 'More actions' }));
};

describe('GroupPopover', () => {
  beforeEach(() => {
    submission.done = Promise.resolve();
    mockUpdateGroupInformation.mockReset();
  });

  afterEach(() => {
    cleanup();
    vi.restoreAllMocks();
  });

  describe('when the update fails', () => {
    it('given_rejected_update_should_keep_drawer_open_without_calling_onUpdate', async () => {
      // Arrange
      mockUpdateGroupInformation.mockReturnValue(() => Promise.resolve({ [FORM_ERROR]: 'Request failed with status code 400' }));
      const onUpdate = vi.fn();

      // Act
      await renderAndSubmit(onUpdate);

      // Assert
      expect(onUpdate).not.toHaveBeenCalled();
      expect(screen.getByTestId('drawer')).toBeTruthy();
    });
  });

  describe('when the update succeeds', () => {
    it('given_updated_group_should_call_onUpdate_and_close_drawer', async () => {
      // Arrange
      mockUpdateGroupInformation.mockReturnValue(() => Promise.resolve({
        entities: { groups: { 'group-1': GROUP } },
        result: 'group-1',
      }));
      const onUpdate = vi.fn();

      // Act
      renderAndSubmit(onUpdate);

      // Assert
      await waitFor(() => expect(onUpdate).toHaveBeenCalledWith(GROUP));
      expect(screen.queryByTestId('drawer')).toBeNull();
    });
  });

  describe('when the group is the protected administrators group', () => {
    it.each([
      [true, 'true'],
      [false, 'false'],
    ])('given_protected_%s_should_set_delete_disabled_%s', (isProtected, expectedDisabled) => {
      // Arrange
      const group = {
        ...GROUP,
        group_protected: isProtected,
      };

      // Act
      openMenu(group);

      // Assert
      expect(screen.getByRole('menuitem', { name: 'Delete' }).getAttribute('aria-disabled') ?? 'false').toBe(expectedDisabled);
      expect(screen.getByRole('menuitem', { name: 'Update' }).getAttribute('aria-disabled') ?? 'false').toBe('false');
    });
  });
});
