import { LocalFireDepartment } from '@mui/icons-material';
import { Box, Table, TableBody, TableCell, TableHead, TableRow, TableSortLabel, Typography } from '@mui/material';
import { useTheme } from '@mui/material/styles';
import { useMemo, useState } from 'react';

import { SECTION_LABEL_SX } from '../../../../../components/common/detail/detailStyles';
import { useFormatter } from '../../../../../components/i18n';
import { CRITICALITY_DISPLAY } from './attack-path-chokepoints-csv';
import { attackPathChokepointColor } from './attack-path-colors';

export interface AttackPathEndpointRow {
  nodeId: string;
  ref: string;
  label: string;
  ip?: string;
  score: number; // total findings on the endpoint
  criticality?: string; // asset business criticality (VERY_HIGH..LOW / undefined)
  chokepointScore: number; // findings × criticality weight — the ranking metric
  findingCounts: Record<string, number>;
}

interface Props {
  rows: AttackPathEndpointRow[];
  // Finding-type columns to show a per-type breakdown, in a stable order.
  typeColumns: string[];
  // Rank threshold (top-N) used to flag chokepoints with the flame, matching the graph badges.
  chokepointTopN: number;
  // Focus the graph on that endpoint's own attack path (its injectors, and the findings they produced
  // on it) and open its detail panel — the table is a way IN to an endpoint, so a row click lands on
  // the same focused causal view a chokepoint card or a search pick does.
  onRowFocus: (row: AttackPathEndpointRow) => void;
}

type SortKey = 'label' | 'ip' | 'score' | 'chokepoint' | 'criticality' | `type:${string}`;
type SortDir = 'asc' | 'desc';

// Criticality ordered for sorting (higher = more critical).
const CRITICALITY_ORDER: Record<string, number> = {
  VERY_HIGH: 4,
  HIGH: 3,
  MEDIUM: 2,
  LOW: 1,
  UNKNOWN: 0,
};

const cellValue = (row: AttackPathEndpointRow, key: SortKey): string | number => {
  if (key === 'label') {
    return row.label.toLowerCase();
  }
  if (key === 'ip') {
    return row.ip ?? '';
  }
  if (key === 'score') {
    return row.score;
  }
  if (key === 'chokepoint') {
    return row.chokepointScore;
  }
  if (key === 'criticality') {
    return CRITICALITY_ORDER[row.criticality ?? 'UNKNOWN'] ?? 0;
  }
  return row.findingCounts[key.slice('type:'.length)] ?? 0;
};

// A table alternative to the node-link graph: the most-exposed endpoints (chokepoints) and their
// per-type finding breakdown, sortable (the header's Export menu downloads it as CSV). Reuses the already-loaded endpoint data
// (no extra fetch); clicking a row focuses the graph on that endpoint's own causal path.
const AttackPathTableView = ({ rows, typeColumns, chokepointTopN, onRowFocus }: Props) => {
  const theme = useTheme();
  const { t } = useFormatter();
  const [sortKey, setSortKey] = useState<SortKey>('chokepoint');
  const [sortDir, setSortDir] = useState<SortDir>('desc');
  const chokepointColor = attackPathChokepointColor(theme);

  const sortedRows = useMemo(() => {
    const sorted = [...rows].sort((a, b) => {
      const av = cellValue(a, sortKey);
      const bv = cellValue(b, sortKey);
      if (av < bv) {
        return sortDir === 'asc' ? -1 : 1;
      }
      if (av > bv) {
        return sortDir === 'asc' ? 1 : -1;
      }
      return 0;
    });
    return sorted;
  }, [rows, sortKey, sortDir]);

  // Stable chokepoint rank (by weighted chokepoint score desc), independent of the current display sort,
  // so the "Rank" column/flame always means the exposure rank — matching the graph badges and the card.
  const rankByNodeId = useMemo(() => {
    const m = new Map<string, number>();
    [...rows].sort((a, b) => b.chokepointScore - a.chokepointScore).forEach((r, i) => m.set(r.nodeId, i + 1));
    return m;
  }, [rows]);

  const onSort = (key: SortKey) => {
    if (key === sortKey) {
      setSortDir(d => (d === 'asc' ? 'desc' : 'asc'));
    } else {
      setSortKey(key);
      // Text columns default to ascending, numeric columns to descending (most exposed first).
      setSortDir(key === 'label' || key === 'ip' ? 'asc' : 'desc');
    }
  };

  const headSort = (key: SortKey) => ({
    active: sortKey === key,
    direction: sortKey === key ? sortDir : 'asc' as SortDir,
    onClick: () => onSort(key),
  });

  return (
    <Box sx={{
      flex: 1,
      minWidth: 0,
      overflow: 'auto',
      p: 1.5,
    }}
    >
      <Box sx={{
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'space-between',
        mb: 1,
      }}
      >
        <Typography sx={{
          ...SECTION_LABEL_SX,
          mb: 0,
        }}
        >
          {`${t('Most exposed assets')} (${rows.length})`}
        </Typography>
      </Box>
      {rows.length === 0
        ? (
            <Typography
              variant="body2"
              sx={{ color: 'text.secondary' }}
            >
              {t('No exposed endpoints')}
            </Typography>
          )
        : (
            <Table size="small" stickyHeader>
              <TableHead>
                <TableRow>
                  <TableCell>#</TableCell>
                  <TableCell sortDirection={sortKey === 'label' ? sortDir : false}>
                    <TableSortLabel {...headSort('label')}>{t('Endpoint')}</TableSortLabel>
                  </TableCell>
                  <TableCell sortDirection={sortKey === 'ip' ? sortDir : false}>
                    <TableSortLabel {...headSort('ip')}>{t('IP')}</TableSortLabel>
                  </TableCell>
                  <TableCell sortDirection={sortKey === 'criticality' ? sortDir : false}>
                    <TableSortLabel {...headSort('criticality')}>{t('Criticality')}</TableSortLabel>
                  </TableCell>
                  <TableCell align="right" sortDirection={sortKey === 'score' ? sortDir : false}>
                    <TableSortLabel {...headSort('score')}>{t('Total findings')}</TableSortLabel>
                  </TableCell>
                  <TableCell align="right" sortDirection={sortKey === 'chokepoint' ? sortDir : false}>
                    <TableSortLabel {...headSort('chokepoint')}>{t('Chokepoint score')}</TableSortLabel>
                  </TableCell>
                  {typeColumns.map(tc => (
                    <TableCell key={tc} align="right" sortDirection={sortKey === `type:${tc}` ? sortDir : false}>
                      <TableSortLabel {...headSort(`type:${tc}`)}>{tc}</TableSortLabel>
                    </TableCell>
                  ))}
                </TableRow>
              </TableHead>
              <TableBody>
                {sortedRows.map((r, i) => (
                  <TableRow
                    key={r.nodeId}
                    hover
                    onClick={() => onRowFocus(r)}
                    sx={{ cursor: 'pointer' }}
                  >
                    <TableCell>
                      <Box sx={{
                        display: 'inline-flex',
                        alignItems: 'center',
                        gap: 0.5,
                      }}
                      >
                        {/* Fixed-width flame slot so rank numbers stay column-aligned whether or
                            not the row is flagged as a chokepoint. */}
                        <Box
                          component="span"
                          sx={{
                            width: 15,
                            display: 'inline-flex',
                            alignItems: 'center',
                            justifyContent: 'center',
                            flexShrink: 0,
                          }}
                        >
                          {(rankByNodeId.get(r.nodeId) ?? Infinity) <= chokepointTopN && (
                            <LocalFireDepartment sx={{
                              fontSize: 15,
                              color: chokepointColor,
                            }}
                            />
                          )}
                        </Box>
                        {i + 1}
                      </Box>
                    </TableCell>
                    <TableCell title={r.label}>{r.label}</TableCell>
                    <TableCell>{r.ip ?? '—'}</TableCell>
                    <TableCell>{t(CRITICALITY_DISPLAY[r.criticality ?? 'UNKNOWN'] ?? CRITICALITY_DISPLAY.UNKNOWN)}</TableCell>
                    <TableCell align="right">{r.score}</TableCell>
                    <TableCell align="right">{r.chokepointScore}</TableCell>
                    {typeColumns.map(tc => (
                      <TableCell key={tc} align="right">{r.findingCounts[tc] ?? 0}</TableCell>
                    ))}
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          )}
    </Box>
  );
};

export default AttackPathTableView;
