import { act, renderHook } from '@testing-library/react';
import { type ReactNode } from 'react';
import { MemoryRouter, useLocation, useSearchParams } from 'react-router';
import { beforeEach, describe, expect, it } from 'vitest';

import { buildExternalIdSearch } from '../../../../components/common/queryable/filter/FilterUtils';
import { initSorting } from '../../../../components/common/queryable/Page';
import { buildSearchPagination } from '../../../../components/common/queryable/QueryableUtils';
import { useQueryableWithLocalStorage } from '../../../../components/common/queryable/useQueryableWithLocalStorage';

const KEY = 'vulnerability_external_id';
const DEFAULTS = buildSearchPagination({ sorts: initSorting(KEY) });

const useList = () => {
  const [searchParams] = useSearchParams();
  return useQueryableWithLocalStorage('vulnerability', DEFAULTS, buildExternalIdSearch(searchParams, KEY, DEFAULTS));
};

const openAt = (url: string) => renderHook(useList, { wrapper: ({ children }: { children: ReactNode }) => <MemoryRouter initialEntries={[url]}>{children}</MemoryRouter> });

describe('a list opened on one object', () => {
  beforeEach(() => localStorage.clear());

  it('given_external_id_should_filter_exactly_over_the_stored_state', () => {
    // Arrange
    const visit = openAt('/list');
    act(() => visit.result.current.queryableHelpers.textSearchHelpers.handleTextSearch('mimikatz'));
    visit.unmount();

    // Act
    const { result } = openAt('/list?external_id=CVE-2024-1234');

    // Assert
    expect(result.current.searchPaginationInput.textSearch ?? '').toBe('');
    expect(result.current.searchPaginationInput.filterGroup?.filters).toMatchObject([{
      key: KEY,
      operator: 'eq',
      values: ['CVE-2024-1234'],
    }]);
  });

  it('given_cleared_filter_should_show_the_whole_list_and_filter_again_on_the_next_link', () => {
    // Arrange
    const first = openAt('/list?external_id=CVE-2024-1234');

    // Act
    act(() => first.result.current.queryableHelpers.filterHelpers.handleClearAllFilters());

    // Assert
    expect(first.result.current.searchPaginationInput.filterGroup?.filters ?? []).toEqual([]);
    first.unmount();
    expect(openAt('/list?external_id=CVE-2024-1234').result.current.searchPaginationInput.filterGroup?.filters).toHaveLength(1);
  });

  it('given_cleared_filter_should_drop_the_external_id_from_the_url', () => {
    // Arrange
    const { result } = renderHook(() => ({
      list: useList(),
      location: useLocation(),
    }), { wrapper: ({ children }: { children: ReactNode }) => <MemoryRouter initialEntries={['/list?external_id=CVE-2024-1234']}>{children}</MemoryRouter> });
    act(() => result.current.list.queryableHelpers.uriHelpers?.updateUri());
    expect(new URLSearchParams(result.current.location.search).has('query')).toBe(true);

    // Act
    act(() => result.current.list.queryableHelpers.filterHelpers.handleClearAllFilters());
    act(() => result.current.list.queryableHelpers.uriHelpers?.updateUri());

    // Assert
    expect(new URLSearchParams(result.current.location.search).has('external_id')).toBe(false);
  });

  it('given_return_to_a_linked_list_should_not_store_the_filter_of_the_link', () => {
    // Arrange: the list rewrites its URL, the user opens an object and comes back to that URL
    const visit = renderHook(() => ({
      list: useList(),
      location: useLocation(),
    }), { wrapper: ({ children }: { children: ReactNode }) => <MemoryRouter initialEntries={['/list?external_id=CVE-2024-1234']}>{children}</MemoryRouter> });
    act(() => visit.result.current.list.queryableHelpers.uriHelpers?.updateUri());
    const { pathname, search } = visit.result.current.location;
    expect(new URLSearchParams(search).has('query')).toBe(true);
    visit.unmount();

    // Act
    const back = openAt(`${pathname}${search}`);
    act(() => back.result.current.queryableHelpers.paginationHelpers.handleChangePage(1));
    expect(back.result.current.searchPaginationInput.filterGroup?.filters).toHaveLength(1);
    back.unmount();

    // Assert
    expect(openAt('/list').result.current.searchPaginationInput.filterGroup?.filters ?? []).toEqual([]);
  });

  it('given_link_visit_should_not_change_the_stored_preferences', () => {
    // Arrange
    const visit = openAt('/list');
    act(() => visit.result.current.queryableHelpers.textSearchHelpers.handleTextSearch('mimikatz'));
    visit.unmount();

    // Act
    openAt('/list?external_id=CVE-2024-1234').unmount();

    // Assert
    expect(openAt('/list').result.current.searchPaginationInput.textSearch).toBe('mimikatz');
  });
});
