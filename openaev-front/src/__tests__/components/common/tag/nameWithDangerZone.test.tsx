import { TooltipProvider } from '@filigran/design-system';
import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { groupNameWithDangerZone } from '../../../../../admin/components/settings/groups/protectedGroup';

vi.mock('../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (value: string) => value }) }));

const t = (value: string) => value;

describe('groupNameWithDangerZone', () => {
  afterEach(() => {
    cleanup();
  });

  it('given_protected_group_should_render_name_and_danger_zone_chip', () => {
    // Arrange
    const cell = groupNameWithDangerZone('Admin', true, t);

    // Act
    render(<TooltipProvider>{cell}</TooltipProvider>);

    // Assert
    expect(screen.getByText('Admin')).toBeTruthy();
    expect(screen.getByText('Danger Zone')).toBeTruthy();
  });

  it.each([false, undefined])('given_protected_%s_should_render_name_only', (isProtected) => {
    // Act
    const cell = groupNameWithDangerZone('Observers', isProtected, t);

    // Assert
    expect(cell).toBe('Observers');
  });
});
