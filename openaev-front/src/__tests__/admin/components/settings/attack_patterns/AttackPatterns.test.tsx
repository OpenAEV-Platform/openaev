import { cleanup, render, screen, waitFor } from '@testing-library/react';
import { type ReactNode } from 'react';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import AttackPatterns from '../../../../../admin/components/settings/attack_patterns/AttackPatterns';

const { mockSearch } = vi.hoisted(() => ({ mockSearch: vi.fn() }));

vi.mock('../../../../../actions/AttackPattern', () => ({ searchAttackPatterns: mockSearch }));
vi.mock('../../../../../components/i18n', () => ({
  useFormatter: () => ({
    t: (value: string) => value,
    nsdt: (value: string) => value,
  }),
}));
vi.mock('../../../../../store', () => ({
  useHelper: () => ({
    killChainPhases: [],
    killChainPhasesMap: {},
    tagsMap: {},
  }),
}));
vi.mock('../../../../../utils/permissions/permissionsContext', () => ({ Can: ({ children }: { children: ReactNode }) => <>{children}</> }));
vi.mock('../../../../../components/Breadcrumbs', () => ({ default: () => <div /> }));
vi.mock('../../../../../components/common/ExportButton', () => ({ default: () => <div /> }));
vi.mock('../../../../../components/common/pagination/SortHeadersComponent', () => ({ default: () => <div /> }));
vi.mock('../../../../../components/xtm/XtmPivot', () => ({ OpenCtiRowMark: () => null }));
vi.mock('../../../../../admin/components/settings/TaxonomiesMenu', () => ({ default: () => <div /> }));
vi.mock('../../../../../admin/components/settings/attack_patterns/AttackPatternPopover', () => ({ default: () => <div /> }));
vi.mock('../../../../../admin/components/settings/attack_patterns/CreateAttackPattern', () => ({ default: () => <div /> }));

const renderAt = (url: string) => render(
  <MemoryRouter initialEntries={[url]}>
    <AttackPatterns />
  </MemoryRouter>,
);

describe('AttackPatterns', () => {
  beforeEach(() => {
    mockSearch.mockReset();
    mockSearch.mockResolvedValue({
      data: {
        content: [],
        totalElements: 0,
        totalPages: 0,
      },
    });
  });

  afterEach(() => cleanup());

  it('given_search_in_url_should_filter_the_list_and_show_the_search', async () => {
    // Act
    renderAt('/admin/settings/taxonomies/attack_patterns?search=T1059.001');

    // Assert
    await waitFor(() => expect(mockSearch).toHaveBeenCalled());
    expect(mockSearch.mock.calls[0][0]).toMatchObject({ textSearch: 'T1059.001' });
    expect(screen.getByDisplayValue('T1059.001')).toBeTruthy();
  });
});
