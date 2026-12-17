import * as qs from 'qs';
import { type FunctionComponent, type ReactNode, useMemo } from 'react';

import { searchAvailableActions } from '../../../../actions/catalog/payload-catalog-actions';
import { searchThreatArsenalActions } from '../../../../actions/threat_arsenals/threatArsenal-actions';
import MarketplaceHero from '../../../../components/common/marketplace/page/MarketplaceHero';
import useCatalogStat from '../../../../components/common/marketplace/page/useCatalogStat';
import { generateFilterId } from '../../../../components/common/queryable/filter/FilterUtils';
import { buildSearchPagination } from '../../../../components/common/queryable/QueryableUtils';
import { useFormatter } from '../../../../components/i18n';
import { THREAT_ARSENAL_BASE_URL } from '../../../../constants/BaseUrls';
import useSearchTotal from '../../../../utils/hooks/useSearchTotal';
import useThreatArsenalFacetCounts from '../useThreatArsenalFacetCounts';

type ApprovalTileStatus = 'PENDING' | 'REJECTED';

// The Active list reads its filters from the `query` parameter (key "threat-arsenal"): an approval
// tile opens it filtered on that approval status.
const approvalFilteredList = (status: ApprovalTileStatus) => {
  const input = buildSearchPagination({
    filterGroup: {
      mode: 'and',
      filters: [{
        id: generateFilterId(),
        key: 'action_payload_approval_status',
        operator: 'eq',
        mode: 'and',
        values: [status],
      }],
    },
    sorts: [{
      property: 'action_updated_at',
      direction: 'DESC',
    }],
  });
  return `${THREAT_ARSENAL_BASE_URL}?query=${encodeURIComponent(btoa(qs.stringify({
    ...input,
    key: 'threat-arsenal',
  }, { allowEmptyArrays: true })))}`;
};

interface Props { action?: ReactNode }

// Same header on both tabs: only its action changes.
const ThreatArsenalHero: FunctionComponent<Props> = ({ action }) => {
  const { t } = useFormatter();
  // The whole arsenal and catalogue, never the current page or filters.
  const active = useSearchTotal(searchThreatArsenalActions) ?? 0;
  const notInstalled = useCatalogStat(searchAvailableActions, {
    id: 'not-installed',
    label: t('Not installed'),
    icon: 'download',
    to: `${THREAT_ARSENAL_BASE_URL}/available`,
  });
  // The work waiting for approval: shown only when there is something to act on.
  const allActions = useMemo(() => buildSearchPagination({}), []);
  const approvals = useThreatArsenalFacetCounts(allActions)?.approvals;
  const approvalStats = [
    {
      id: 'pending-approval',
      label: t('Pending approval'),
      value: approvals?.PENDING ?? 0,
      icon: 'clock' as const,
      to: approvalFilteredList('PENDING'),
    },
    {
      id: 'rejected',
      label: t('Rejected'),
      value: approvals?.REJECTED ?? 0,
      icon: 'circle-x' as const,
      to: approvalFilteredList('REJECTED'),
    },
  ].filter(stat => stat.value > 0);

  return (
    <MarketplaceHero
      title={t('Threat Arsenal')}
      subtitle={t('Browse, install and version the actions your simulations run.')}
      stats={[
        {
          id: 'active',
          label: t('Active'),
          value: active,
          icon: 'layers-2',
          to: THREAT_ARSENAL_BASE_URL,
        },
        ...notInstalled,
        ...approvalStats,
      ]}
      action={action}
    />
  );
};

export default ThreatArsenalHero;
