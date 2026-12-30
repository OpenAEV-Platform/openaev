import { TooltipProvider } from '@filigran/design-system';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { type ReactNode } from 'react';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import Vulnerabilities from '../../../../../admin/components/settings/vulnerabilities/Vulnerabilities';

const { mockSearch } = vi.hoisted(() => ({ mockSearch: vi.fn() }));

vi.mock('../../../../../actions/vulnerability-actions', () => ({ searchVulnerabilities: mockSearch }));
vi.mock('../../../../../components/i18n', () => ({
  useFormatter: () => ({
    t: (value: string) => value,
    fldt: (value: string) => value,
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
vi.mock('../../../../../components/common/Drawer', () => ({ default: () => null }));
vi.mock('../../../../../components/common/queryable/sort/SortHeadersComponentV2', () => ({ default: () => <div /> }));
vi.mock('../../../../../components/common/queryable/filter/fetchFilterableProperties', () => ({ default: () => Promise.resolve([]) }));
vi.mock('../../../../../components/xtm/XtmCounterpartsEmblem', () => ({ default: () => null }));
vi.mock('../../../../../components/xtm/XtmOpenCrq', () => ({ OpenCrqRowMark: () => null }));
vi.mock('../../../../../components/xtm/XtmPivot', () => ({ OpenCtiRowMark: () => null }));
vi.mock('../../../../../admin/components/settings/TaxonomiesMenu', () => ({ default: () => <div /> }));
vi.mock('../../../../../admin/components/settings/vulnerabilities/CreateVulnerability', () => ({ default: () => <div /> }));
vi.mock('../../../../../admin/components/settings/vulnerabilities/VulnerabilityDetail', () => ({ default: () => <div /> }));
vi.mock('../../../../../admin/components/settings/vulnerabilities/VulnerabilityPopover', () => ({ default: () => <div /> }));

const renderAt = (url: string) => render(
  <MemoryRouter initialEntries={[url]}>
    <TooltipProvider>
      <Vulnerabilities />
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

describe('Vulnerabilities', () => {
  beforeEach(() => {
    localStorage.clear();
    mockSearch.mockReset();
  });

  afterEach(() => cleanup());

  it('given_external_id_with_no_match_should_say_so_only_once_the_search_has_answered', async () => {
    // Arrange
    let answer: (page: unknown) => void = () => {};
    mockSearch.mockReturnValue(new Promise((resolve) => {
      answer = resolve;
    }));

    // Act
    renderAt('/admin/settings/taxonomies/vulnerabilities?external_id=CVE-1999-0001');

    // Assert
    await waitFor(() => expect(mockSearch).toHaveBeenCalled());
    expect(mockSearch.mock.calls.at(-1)?.[0].filterGroup.filters).toMatchObject([{
      key: 'vulnerability_external_id',
      operator: 'eq',
      values: ['CVE-1999-0001'],
    }]);
    expect(screen.queryByText('No results found')).toBeNull();
    answer(pageOf([]));
    expect(await screen.findByText('No results found')).toBeTruthy();
  });

  it('given_a_failed_search_should_show_an_error_and_load_the_list_on_retry', async () => {
    // Arrange
    mockSearch.mockRejectedValueOnce(new Error('search failed')).mockResolvedValue(pageOf([{
      vulnerability_id: 'id-1',
      vulnerability_external_id: 'CVE-2023-20198',
      vulnerability_cvss_v31: 10,
      vulnerability_published: '2023-10-16',
    }]));

    // Act
    renderAt('/admin/settings/taxonomies/vulnerabilities');

    // Assert
    expect(await screen.findByText('The vulnerabilities could not be loaded.')).toBeTruthy();
    expect(screen.queryByText('No results found')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText('CVE-2023-20198')).toBeTruthy();
    expect(screen.queryByText('The vulnerabilities could not be loaded.')).toBeNull();
  });
});
