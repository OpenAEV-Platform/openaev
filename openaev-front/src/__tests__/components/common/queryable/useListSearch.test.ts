import { act, renderHook } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';

import useListSearch from '../../../../components/common/queryable/useListSearch';
import { type SearchPaginationInput } from '../../../../utils/api-types';

const input = (page: number): SearchPaginationInput => ({
  page,
  size: 20,
});

describe('useListSearch', () => {
  it('given_a_superseded_search_that_fails_should_not_report_the_list_as_failed', async () => {
    // Arrange
    let failFirst: (error: Error) => void = () => {};
    const search = vi.fn()
      .mockReturnValueOnce(new Promise((_, reject) => {
        failFirst = reject;
      }))
      .mockResolvedValue({ data: { content: [] } });
    const { result } = renderHook(() => useListSearch(search));

    // Act
    await act(async () => {
      const first = result.current.paginationProps.fetch(input(0)).catch(() => 'rejected');
      await result.current.paginationProps.fetch(input(1));
      failFirst(new Error('superseded'));
      expect(await first).toBe('rejected');
    });

    // Assert
    expect(result.current.failed).toBe(false);
  });

  it('given_a_failed_search_should_hide_the_total_until_the_retry_starts', async () => {
    // Arrange
    const search = vi.fn().mockRejectedValueOnce(new Error('failed')).mockResolvedValue({ data: { content: [] } });
    const { result } = renderHook(() => useListSearch(search));

    // Act
    await act(async () => {
      await result.current.paginationProps.fetch(input(0)).catch(() => {});
    });

    // Assert
    expect(result.current.failed).toBe(true);
    expect(result.current.paginationProps.disablePagination).toBe(true);
    act(() => result.current.retry());
    expect(result.current.paginationProps.reloadContentCount).toBe(1);
    await act(async () => {
      await result.current.paginationProps.fetch(input(0));
    });
    expect(result.current.paginationProps.disablePagination).toBe(false);
  });
});
