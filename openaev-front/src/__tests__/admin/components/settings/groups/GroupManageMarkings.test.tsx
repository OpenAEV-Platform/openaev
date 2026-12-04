import { TooltipProvider } from '@filigran/design-system';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { type ReactNode } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import GroupManageMarkings from '../../../../../admin/components/settings/groups/GroupManageMarkings';

const { MARKINGS, flags } = vi.hoisted(() => ({
  flags: { marking: true },
  MARKINGS: {
    'marking-high': {
      marking_definition_id: 'marking-high',
      marking_definition_type: 'qatest',
      marking_definition_definition: 'QATEST:HIGH',
      marking_definition_color: '#cc0000',
      marking_definition_order: 2,
    },
    'marking-low': {
      marking_definition_id: 'marking-low',
      marking_definition_type: 'qatest',
      marking_definition_definition: 'QATEST:LOW',
      marking_definition_color: '#2e7d32',
      marking_definition_order: 1,
    },
  },
}));

vi.mock('../../../../../store', () => ({ useHelper: (selector: (helper: object) => object) => selector({ getMarkingDefinitionsMap: () => MARKINGS }) }));

vi.mock('../../../../../components/i18n', () => ({
  useFormatter: () => ({
    t: (value: string, values: Record<string, string> = {}) => Object.entries(values)
      .reduce((text, [key, replacement]) => text.replace(`{${key}}`, replacement), value),
  }),
}));

vi.mock('../../../../../utils/utils', async importOriginal => ({
  ...(await importOriginal<object>()),
  isFeatureEnabled: () => flags.marking,
}));

vi.mock('../../../../../utils/permissions/permissionsContext', () => ({ useAbility: () => ({ can: () => true }) }));

vi.mock('../../../../../components/common/Drawer', () => ({
  default: ({ open, children }: {
    open: boolean;
    children: ReactNode;
  }) => (open ? <div data-testid="drawer">{children}</div> : null),
}));

const renderDrawer = (initialState: string[]) => {
  const onSubmit = vi.fn();
  render(
    <TooltipProvider>
      <GroupManageMarkings
        initialState={initialState}
        open
        onClose={vi.fn()}
        onSubmit={onSubmit}
        groupName="QA High Group"
      />
    </TooltipProvider>,
  );
  return onSubmit;
};

const clickRow = (definition: string) => {
  const row = screen.getByText(definition).closest('[role="button"]');
  if (!row) throw new Error(`No row for ${definition}`);
  fireEvent.click(row);
};

const clickUpdate = () => fireEvent.click(screen.getByRole('button', { name: 'Update' }));

describe('GroupManageMarkings', () => {
  afterEach(() => {
    cleanup();
    flags.marking = true;
  });

  describe('when a marking the group has is unticked', () => {
    it('given_confirmed_removal_should_untick_the_marking', () => {
      // Arrange
      const onSubmit = renderDrawer(['marking-high']);

      // Act
      clickRow('QATEST:HIGH');
      expect(screen.getByRole('dialog', { name: 'Remove QATEST:HIGH?' })).toBeTruthy();
      expect(screen.getByText('Members of QA High Group will lose access to the assets with this marking.')).toBeTruthy();
      fireEvent.click(screen.getByRole('button', { name: 'Remove' }));
      clickUpdate();

      // Assert
      expect(screen.queryByRole('dialog', { name: 'Remove QATEST:HIGH?' })).toBeNull();
      expect(onSubmit).toHaveBeenCalledWith([], false);
    });

    it('given_cancelled_removal_should_keep_the_marking', () => {
      // Arrange
      const onSubmit = renderDrawer(['marking-high']);

      // Act
      clickRow('QATEST:HIGH');
      fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
      clickUpdate();

      // Assert
      expect(screen.queryByRole('dialog', { name: 'Remove QATEST:HIGH?' })).toBeNull();
      expect(onSubmit).toHaveBeenCalledWith(['marking-high'], false);
    });
  });

  describe('when the MARKING feature flag is off', () => {
    it('given_marking_unticked_should_remove_it_without_confirmation', () => {
      // Arrange
      flags.marking = false;
      const onSubmit = renderDrawer(['marking-high']);

      // Act
      clickRow('QATEST:HIGH');
      clickUpdate();

      // Assert
      expect(screen.queryByRole('dialog')).toBeNull();
      expect(onSubmit).toHaveBeenCalledWith([], false);
    });
  });

  describe('when a marking the group does not have is toggled', () => {
    it('given_new_marking_ticked_then_unticked_should_not_ask_confirmation', () => {
      // Arrange
      const onSubmit = renderDrawer(['marking-high']);

      // Act
      clickRow('QATEST:LOW');
      clickRow('QATEST:LOW');
      clickUpdate();

      // Assert
      expect(screen.queryByRole('dialog')).toBeNull();
      expect(onSubmit).toHaveBeenCalledWith(['marking-high'], false);
    });

    it('given_new_marking_ticked_should_add_it_without_confirmation', () => {
      // Arrange
      const onSubmit = renderDrawer([]);

      // Act
      clickRow('QATEST:LOW');
      clickUpdate();

      // Assert
      expect(screen.queryByRole('dialog')).toBeNull();
      expect(onSubmit).toHaveBeenCalledWith(['marking-low'], false);
    });
  });
});
