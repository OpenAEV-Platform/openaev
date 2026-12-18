import { neutraliseCsvFormula } from '../../../../../utils/Environment';
import { download } from '../../../../../utils/utils';
import { type AttackPathEndpointRow } from './AttackPathTableView';

// Short display label for a criticality value (raw enum otherwise reads poorly in a table).
export const CRITICALITY_DISPLAY: Record<string, string> = {
  VERY_HIGH: 'Very high',
  HIGH: 'High',
  MEDIUM: 'Medium',
  LOW: 'Low',
  UNKNOWN: 'Unknown',
};

// Escape a CSV field: wrap in quotes and double any embedded quotes so commas/newlines are safe.
// A text a spreadsheet reads as a formula gets a quote in front; a number is written as it is.
const csvField = (v: string | number): string => `"${(typeof v === 'number' ? String(v) : neutraliseCsvFormula(v)).replace(/"/g, '""')}"`;

// Downloads the exposed endpoints with their per-type finding breakdown, one row per endpoint, in
// chokepoint rank order (the rank the graph badges and the table show).
export const exportChokepointsCsv = (rows: AttackPathEndpointRow[], typeColumns: string[], t: (key: string) => string) => {
  const header = [t('Rank'), t('Endpoint'), t('IP'), t('Criticality'), t('Total findings'), t('Chokepoint score'), ...typeColumns];
  const body = [...rows]
    .sort((a, b) => b.chokepointScore - a.chokepointScore)
    .map((r, i) => [
      i + 1,
      r.label,
      r.ip ?? '',
      t(CRITICALITY_DISPLAY[r.criticality ?? 'UNKNOWN'] ?? CRITICALITY_DISPLAY.UNKNOWN),
      r.score,
      r.chokepointScore,
      ...typeColumns.map(tc => r.findingCounts[tc] ?? 0),
    ]);
  const csv = [header, ...body].map(line => line.map(csvField).join(',')).join('\n');
  download(csv, 'attack-path-chokepoints.csv', 'text/csv;charset=utf-8;');
};
