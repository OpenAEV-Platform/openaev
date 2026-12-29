import { TooltipProvider } from '@filigran/design-system';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { Fragment, type ReactNode } from 'react';
import { Provider } from 'react-redux';
import { applyMiddleware, createStore } from 'redux';
import { thunk } from 'redux-thunk';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import RolePopover from '../../../../../admin/components/settings/roles/RolePopover';
import RoleScopeProvider from '../../../../../admin/components/settings/roles/RoleScopeProvider';
import { type CapabilityScope } from '../../../../../utils/permissions/types';

const { mockSimpleCall, mockDelReferential, ROLE, SERVICE_ACCOUNT } = vi.hoisted(() => ({
  mockSimpleCall: vi.fn(),
  mockDelReferential: vi.fn(),
  ROLE: {
    role_id: 'role-1',
    role_name: 'test-role',
  },
  SERVICE_ACCOUNT: {
    user_id: 'service-1',
    user_email: 'service@filigran.io',
    user_firstname: 'Ingest',
    user_lastname: 'Bot',
    user_type: 'SERVICE',
  },
}));

// Mocked at the HTTP layer, so each scope is checked against its own endpoint.
vi.mock('../../../../../utils/Action', () => ({
  simpleCall: mockSimpleCall,
  delReferential: mockDelReferential,
  simplePostCall: vi.fn(),
  postReferential: vi.fn(),
  putReferential: vi.fn(),
}));
vi.mock('../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (message: string, values?: Record<string, ReactNode>) => !values ? message : message.split(/\{(\w+)\}/).map((part, index) => <Fragment key={part}>{index % 2 ? values?.[part] : part}</Fragment>) }) }));
vi.mock('../../../../../utils/permissions/permissionsContext', () => ({ useAbility: () => ({ can: () => true }) }));
vi.mock('../../../../../admin/components/settings/roles/RoleUpdate', () => ({ default: () => null }));

const openDeleteDialog = (scope: CapabilityScope = 'TENANT') => {
  const store = createStore((state: object = {}) => state, applyMiddleware(thunk));
  render(
    <Provider store={store}>
      <TooltipProvider>
        <RoleScopeProvider scope={scope}>
          <RolePopover role={ROLE} />
        </RoleScopeProvider>
      </TooltipProvider>
    </Provider>,
  );
  fireEvent.click(screen.getByRole('button'));
  fireEvent.click(screen.getByRole('menuitem', { name: 'Delete' }));
  return screen.getByRole('dialog');
};

const buttonNames = (dialog: HTMLElement) => within(dialog).getAllByRole('button').map(button => button.textContent);

describe('RolePopover deletion', () => {
  beforeEach(() => {
    mockSimpleCall.mockReset().mockResolvedValue({ data: [SERVICE_ACCOUNT] });
    mockDelReferential.mockReset().mockReturnValue(() => Promise.resolve());
  });

  afterEach(() => {
    cleanup();
  });

  describe('when a service account depends on the role', () => {
    it('given_service_accounts_should_warn_and_delete_only_after_confirmation', async () => {
      // Arrange
      const dialog = openDeleteDialog();

      // Act
      const deleteAnyway = await within(dialog).findByRole('button', { name: 'Delete anyway' });

      // Assert
      expect(within(dialog).getByText('Integrations affected')).toBeTruthy();
      expect(within(dialog).getByText('test-role', { selector: 'strong' }).parentElement?.textContent)
        .toBe('Deleting test-role will stop the integrations that use it. They will no longer be able to connect.');
      expect(within(dialog).getAllByRole('listitem').map(item => item.textContent)).toEqual(['Ingest Bot']);
      expect(buttonNames(dialog)).toEqual(['Cancel', 'Delete anyway']);
      expect(mockDelReferential).not.toHaveBeenCalled();

      fireEvent.click(deleteAnyway);
      expect(mockDelReferential).toHaveBeenCalledWith('/api/roles/role-1', 'roles', 'role-1');
    });

    it('given_cancel_should_not_delete_the_role', async () => {
      // Arrange
      const dialog = openDeleteDialog();
      await within(dialog).findByRole('button', { name: 'Delete anyway' });

      // Act
      fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));

      // Assert
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
      expect(mockDelReferential).not.toHaveBeenCalled();
    });
  });

  describe('when no service account depends on the role', () => {
    it('given_no_service_account_should_show_the_usual_confirmation', async () => {
      // Arrange
      mockSimpleCall.mockResolvedValue({ data: [] });

      // Act
      const dialog = openDeleteDialog();
      await within(dialog).findByRole('button', { name: 'Delete' });

      // Assert
      expect(within(dialog).getByText('Do you want to delete the role: test-role?')).toBeTruthy();
      expect(within(dialog).queryByText('Integrations affected')).toBeNull();
      expect(buttonNames(dialog)).toEqual(['Cancel', 'Delete']);
    });
  });

  describe('when the service accounts are not known', () => {
    it.each([
      {
        state: 'still loading',
        response: () => new Promise(() => {}),
      },
      {
        state: 'failed to load',
        response: () => Promise.reject(new Error('unavailable')),
      },
    ])('given_accounts_$state should_not_offer_the_deletion', async ({ response }) => {
      // Arrange
      mockSimpleCall.mockImplementation(response);

      // Act
      const dialog = openDeleteDialog();
      await Promise.resolve();

      // Assert
      expect(buttonNames(dialog)).toEqual(['Cancel']);
    });
  });

  describe('endpoint of each scope', () => {
    it.each([
      {
        scope: 'TENANT' as const,
        uri: '/api/roles/role-1/service-accounts',
      },
      {
        scope: 'PLATFORM' as const,
        uri: '/api/platform-roles/role-1/service-accounts',
      },
    ])('given_$scope scope should_call_its_own_endpoint', ({ scope, uri }) => {
      // Act
      openDeleteDialog(scope);

      // Assert
      expect(mockSimpleCall).toHaveBeenCalledWith(uri);
    });
  });
});
