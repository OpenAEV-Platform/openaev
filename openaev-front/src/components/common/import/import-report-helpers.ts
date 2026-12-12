import { type ImportReport, type ImportReportRow } from '../../../utils/api-types';
import { neutraliseCsvFormula } from '../../../utils/Environment';

export const skippedRowsOf = (report: ImportReport): ImportReportRow[] => report.import_rows.filter(row => row.import_row_status === 'SKIPPED');

// react-csv wraps every cell in quotes but does not escape a quote inside it: double it here, or a
// value like say "hi" would corrupt the line.
const toCsvCell = (value: string): string => neutraliseCsvFormula(value).replaceAll('"', '""');

// The cells of the skipped rows for the CSV file, in the order of `columns`, so the user fixes them
// and imports the result again. A value the user left out is an empty cell, which the import
// reports as missing again.
export const skippedRowsToCells = (rows: ImportReportRow[], columns: string[]): string[][] => rows
  .map(row => columns.map(column => toCsvCell(row.import_row_values[column] ?? '')));
