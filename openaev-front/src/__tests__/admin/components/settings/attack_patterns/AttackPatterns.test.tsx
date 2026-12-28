import { TooltipProvider } from '@filigran/design-system';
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
vi.mock('../../../../../utils/permissions/permissionsContext', () => ({
  Can: ({ children }: { children: ReactNode }) => <>{children}</>,
  useAbility: () => ({ can: () => true }),
}));
vi.mock('../../../../../components/Breadcrumbs', () => ({ default: () => <div /> }));
vi.mock('../../../../../components/common/ExportButton', () => ({ default: () => <div /> }));
vi.mock('../../../../../components/common/queryable/sort/SortHeadersComponentV2', () => ({ default: () => <div /> }));
vi.mock('../../../../../components/common/queryable/filter/fetchFilterableProperties', () => ({
  default: () => Promise.resolve([{
    schema_property_name: 'attack_pattern_external_id',
    schema_property_type: 'string',
    schema_property_type_array: false,
    schema_property_has_dynamic_value: false,
  }]),
}));
vi.mock('../../../../../components/xtm/XtmPivot', () => ({ OpenCtiRowMark: () => null }));
vi.mock('../../../../../admin/components/settings/TaxonomiesMenu', () => ({ default: () => <div /> }));
vi.mock('../../../../../admin/components/settings/attack_patterns/AttackPatternPopover', () => ({ default: () => <div /> }));
vi.mock('../../../../../admin/components/settings/attack_patterns/CreateAttackPattern', () => ({ default: () => <div /> }));

const renderAt = (url: string) => render(
  <MemoryRouter initialEntries={[url]}>
    <TooltipProvider>
      <AttackPatterns />
    </TooltipProvider>
  </MemoryRouter>,
);

const lastInput = () => mockSearch.mock.calls.at(-1)?.[0];

describe('AttackPatterns', () => {
  beforeEach(() => {
    localStorage.clear();
    mockSearch.mockReset();
    mockSearch.mockResolvedValue({
      data: {
        content: [],
        pageable: { pageNumber: 0 },
        totalElements: 0,
        totalPages: 0,
      },
    });
  });

  afterEach(() => cleanup());

  it('given_external_id_in_url_should_filter_on_exactly_that_technique', async () => {
    // Act
    renderAt('/admin/settings/taxonomies/attack_patterns?external_id=T1059');

    // Assert
    await waitFor(() => expect(mockSearch).toHaveBeenCalled());
    expect(lastInput().textSearch ?? '').toBe('');
    expect(lastInput().filterGroup.filters).toMatchObject([{
      key: 'attack_pattern_external_id',
      operator: 'eq',
      values: ['T1059'],
    }]);
    expect(await screen.findByText('T1059')).toBeTruthy();
  });

  it('given_no_external_id_should_load_the_whole_list', async () => {
    // Act
    renderAt('/admin/settings/taxonomies/attack_patterns');

    // Assert
    await waitFor(() => expect(mockSearch).toHaveBeenCalled());
    expect(lastInput().filterGroup?.filters ?? []).toEqual([]);
  });
});
