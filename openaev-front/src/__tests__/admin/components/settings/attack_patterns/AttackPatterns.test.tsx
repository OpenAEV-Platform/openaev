import { TooltipProvider } from '@filigran/design-system';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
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

const pageOf = (content: object[]) => ({
  data: {
    content,
    pageable: { pageNumber: 0 },
    totalElements: content.length,
    totalPages: content.length > 0 ? 1 : 0,
  },
});
const EMPTY_PAGE = pageOf([]);

const lastInput = () => mockSearch.mock.calls.at(-1)?.[0];

describe('AttackPatterns', () => {
  beforeEach(() => {
    localStorage.clear();
    mockSearch.mockReset();
    mockSearch.mockResolvedValue(EMPTY_PAGE);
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

  it('given_no_match_should_say_so_only_once_the_search_has_answered', async () => {
    // Arrange
    let answer: (page: unknown) => void = () => {};
    mockSearch.mockReturnValue(new Promise((resolve) => {
      answer = resolve;
    }));

    // Act
    renderAt('/admin/settings/taxonomies/attack_patterns?external_id=T0000');

    // Assert
    await waitFor(() => expect(mockSearch).toHaveBeenCalled());
    expect(screen.queryByText('No results found')).toBeNull();
    expect(screen.getAllByLabelText('More actions').length).toBeGreaterThan(0);
    answer(EMPTY_PAGE);
    expect(await screen.findByText('No results found')).toBeTruthy();
    expect(screen.queryByLabelText('More actions')).toBeNull();
  });

  it('given_a_failed_search_should_show_an_error_and_load_the_list_on_retry', async () => {
    // Arrange
    mockSearch.mockRejectedValueOnce(new Error('search failed')).mockResolvedValue(pageOf([{
      attack_pattern_id: 'id-1',
      attack_pattern_external_id: 'T1486',
      attack_pattern_name: 'Data Encrypted for Impact',
      attack_pattern_kill_chain_phases: [],
      attack_pattern_created_at: '2026-12-28',
      attack_pattern_updated_at: '2026-12-28',
    }]));

    // Act
    renderAt('/admin/settings/taxonomies/attack_patterns');

    // Assert
    expect(await screen.findByText('The attack patterns could not be loaded.')).toBeTruthy();
    expect(screen.queryByText('No results found')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText('Data Encrypted for Impact')).toBeTruthy();
    expect(screen.queryByText('The attack patterns could not be loaded.')).toBeNull();
  });
});
