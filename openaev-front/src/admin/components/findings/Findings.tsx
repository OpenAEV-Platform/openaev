import { Alert } from '@filigran/design-system';
import { useState } from 'react';

import { searchFindings } from '../../../actions/findings/finding-actions';
import Breadcrumbs from '../../../components/Breadcrumbs';
import MarketplaceBrowser from '../../../components/common/marketplace/page/MarketplaceBrowser';
import MarketplaceLoadMore from '../../../components/common/marketplace/results/MarketplaceLoadMore';
import MarketplaceSortSelect from '../../../components/common/marketplace/toolbar/MarketplaceSortSelect';
import MarketplaceViewToggle from '../../../components/common/marketplace/toolbar/MarketplaceViewToggle';
import useMarketplaceView from '../../../components/common/marketplace/toolbar/useMarketplaceView';
import { initSorting } from '../../../components/common/queryable/Page';
import PaginationComponentV2 from '../../../components/common/queryable/pagination/PaginationComponentV2';
import { buildSearchPagination } from '../../../components/common/queryable/QueryableUtils';
import { useQueryableWithLocalStorage } from '../../../components/common/queryable/useQueryableWithLocalStorage';
import { useFormatter } from '../../../components/i18n';
import { type FindingSimple, type SearchPaginationInput } from '../../../utils/api-types';
import FindingCardView from './components/FindingCardView';
import FindingHero from './components/FindingHero';
import FindingListView from './components/FindingListView';
import FindingSidebar from './components/FindingSidebar';

const AVAILABLE_FILTER_NAMES = [
  'finding_type',
  'finding_first_seen',
  'finding_last_seen',
  'finding_asset_groups',
  'finding_assets',
  'finding_sources',
];

// Sort options of the grid view's "Sort by" select: the sortable columns of the list view.
const SORT_OPTIONS = [
  {
    field: 'finding_type',
    label: 'Type',
  },
  {
    field: 'finding_value',
    label: 'Value',
  },
  {
    field: 'finding_first_seen',
    label: 'First seen',
  },
  {
    field: 'finding_last_seen',
    label: 'Last seen',
  },
];

const Findings = () => {
  const { t } = useFormatter();
  const [loading, setLoading] = useState<boolean>(true);
  // A failed search is shown as an error, never as an empty list.
  const [searchFailed, setSearchFailed] = useState<boolean>(false);
  const { viewMode, handleViewModeChange } = useMarketplaceView('findings:view-mode');
  const [findings, setFindings] = useState<FindingSimple[]>([]);

  const { queryableHelpers, searchPaginationInput } = useQueryableWithLocalStorage(
    `findings-v3`,
    buildSearchPagination({ sorts: initSorting('finding_last_seen', 'DESC') }),
  );
  const totalElements = queryableHelpers.paginationHelpers.getTotalElements();

  const search = (input: SearchPaginationInput) => {
    setLoading(true);
    setSearchFailed(false);
    return searchFindings(input)
      .catch((error: unknown) => {
        setSearchFailed(true);
        throw error;
      })
      .finally(() => setLoading(false));
  };

  const loadingFirstPage = loading && searchPaginationInput.page === 0;

  return (
    <>
      <Breadcrumbs
        variant="list"
        elements={[{
          label: t('Findings'),
          current: true,
        }]}
      />
      <MarketplaceBrowser
        hero={<FindingHero />}
        sidebar={(
          <FindingSidebar
            searchPaginationInput={searchPaginationInput}
            filterHelpers={queryableHelpers.filterHelpers}
          />
        )}
        toolbar={(
          <PaginationComponentV2
            // The count comes from the last successful search: hidden while the search failed.
            resultsCount={!searchFailed}
            infiniteScroll
            topBarButtons={<MarketplaceViewToggle value={viewMode} onChange={handleViewModeChange} />}
            fetch={search}
            searchPaginationInput={searchPaginationInput}
            setContent={setFindings}
            entityPrefix="finding"
            availableFilterNames={AVAILABLE_FILTER_NAMES}
            queryableHelpers={queryableHelpers}
            filtersEndSlot={viewMode === 'grid'
              ? <MarketplaceSortSelect sortHelpers={queryableHelpers.sortHelpers} options={SORT_OPTIONS} descendingFields={['finding_first_seen', 'finding_last_seen']} />
              : null}
          />
        )}
      >
        {searchFailed && !loading && (
          <Alert severity="error" title={t('The findings could not be loaded.')} data-testid="findings-search-error" />
        )}
        {!searchFailed && viewMode === 'list' && (
          <FindingListView
            loading={loadingFirstPage}
            findings={findings}
            queryableHelpers={queryableHelpers}
          />
        )}
        {!searchFailed && viewMode !== 'list' && (
          <FindingCardView
            loading={loadingFirstPage}
            findings={findings}
          />
        )}
        <MarketplaceLoadMore
          hasMore={!searchFailed && findings.length < totalElements}
          loading={loading && searchPaginationInput.page > 0}
          paused={loadingFirstPage}
          onLoadMore={() => queryableHelpers.paginationHelpers.handleChangePage(searchPaginationInput.page + 1)}
        />
      </MarketplaceBrowser>
    </>
  );
};

export default Findings;
