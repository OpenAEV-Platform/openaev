import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { type ReactElement, type ReactNode, useEffect } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import GroupManageRoles from '../../../../../admin/components/settings/groups/GroupManageRoles';
import { type RoleOutput } from '../../../../../utils/api-types';

const { scopeHolder, ROLES, formatter, capabilitiesResult, grants, scopeResult, queryable } = vi.hoisted(() => {
  const holder = { scope: 'TENANT' };
  const roles = [
    {
      role_id: 'held-role',
      role_name: 'HeldRole',
      role_capabilities: ['HELD'],
    },
    {
      role_id: 'restricted-role',
      role_name: 'RestrictedRole',
      role_capabilities: ['HELD', 'UNHELD'],
    },
  ] as unknown as RoleOutput[];
  return {
    scopeHolder: holder,
    ROLES: roles,
    formatter: { t: (value: string) => value },
    capabilitiesResult: { capabilities: [] },
    grants: { missingCapabilities: (capabilities: string[]) => capabilities.filter(capability => capability === 'UNHELD') },
    // Stable references: the component's selection effect depends on them.
    scopeResult: {
      get scope() {
        return holder.scope;
      },
      search: () => undefined,
      find: (ids: string[]) => Promise.resolve(roles.filter(role => ids.includes(role.role_id))),
    },
    queryable: {
      queryableHelpers: { sortHelpers: {} },
      searchPaginationInput: {},
    },
  };
});

vi.mock('../../../../../components/i18n', () => ({ useFormatter: () => formatter }));

vi.mock('../../../../../utils/hooks/useCapabilities', () => ({ default: () => capabilitiesResult }));

vi.mock('../../../../../utils/hooks/useCapabilityGrants', () => ({ default: () => grants }));

vi.mock('../../../../../admin/components/settings/roles/RoleScopeContext', () => ({ useRoleScope: () => scopeResult }));

vi.mock('../../../../../components/common/queryable/useQueryableWithLocalStorage', () => ({ useQueryable: () => queryable }));

vi.mock('../../../../../components/common/queryable/pagination/PaginationComponentV2', () => {
  const PaginationComponentV2 = ({ setContent }: { setContent: (roles: RoleOutput[]) => void }) => {
    useEffect(() => setContent(ROLES), [setContent]);
    return null;
  };
  return { default: PaginationComponentV2 };
});

vi.mock('@filigran/design-system', () => ({
  Tooltip: ({ children }: { children: ReactNode }) => <>{children}</>,
  TooltipTrigger: ({ children }: { children: ReactNode }) => <>{children}</>,
  TooltipContent: ({ children }: { children: ReactNode }) => <span data-testid="tooltip">{children}</span>,
}));

// Calls onToggle whatever the disabled state, so the toggle rule itself is exercised.
vi.mock('../../../../../components/common/SelectListPicker', () => ({
  default: ({ headerComponent, values, elements, selectedIds, disabledIds, onToggle, submitDisabled }: {
    headerComponent: ReactNode;
    values: RoleOutput[];
    elements: { headers: { value: (role: RoleOutput) => ReactElement | string }[] };
    selectedIds: string[];
    disabledIds: string[];
    onToggle: (id: string, role: RoleOutput) => void;
    submitDisabled: boolean;
  }) => (
    <div>
      {headerComponent}
      {values.map(role => (
        <div key={role.role_id}>
          <button
            type="button"
            aria-label={role.role_name}
            aria-pressed={selectedIds.includes(role.role_id)}
            aria-disabled={disabledIds.includes(role.role_id)}
            onClick={() => onToggle(role.role_id, role)}
          />
          {elements.headers[0].value(role)}
        </div>
      ))}
      <span data-testid="submit-disabled">{String(submitDisabled)}</span>
    </div>
  ),
}));

const renderPicker = (initialState: string[]) => render(
  <GroupManageRoles initialState={initialState} open onClose={() => {}} onSubmit={() => {}} />,
);

describe('GroupManageRoles', () => {
  afterEach(() => {
    cleanup();
    scopeHolder.scope = 'TENANT';
  });

  it('leaves a selected restricted role selected after a click and shows the new tooltip', async () => {
    // -------- Arrange --------
    renderPicker(['restricted-role']);
    const button = await screen.findByRole('button', { name: 'RestrictedRole' });
    await waitFor(() => expect(button.getAttribute('aria-pressed')).toBe('true'));

    // -------- Act --------
    fireEvent.click(button);

    // -------- Assert --------
    expect(button.getAttribute('aria-pressed')).toBe('true');
    expect(button.getAttribute('aria-disabled')).toBe('true');
    expect(screen.getByText('The current user does not have all the capabilities of this role: it cannot be added or removed')).toBeTruthy();
    expect(screen.getByTestId('submit-disabled').textContent).toBe('false');
  });

  it('blocks the save on the platform scope while a restricted role is selected', async () => {
    // -------- Arrange --------
    scopeHolder.scope = 'PLATFORM';
    renderPicker(['restricted-role']);
    const button = await screen.findByRole('button', { name: 'RestrictedRole' });
    await waitFor(() => expect(button.getAttribute('aria-pressed')).toBe('true'));

    // -------- Assert --------
    expect(screen.getByTestId('submit-disabled').textContent).toBe('true');
  });

  it('does not add a restricted role', async () => {
    // -------- Arrange --------
    renderPicker([]);
    const button = await screen.findByRole('button', { name: 'RestrictedRole' });

    // -------- Act --------
    fireEvent.click(button);

    // -------- Assert --------
    expect(button.getAttribute('aria-pressed')).toBe('false');
  });

  it('adds and removes a role the user holds', async () => {
    // -------- Arrange --------
    renderPicker([]);
    const button = await screen.findByRole('button', { name: 'HeldRole' });

    // -------- Act & Assert --------
    fireEvent.click(button);
    expect(button.getAttribute('aria-pressed')).toBe('true');
    fireEvent.click(button);
    expect(button.getAttribute('aria-pressed')).toBe('false');
  });
});
