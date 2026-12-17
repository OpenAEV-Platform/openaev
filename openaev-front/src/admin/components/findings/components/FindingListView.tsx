import { Checkbox, Tooltip, TooltipContent, TooltipTrigger } from '@filigran/design-system';
import { Box, List, ListItem, ListItemButton, ListItemIcon, ListItemText } from '@mui/material';
import { Binoculars } from 'mdi-material-ui';
import { type CSSProperties, type ReactNode, type SyntheticEvent } from 'react';
import { Link } from 'react-router';

import markingsColumn from '../../../../components/common/list/markingsColumn';
import type { QueryableHelpers } from '../../../../components/common/queryable/QueryableHelpers';
import SortHeadersComponentV2 from '../../../../components/common/queryable/sort/SortHeadersComponentV2';
import useBodyItemsStyles from '../../../../components/common/queryable/style/style';
import Empty from '../../../../components/Empty';
import { FDS } from '../../../../components/fds-tokens.generated';
import FindingIcon from '../../../../components/FindingIcon';
import { useFormatter } from '../../../../components/i18n';
import ItemTargets from '../../../../components/ItemTargets';
import PaginatedListLoader from '../../../../components/PaginatedListLoader';
import { OpenCrqRowMark } from '../../../../components/xtm/XtmOpenCrq';
import { OpenCtiRowMark } from '../../../../components/xtm/XtmPivot';
import { type FindingSimple, type TargetSimple } from '../../../../utils/api-types';
import { useIsFeatureEnabled } from '../../../../utils/utils';
import ContractOutputElementType from '../ContractOutputElementType';
import FindingSource from './FindingSource';

/**
 * Row selection, for the bulk actions of the list. Absent, the list has no checkboxes. The header
 * checkbox selects or clears the findings loaded so far; the toolbar replaces the column headers
 * while something is selected.
 */
export interface FindingSelection {
  selectedIds: string[];
  onToggleFinding: (finding: FindingSimple, event: SyntheticEvent) => void;
  onToggleAll: () => void;
  toolbar: ReactNode;
}

interface Props {
  loading: boolean;
  findings: FindingSimple[];
  queryableHelpers: QueryableHelpers;
  hiddenFields?: string[];
  selection?: FindingSelection;
}

const inlineStyles: Record<string, CSSProperties> = ({
  finding_type: { width: '15%' },
  finding_value: { width: '27%' },
  finding_asset: { width: '15%' },
  finding_markings: { width: '13%' },
  finding_sources: { width: '10%' },
  finding_first_seen: { width: '10%' },
  finding_last_seen: { width: '10%' },
});

const FindingListView = ({ loading, findings, queryableHelpers, hiddenFields = [], selection }: Props) => {
  const { t, nsdt } = useFormatter();
  const bodyItemsStyles = useBodyItemsStyles();
  const markingEnabled = useIsFeatureEnabled('MARKING');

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
                  padding: theme.spacing(0.25, 1),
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
      field: 'finding_sources',
      label: 'Sources',
      isSortable: false,
      value: (finding: FindingSimple) => (
        <FindingSource sources={finding.finding_sources?.toSorted((a, b) => a.injector_name.localeCompare(b.injector_name))} />
      ),
    },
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
  // squeezes and truncates the last columns (Asset). Rescale the visible columns proportionally so they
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

  const selectedIds = selection?.selectedIds ?? [];
  const hasSelection = selectedIds.length > 0;
  const allLoadedSelected = findings.length > 0 && findings.every(finding => selectedIds.includes(finding.finding_id));
  // Design system Checkbox contract: a partial selection shows the header as indeterminate.
  let headerChecked: boolean | 'indeterminate' = false;
  if (allLoadedSelected) {
    headerChecked = true;
  } else if (hasSelection) {
    headerChecked = 'indeterminate';
  }

  return (
    <List disablePadding>
      <ListItem
        sx={hasSelection
          ? {
              // Bulk actions bar: the same symmetric padding and accent as the other lists.
              backgroundColor: 'background.accent',
              paddingBlock: 0.5,
            }
          : {
              textTransform: 'uppercase',
              paddingTop: 0,
            }}
      >
        {selection && (
          <ListItemIcon style={{ minWidth: 40 }}>
            <Checkbox
              aria-label={t('Select all')}
              checked={headerChecked}
              onCheckedChange={selection.onToggleAll}
            />
          </ListItemIcon>
        )}
        {hasSelection && selection ? (
          <ListItemText primary={selection.toolbar} />
        ) : (
          <>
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
          </>
        )}
      </ListItem>
      {loading
        ? <PaginatedListLoader Icon={Binoculars} headers={visibleHeaders} headerStyles={visibleStyles} withCheckbox={Boolean(selection)} />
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
                {selection && (
                  <ListItemIcon
                    style={{ minWidth: 40 }}
                    onClick={event => selection.onToggleFinding(finding, event)}
                  >
                    <Checkbox
                      aria-label={finding.finding_value}
                      checked={selectedIds.includes(finding.finding_id)}
                    />
                  </ListItemIcon>
                )}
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
  );
};

export default FindingListView;
