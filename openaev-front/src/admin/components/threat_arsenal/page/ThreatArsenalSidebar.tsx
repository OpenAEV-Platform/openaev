import { EditNoteOutlined } from '@mui/icons-material';
import { useMemo } from 'react';

import {
  type AuthorOption,
  buildAuthorRows,
  buildStatusRows,
  useAuthorFacetFilter,
} from '../../../../components/common/facets/ContractFacets';
import { type FacetRow, type FacetSection, FacetSidebar } from '../../../../components/common/facets/FacetFilters';
import { FACET_PLATFORMS, platformFacetIcon } from '../../../../components/common/facets/facetPlatforms';
import useFacetFilterToggle from '../../../../components/common/facets/useFacetFilterToggle';
import { type FilterHelpers } from '../../../../components/common/queryable/filter/FilterHelpers';
import { useFormatter } from '../../../../components/i18n';
import { type SearchPaginationInput } from '../../../../utils/api-types';
import { type IconBarElement } from '../../common/domains/IconBar-model';
import { APPROVAL_FILTER_STATUSES, approvalStatusLabel, DRAFT_STATUS_VALUE } from '../approval/approvalStatusUtils';
import { type ThreatArsenalFacetCounts } from '../useThreatArsenalFacetCounts';

const PLATFORM_FILTER_KEY = 'action_platforms';
const STATUS_FILTER_KEY = 'action_payload_status';
const AUTHOR_FILTER_KEY = 'action_author';
const APPROVAL_FILTER_KEY = 'action_payload_approval_status';

interface Props {
  domainElements: IconBarElement[];
  authorOptions: AuthorOption[];
  // Null until loaded: rows show no count badge meanwhile.
  facetCounts: ThreatArsenalFacetCounts | null;
  searchPaginationInput: SearchPaginationInput;
  filterHelpers: FilterHelpers;
}

// Each row toggles a search filter; the "Add filter" bar handles the other properties.
const ThreatArsenalSidebar = ({ domainElements, authorOptions, facetCounts, searchPaginationInput, filterHelpers }: Props) => {
  const { t } = useFormatter();

  const filters = useMemo(
    () => searchPaginationInput.filterGroup?.filters ?? [],
    [searchPaginationInput.filterGroup],
  );

  const { valuesOf, toggle } = useFacetFilterToggle(searchPaginationInput, filterHelpers);
  const platformValues = valuesOf(PLATFORM_FILTER_KEY);
  const statusValues = valuesOf(STATUS_FILTER_KEY);
  const approvalValues = valuesOf(APPROVAL_FILTER_KEY);
  const {
    authorValues,
    noAuthorActive,
    toggleAuthorValue,
    toggleNoAuthor,
  } = useAuthorFacetFilter(AUTHOR_FILTER_KEY, filters, filterHelpers);

  const sections: FacetSection[] = useMemo(() => {
    const domainRows: FacetRow[] = domainElements.map(element => ({
      value: element.type ?? element.name,
      label: t(element.name),
      count: element.count ?? 0,
      icon: element.icon,
      checked: element.color === 'success',
      onToggle: element.function,
    }));

    const platformRows: FacetRow[] = FACET_PLATFORMS.map(platform => ({
      value: platform,
      label: t(platform),
      count: facetCounts ? facetCounts.platforms[platform] ?? 0 : undefined,
      icon: () => platformFacetIcon(platform),
      checked: platformValues.includes(platform),
      onToggle: () => toggle(PLATFORM_FILTER_KEY, platform),
    }));

    const statusRows = buildStatusRows({
      t,
      statusValues,
      statusCounts: facetCounts?.statuses,
      toggle: value => toggle(STATUS_FILTER_KEY, value),
    });
    // Payload drafts: not a payload status; finds the actions with a draft.
    statusRows.push({
      value: DRAFT_STATUS_VALUE,
      label: t('Draft'),
      count: facetCounts ? facetCounts.statuses?.[DRAFT_STATUS_VALUE] ?? 0 : undefined,
      icon: () => <EditNoteOutlined sx={{ fontSize: 16 }} />,
      checked: statusValues.includes(DRAFT_STATUS_VALUE),
      onToggle: () => toggle(STATUS_FILTER_KEY, DRAFT_STATUS_VALUE),
    });

    // Payload-less built-in actions carry no approval status, so they never match these rows.
    const approvalRows: FacetRow[] = APPROVAL_FILTER_STATUSES.map(status => ({
      value: status,
      label: t(approvalStatusLabel(status)),
      count: facetCounts ? facetCounts.approvals?.[status] ?? 0 : undefined,
      checked: approvalValues.includes(status),
      onToggle: () => toggle(APPROVAL_FILTER_KEY, status),
    }));

    const authorRows = buildAuthorRows({
      authorOptions,
      authorValues,
      noAuthorActive,
      toggleAuthorValue,
      toggleNoAuthor,
      noAuthorLabel: t('No author'),
    });

    return [
      {
        id: 'domains',
        label: t('Domains'),
        rows: domainRows,
      },
      {
        id: 'platforms',
        label: t('Platform'),
        rows: platformRows,
      },
      {
        id: 'status',
        label: t('Status'),
        rows: statusRows,
      },
      {
        id: 'approval',
        label: t('Approval'),
        rows: approvalRows,
      },
      {
        id: 'author',
        label: t('Author'),
        rows: authorRows,
      },
    ].filter(section => section.rows.length > 0);
  }, [domainElements, authorOptions, facetCounts, platformValues, statusValues, approvalValues, authorValues, noAuthorActive, toggle, toggleAuthorValue, toggleNoAuthor, t]);

  return <FacetSidebar sections={sections} />;
};

export default ThreatArsenalSidebar;
