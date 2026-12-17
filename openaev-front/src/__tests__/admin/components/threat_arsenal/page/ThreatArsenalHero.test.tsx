import { TooltipProvider } from '@filigran/design-system';
import { cleanup, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';

vi.mock('../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (key: string) => key }) }));
vi.mock(import('../../../../../utils/utils'), async importOriginal => ({
  ...await importOriginal(),
  useIsFeatureEnabled: () => true,
}));
vi.mock('../../../../../actions/threat_arsenals/threatArsenal-actions', () => ({
  searchThreatArsenalActions: () => Promise.resolve({ data: { totalElements: 12 } }),
  fetchThreatArsenalFacetCounts: () => Promise.resolve({
    data: {
      platforms: {},
      statuses: {},
      approvals: {
        PENDING: 3,
        REJECTED: 0,
      },
    },
  }),
}));
vi.mock('../../../../../actions/catalog/payload-catalog-actions', () => ({ searchAvailableActions: () => Promise.resolve({ data: { totalElements: 4 } }) }));

const { default: ThreatArsenalHero } = await import('../../../../../admin/components/threat_arsenal/page/ThreatArsenalHero');

describe('ThreatArsenalHero', () => {
  afterEach(() => {
    cleanup();
  });

  it('given_theCatalogue_should_showTheActiveAndNotInstalledCounts', async () => {
    // Act
    render(
      <TooltipProvider>
        <MemoryRouter>
          <ThreatArsenalHero />
        </MemoryRouter>
      </TooltipProvider>,
    );

    // Assert
    await waitFor(() => expect(screen.getByRole('link', { name: /Not installed/ }).textContent).toContain('4'));
    expect(screen.getByRole('link', { name: /Not installed/ }).getAttribute('href')).toBe('/admin/threat-arsenal/available');
    expect(screen.getByRole('link', { name: /Active/ }).textContent).toContain('12');
  });

  it('given_versionsWaitingForApproval_should_linkToThemAndHideEmptyApprovalTiles', async () => {
    // Act
    render(
      <TooltipProvider>
        <MemoryRouter>
          <ThreatArsenalHero />
        </MemoryRouter>
      </TooltipProvider>,
    );

    // Assert
    await waitFor(() => expect(screen.getByRole('link', { name: /Pending approval/ }).textContent).toContain('3'));
    expect(screen.getByRole('link', { name: /Pending approval/ }).getAttribute('href')).toMatch(/^\/admin\/threat-arsenal\?query=/);
    expect(screen.queryByRole('link', { name: /Rejected/ })).toBeNull();
  });
});
