import { Tooltip, TooltipContent, TooltipTrigger } from '@filigran/design-system';
import { Box, List, ListItem, ListItemButton, ListItemIcon, ListItemText, Typography } from '@mui/material';
import { Binoculars } from 'mdi-material-ui';
import { type CSSProperties, useState } from 'react';
import { Link } from 'react-router';

import markingsColumn from '../../../components/common/list/markingsColumn';
import { initSorting, type Page } from '../../../components/common/queryable/Page';
import PaginationComponentV2 from '../../../components/common/queryable/pagination/PaginationComponentV2';
import { buildSearchPagination } from '../../../components/common/queryable/QueryableUtils';
import SortHeadersComponentV2 from '../../../components/common/queryable/sort/SortHeadersComponentV2';
import useBodyItemsStyles from '../../../components/common/queryable/style/style';
import { useQueryableWithLocalStorage } from '../../../components/common/queryable/useQueryableWithLocalStorage';
import Empty from '../../../components/Empty';
import { FDS } from '../../../components/fds-tokens.generated';
import FindingIcon from '../../../components/FindingIcon';
import { useFormatter } from '../../../components/i18n';
import ItemTargets from '../../../components/ItemTargets';
import PaginatedListLoader from '../../../components/PaginatedListLoader';
import { OpenCrqRowMark } from '../../../components/xtm/XtmOpenCrq';
import { OpenCtiRowMark } from '../../../components/xtm/XtmPivot';
import { type FindingSimple, type SearchPaginationInput, type TargetSimple } from '../../../utils/api-types';
import { useIsFeatureEnabled } from '../../../utils/utils';
import ContractOutputElementType from './ContractOutputElementType';

interface Props {
  searchFindings: (input: SearchPaginationInput) => Promise<{ data: Page<FindingSimple> }>;
  filterLocalStorageKey: string;
  contextId?: string;
  // Column fields to hide (e.g. ['finding_first_seen']) — defaults to showing all columns.
  hiddenFields?: string[];
  // Compact mode for embedding in a narrow container (e.g. the attack-path drawer): hides the
  // search/filters/pagination top bar. Defaults to false so the full-page usage is unchanged.
  compact?: boolean;
}

const inlineStyles: Record<string, CSSProperties> = ({
  finding_type: { width: '15%' },
  finding_value: { width: '35%' },
  finding_asset: { width: '15%' },
  finding_markings: { width: '15%' },
  finding_first_seen: { width: '10%' },
  finding_last_seen: { width: '10%' },
});

const FindingList = ({ searchFindings, filterLocalStorageKey, contextId, hiddenFields = [], compact = false }: Props) => {
  const bodyItemsStyles = useBodyItemsStyles();
  const { t, nsdt } = useFormatter();
  const markingEnabled = useIsFeatureEnabled('MARKING');
  const [loading, setLoading] = useState<boolean>(true);

  const availableFilterNames = [
    'finding_type',
    'finding_first_seen',
    'finding_last_seen',
    'finding_asset_groups',
    'finding_assets',
  ];

  const [findings, setFindings] = useState<FindingSimple[]>([]);
  // Total across all pages, tracked in compact mode (no pager) so we can tell the user when the list is
  // truncated instead of silently hiding findings beyond the page.
  const [total, setTotal] = useState<number>(0);
  // Compact mode drops the pager, so raise the page size well above the default to cover most scans; a
  // "showing X of N" note still appears if a run produces more than this.
  const compactPageSize = 100;
  // Default sort on last seen: the most recent activity is what tells whether a finding is still
  // alive or has been solved. The storage key is suffixed (-v3) so browsers that persisted a sort
  // on the former date fields pick up the new one instead of restoring a sort the API refuses.
  const { queryableHelpers, searchPaginationInput } = useQueryableWithLocalStorage(
    `${filterLocalStorageKey}-v3`,
    buildSearchPagination({
      sorts: initSorting('finding_last_seen', 'DESC'),
      ...(compact ? { size: compactPageSize } : {}),
    }),
  );
  const searchFindingsToload = (input: SearchPaginationInput) => {
    setLoading(true);
    return searchFindings(input)
      .then((res) => {
        setTotal(res.data.totalElements);
        return res;
      })
      .finally(() => {
        setLoading(false);
      });
  };

  const headers = [
    {
      field: 'finding_type',
      label: 'Type',
      isSortable: true,
      value: (finding: FindingSimple) => (
        <span style={{
          fontWeight: 600,
          textTransform: 'uppercase',
          fontSize: 11,
          letterSpacing: '0.05em',
        }}
        >
          {t(ContractOutputElementType[finding.finding_type] ?? finding.finding_type)}
        </span>
      ),
    },
    {
      field: 'finding_value',
      label: 'Value',
      isSortable: true,
      // Findings are technical values (ports, sockets, hostnames, credentials...): render them
      // as inline code, mirroring the <pre> block of the finding overview page.
      value: (finding: FindingSimple) => (
        <Box sx={{
          display: 'flex',
          alignItems: 'center',
          // 4 px between the value chip and its OpenCTI mark, as on every chip followed by a mark.
          gap: 0.5,
        }}
        >
          <Tooltip>
            <TooltipTrigger asChild>
              <Box
                component="code"
                sx={theme => ({
                  display: 'inline-block',
                  maxWidth: '95%',
                  padding: '2px 8px',
                  borderRadius: 1,
                  backgroundColor: theme.palette.background.accent,
                  border: `1px solid ${theme.palette.divider}`,
                  fontFamily: 'Consolas, monaco, monospace',
                  fontSize: FDS.scalars['--text-3'],
                  lineHeight: '18px',
                  whiteSpace: 'nowrap',
                  overflow: 'hidden',
                  textOverflow: 'ellipsis',
                  verticalAlign: 'middle',
                })}
              >
                {finding.finding_value}
              </Box>
            </TooltipTrigger>
            {finding.finding_value && <TooltipContent>{finding.finding_value}</TooltipContent>}
          </Tooltip>
          {/* A CVE finding also known in OpenCTI or OpenCRQ carries the product mark linking to it. */}
          {finding.finding_type === 'cve' && (
            <>
              <OpenCtiRowMark kind="vulnerabilities" objectKey={finding.finding_value} />
              <OpenCrqRowMark kind="vulnerabilities" objectKey={finding.finding_value} />
            </>
          )}
        </Box>
      ),
    },
    {
      field: 'finding_asset',
      label: 'Asset',
      isSortable: false,
      value: (finding: FindingSimple) => (
        <ItemTargets
          targets={finding.finding_asset
            ? [{
                target_id: finding.finding_asset.asset_id,
                target_name: finding.finding_asset.asset_name,
                target_type: 'ASSETS',
                // Category + platform drive the chip glyph (taxonomy icon, or the OS brand icon
                // for host-like endpoints) - same rendering as the asset pages.
                target_category: finding.finding_asset.asset_category,
                target_subtype: finding.finding_asset.endpoint_platform,
              } as TargetSimple]
            : []}
        />
      ),
    },
    ...(markingEnabled
      ? [markingsColumn('finding_markings', (finding: FindingSimple) => finding.finding_asset?.asset_markings ?? [])]
      : []),
    {
      field: 'finding_first_seen',
      label: 'First seen',
      isSortable: true,
      value: (finding: FindingSimple) => <>{nsdt(finding.finding_first_seen)}</>,
    },
    {
      field: 'finding_last_seen',
      label: 'Last seen',
      isSortable: true,
      value: (finding: FindingSimple) => <>{nsdt(finding.finding_last_seen)}</>,
    },
  ];

  const visibleHeaders = headers.filter(h => !hiddenFields.includes(h.field));
  // Hiding columns (e.g. the compact drawer) leaves the fixed per-column widths summing to < 100%, which
  // squeezes and truncates the last columns (Assets). Rescale the visible columns proportionally so they
  // fill the row; a no-op in full mode where the widths already total 100%.
  const visibleWidthTotal = visibleHeaders.reduce(
    (sum, h) => sum + (parseFloat(String(inlineStyles[h.field]?.width ?? '0')) || 0),
    0,
  );
  const visibleStyles: Record<string, CSSProperties> = Object.fromEntries(
    visibleHeaders.map((h) => {
      const w = parseFloat(String(inlineStyles[h.field]?.width ?? '0')) || 0;
      return [h.field, {
        ...inlineStyles[h.field],
        ...(visibleWidthTotal > 0 && w > 0 ? { width: `${((w / visibleWidthTotal) * 100).toFixed(2)}%` } : {}),
      }];
    }),
  );

  return (
    <>
      <PaginationComponentV2
        fetch={searchFindingsToload}
        searchPaginationInput={searchPaginationInput}
        setContent={setFindings}
        entityPrefix="finding"
        availableFilterNames={availableFilterNames}
        queryableHelpers={queryableHelpers}
        contextId={contextId}
        searchEnable={!compact}
        disableFilters={compact}
        disablePagination={compact}
      />
      <List>
        <ListItem
          sx={{
            textTransform: 'uppercase',
            paddingTop: 0,
          }}
        >
          <ListItemIcon />
          <ListItemText
            primary={(
              <SortHeadersComponentV2
                headers={visibleHeaders}
                inlineStylesHeaders={visibleStyles}
                sortHelpers={queryableHelpers.sortHelpers}
              />
            )}
          />
        </ListItem>
        {loading
          ? <PaginatedListLoader Icon={Binoculars} headers={visibleHeaders} headerStyles={visibleStyles} />
          : findings.map(finding => (
              <ListItem
                key={finding.finding_id}
                sx={{ height: 50 }}
                divider
                disablePadding
                data-testid="finding-row"
              >
                <ListItemButton
                  sx={{ height: 50 }}
                  component={Link}
                  to={`/admin/findings/${finding.finding_id}`}
                >
                  <ListItemIcon>
                    <FindingIcon findingType={finding.finding_type} />
                  </ListItemIcon>
                  <ListItemText
                    primary={(
                      <div style={bodyItemsStyles.bodyItems}>
                        {visibleHeaders.map(header => (
                          <div
                            key={header.field}
                            style={{
                              ...bodyItemsStyles.bodyItem,
                              ...visibleStyles[header.field],
                            }}
                          >
                            {header.value && header.value(finding)}
                          </div>
                        ))}
                      </div>
                    )}
                  />
                </ListItemButton>
              </ListItem>
            ))}
        {!loading && findings.length === 0 && <Empty message={t('No finding found.')} />}
      </List>
      {/* Compact mode has no pager: if the run produced more findings than one compact page, say so
          explicitly (with the total) so the list never reads as "this inject has N findings". */}
      {compact && !loading && total > findings.length && (
        <Typography
          variant="caption"
          sx={{
            color: 'text.secondary',
            display: 'block',
            px: 2,
            py: 1,
          }}
        >
          {t('Showing {shown} of {total} findings — open the inject to see them all.', {
            shown: findings.length,
            total,
          })}
        </Typography>
      )}
    </>
  );
};

export default FindingList;
