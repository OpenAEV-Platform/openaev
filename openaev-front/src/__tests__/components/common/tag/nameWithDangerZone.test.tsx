import { TooltipProvider } from '@filigran/design-system';
import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import nameWithDangerZone from '../../../../components/common/tag/nameWithDangerZone';

vi.mock('../../../../components/i18n', () => ({ useFormatter: () => ({ t: (value: string) => value }) }));

describe('nameWithDangerZone', () => {
  afterEach(() => {
    cleanup();
  });

  it('given_protected_entity_should_render_name_and_danger_zone_chip', () => {
    // Arrange
    const cell = nameWithDangerZone('Admin', true, 'It cannot be deleted.');

    // Act
    render(<TooltipProvider>{cell}</TooltipProvider>);

    // Assert
    expect(screen.getByText('Admin')).toBeTruthy();
    expect(screen.getByText('Danger Zone')).toBeTruthy();
  });

  it.each([false, undefined])('given_protected_%s_should_render_name_only', (isProtected) => {
    // Act
    const cell = nameWithDangerZone('Observers', isProtected, 'It cannot be deleted.');

    // Assert
    expect(cell).toBe('Observers');
  });
});
