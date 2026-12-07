import { useState } from 'react';

import { searchDistinctFindings } from '../../../actions/findings/finding-actions';
import Breadcrumbs from '../../../components/Breadcrumbs';
import MarketplaceBrowser from '../../../components/common/marketplace/page/MarketplaceBrowser';
import MarketplaceHero from '../../../components/common/marketplace/page/MarketplaceHero';
import MarketplaceLoadMore from '../../../components/common/marketplace/results/MarketplaceLoadMore';
import MarketplaceSortSelect from '../../../components/common/marketplace/toolbar/MarketplaceSortSelect';
import MarketplaceViewToggle from '../../../components/common/marketplace/toolbar/MarketplaceViewToggle';
import useMarketplaceView from '../../../components/common/marketplace/toolbar/useMarketplaceView';
import { initSorting } from '../../../components/common/queryable/Page';
import PaginationComponentV2 from '../../../components/common/queryable/pagination/PaginationComponentV2';
import { buildSearchPagination } from '../../../components/common/queryable/QueryableUtils';
import { useQueryableWithLocalStorage } from '../../../components/common/queryable/useQueryableWithLocalStorage';
import { useFormatter } from '../../../components/i18n';
import { type AggregatedFindingOutput, type SearchPaginationInput } from '../../../utils/api-types';
import FindingCardView from './components/FindingCardView';
import FindingListView from './components/FindingListView';
import FindingSidebar from './components/FindingSidebar';

const AVAILABLE_FILTER_NAMES = [
  'finding_type',
  'finding_created_at',
  'finding_updated_at',
  'finding_asset_groups',
  'finding_assets',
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
    field: 'finding_created_at',
    label: 'First seen',
  },
  {
    field: 'finding_updated_at',
    label: 'Last seen',
  },
];

const Findings = () => {
  const { t } = useFormatter();
  const [loading, setLoading] = useState<boolean>(true);
  const { viewMode, handleViewModeChange } = useMarketplaceView('findings:view-mode');
  const [findings, setFindings] = useState<AggregatedFindingOutput[]>([]);

  const { queryableHelpers, searchPaginationInput } = useQueryableWithLocalStorage(
    `findings-v2`,
    buildSearchPagination({ sorts: initSorting('finding_updated_at', 'DESC') }),
  );
  const totalElements = queryableHelpers.paginationHelpers.getTotalElements();

  const search = (input: SearchPaginationInput) => {
    setLoading(true);
    return searchDistinctFindings(input).finally(() => setLoading(false));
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
        hero={<MarketplaceHero title={t('Findings')} />}
        sidebar={(
          <FindingSidebar
            searchPaginationInput={searchPaginationInput}
            filterHelpers={queryableHelpers.filterHelpers}
          />
        )}
        toolbar={(
          <PaginationComponentV2
            resultsCount
            infiniteScroll
            topBarButtons={<MarketplaceViewToggle value={viewMode} onChange={handleViewModeChange} />}
            fetch={search}
            searchPaginationInput={searchPaginationInput}
            setContent={setFindings}
            entityPrefix="finding"
            availableFilterNames={AVAILABLE_FILTER_NAMES}
            queryableHelpers={queryableHelpers}
            filtersEndSlot={viewMode === 'grid'
              ? <MarketplaceSortSelect sortHelpers={queryableHelpers.sortHelpers} options={SORT_OPTIONS} descendingFields={['finding_created_at', 'finding_updated_at']} />
              : null}
          />
        )}
      >
        {viewMode === 'list'
          ? (
              <FindingListView
                loading={loadingFirstPage}
                findings={findings}
                queryableHelpers={queryableHelpers}
              />
            )
          : (
              <FindingCardView
                loading={loadingFirstPage}
                findings={findings}
              />
            )}
        <MarketplaceLoadMore
          hasMore={findings.length < totalElements}
          loading={loading && searchPaginationInput.page > 0}
          paused={loadingFirstPage}
          onLoadMore={() => queryableHelpers.paginationHelpers.handleChangePage(searchPaginationInput.page + 1)}
        />
      </MarketplaceBrowser>
    </>
  );
};

export default Findings;
