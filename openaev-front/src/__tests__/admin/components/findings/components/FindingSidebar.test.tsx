import '@testing-library/jest-dom/vitest';

import { cleanup, fireEvent, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import FindingSidebar from '../../../../../admin/components/findings/components/FindingSidebar';
import { type FilterHelpers } from '../../../../../components/common/queryable/filter/FilterHelpers';
import { type Filter, type FindingFacetCountsOutput, type SearchPaginationInput } from '../../../../../utils/api-types';
import { renderInApp } from '../findingTestUtils';

// -- MOCKS --

const mockFetchFacetCounts = vi.fn<() => Promise<{ data: FindingFacetCountsOutput }>>();

vi.mock('../../../../../actions/findings/finding-actions', () => ({ fetchFindingFacetCounts: () => mockFetchFacetCounts() }));

// -- HELPERS --

const aFilter = (key: string, values: string[]): Filter => ({
  id: `filter-${key}`,
  key,
  operator: 'eq',
  mode: 'and',
  values,
});

const renderSidebar = (filters: Filter[] = []) => {
  const filterHelpers = {
    handleAddFilterWithEmptyValue: vi.fn(),
    handleRemoveFilterById: vi.fn(),
    handleRemoveFilterByKey: vi.fn(),
    handleUpdateValuesById: vi.fn(),
  };
  const searchPaginationInput = {
    filterGroup: {
      mode: 'and',
      filters,
    },
  } as SearchPaginationInput;
  renderInApp(<FindingSidebar searchPaginationInput={searchPaginationInput} filterHelpers={filterHelpers as unknown as FilterHelpers} />);
  return filterHelpers;
};

const checkbox = (name: string) => screen.findByRole('checkbox', { name });

// -- TESTS --

describe('FindingSidebar', () => {
  afterEach(() => {
    cleanup();
    vi.clearAllMocks();
  });

  describe('type facet', () => {
    it('should add a type filter when a type is checked for the first time', async () => {
      // Arrange
      mockFetchFacetCounts.mockResolvedValue({ data: { types: { ipv4: 2 } } });
      const helpers = renderSidebar();

      // Act
      fireEvent.click(await checkbox('IPv4'));

      // Assert
      expect(helpers.handleAddFilterWithEmptyValue).toHaveBeenCalledWith(expect.objectContaining({
        key: 'finding_type',
        values: ['ipv4'],
      }));
    });

    it('should check the types of the current filter and drop the filter when the last one is unchecked', async () => {
      // Arrange
      mockFetchFacetCounts.mockResolvedValue({ data: { types: { ipv4: 2 } } });
      const helpers = renderSidebar([aFilter('finding_type', ['ipv4'])]);
      const ipv4 = await checkbox('IPv4');

      // Act
      fireEvent.click(ipv4);

      // Assert
      expect(ipv4).toHaveAttribute('aria-checked', 'true');
      expect(helpers.handleRemoveFilterById).toHaveBeenCalledWith('filter-finding_type');
    });

    it('should show the count of each type and grey out the types with no finding', async () => {
      // Arrange + Act
      mockFetchFacetCounts.mockResolvedValue({ data: { types: { ipv4: 7 } } });
      renderSidebar();

      // Assert
      await waitFor(() => expect(screen.getByText('7')).toBeInTheDocument());
      expect(screen.getByRole('checkbox', { name: 'IPv4' })).not.toBeDisabled();
      expect(screen.getByRole('checkbox', { name: 'CVE' })).toBeDisabled();
    });

    it('should keep every type usable when the counts cannot be loaded', async () => {
      // Arrange + Act
      mockFetchFacetCounts.mockRejectedValue(new Error('403'));
      renderSidebar();

      // Assert
      await waitFor(() => expect(mockFetchFacetCounts).toHaveBeenCalled());
      expect(await checkbox('CVE')).not.toBeDisabled();
    });
  });

  it('should have no asset section, the assets being filtered from the filter bar', async () => {
    // Arrange + Act
    mockFetchFacetCounts.mockResolvedValue({ data: { types: {} } });
    renderSidebar();

    // Assert
    await checkbox('IPv4');
    expect(screen.queryByText('Asset')).toBeNull();
  });
});
