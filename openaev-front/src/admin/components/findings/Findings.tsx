import { Alert } from '@filigran/design-system';
import { type SyntheticEvent, useState } from 'react';
import { useSearchParams } from 'react-router';

import { bulkDeleteFindings, searchFindings } from '../../../actions/findings/finding-actions';
import Breadcrumbs from '../../../components/Breadcrumbs';
import MarketplaceBrowser from '../../../components/common/marketplace/page/MarketplaceBrowser';
import MarketplaceLoadMore from '../../../components/common/marketplace/results/MarketplaceLoadMore';
import MarketplaceSortSelect from '../../../components/common/marketplace/toolbar/MarketplaceSortSelect';
import MarketplaceViewToggle from '../../../components/common/marketplace/toolbar/MarketplaceViewToggle';
import useMarketplaceView from '../../../components/common/marketplace/toolbar/useMarketplaceView';
import { buildExternalIdSearch, buildFilter } from '../../../components/common/queryable/filter/FilterUtils';
import { initSorting } from '../../../components/common/queryable/Page';
import PaginationComponentV2 from '../../../components/common/queryable/pagination/PaginationComponentV2';
import { buildSearchPagination } from '../../../components/common/queryable/QueryableUtils';
import { useQueryableWithLocalStorage } from '../../../components/common/queryable/useQueryableWithLocalStorage';
import { useFormatter } from '../../../components/i18n';
import { type FindingSimple, type SearchPaginationInput } from '../../../utils/api-types';
import { useAbility } from '../../../utils/permissions/permissionsContext';
import { ACTIONS, SUBJECTS } from '../../../utils/permissions/types';
import ToolBar from '../common/ToolBar';
import FindingCardView from './components/FindingCardView';
import FindingHero from './components/FindingHero';
import FindingListView from './components/FindingListView';
import FindingSidebar from './components/FindingSidebar';

const AVAILABLE_FILTER_NAMES = [
  'finding_type',
  'finding_value',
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

const defaultSearch = buildSearchPagination({ sorts: initSorting('finding_last_seen', 'DESC') });

const Findings = () => {
  const { t } = useFormatter();
  const [loading, setLoading] = useState<boolean>(true);
  // A failed search is shown as an error, never as an empty list.
  const [searchFailed, setSearchFailed] = useState<boolean>(false);
  const { viewMode, handleViewModeChange } = useMarketplaceView('findings:view-mode');
  const [findings, setFindings] = useState<FindingSimple[]>([]);
  const ability = useAbility();
  const canDelete = ability.can(ACTIONS.DELETE, SUBJECTS.FINDINGS);

  // Selection of the loaded findings, for the bulk delete of the list view.
  const [selectedIds, setSelectedIds] = useState<string[]>([]);
  const toggleFinding = (finding: FindingSimple, event: SyntheticEvent) => {
    event.preventDefault();
    event.stopPropagation();
    setSelectedIds(ids => (ids.includes(finding.finding_id)
      ? ids.filter(id => id !== finding.finding_id)
      : [...ids, finding.finding_id]));
  };
  const toggleAll = () => {
    setSelectedIds(ids => (findings.length > 0 && findings.every(finding => ids.includes(finding.finding_id))
      ? []
      : findings.map(finding => finding.finding_id)));
  };

  // The external id of a link is a CVE: OpenCTI opens the findings it counts on a vulnerability.
  const [searchParams] = useSearchParams();
  const { queryableHelpers, searchPaginationInput } = useQueryableWithLocalStorage(
    `findings-v3`,
    defaultSearch,
    buildExternalIdSearch(searchParams, 'finding_value', defaultSearch, [buildFilter('finding_type', ['cve'], 'eq')]),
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

  const bulkDelete = () => {
    bulkDeleteFindings(selectedIds).then(({ data: deletedIds }) => {
      setFindings(current => current.filter(finding => !deletedIds.includes(finding.finding_id)));
      queryableHelpers.paginationHelpers.handleChangeTotalElements(Math.max(0, totalElements - deletedIds.length));
      setSelectedIds([]);
    });
  };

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
            selection={canDelete
              ? {
                  selectedIds,
                  onToggleFinding: toggleFinding,
                  onToggleAll: toggleAll,
                  toolbar: (
                    <ToolBar
                      numberOfSelectedElements={selectedIds.length}
                      handleClearSelectedElements={() => setSelectedIds([])}
                      handleBulkDelete={bulkDelete}
                      canManage={canDelete}
                      showUpdate={false}
                      deleteConfirmationSingular={t('Do you want to delete this finding? Its occurrences are deleted with it; the injects, simulations and assets it was found on are kept.')}
                      deleteConfirmationPlural={t('Do you want to delete these {count} findings? Their occurrences are deleted with them; the injects, simulations and assets they were found on are kept.', { count: String(selectedIds.length) })}
                    />
                  ),
                }
              : undefined}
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
