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
  submission: { result: undefined as unknown },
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

// The form is replaced by a button that submits fixed values and keeps what onSubmit returns to the form.
vi.mock('../../../../../../admin/components/settings/groups/tenant_groups/GroupForm', () => ({
  default: ({ onSubmit }: { onSubmit: (data: object) => unknown }) => (
    <button
      type="button"
      aria-label="submit"
      onClick={() => {
        submission.result = onSubmit({ group_name: GROUP.group_name });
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
  return submission.result;
};

describe('GroupPopover', () => {
  beforeEach(() => {
    submission.result = undefined;
    mockUpdateGroupInformation.mockReset();
  });

  afterEach(() => {
    cleanup();
    vi.restoreAllMocks();
  });

  describe('when the update fails', () => {
    it('given_rejected_update_should_return_errors_to_form_without_calling_onUpdate', async () => {
      // Arrange
      const formErrors = { [FORM_ERROR]: 'Request failed with status code 400' };
      mockUpdateGroupInformation.mockReturnValue(() => Promise.resolve(formErrors));
      const onUpdate = vi.fn();

      // Act
      const result = renderAndSubmit(onUpdate);

      // Assert
      await expect(result).resolves.toEqual(formErrors);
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
});
