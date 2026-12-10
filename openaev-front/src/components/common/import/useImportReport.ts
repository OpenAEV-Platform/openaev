import { useState } from 'react';

import { type ImportReportRow } from '../../../utils/api-types';
import { ImportFileError, type ImportReason, type ImportRowReason } from './import-report-types';

// The upload state of a file import shown in ImportReportDialog: each import keeps only its call,
// its reasons and what it does with the result. `onResult` gets the report, or null when the call
// returns none.
const useImportReport = <R>(
  importFile: (formData: FormData, file: File) => Promise<R | null>,
  reasons: Record<ImportRowReason, ImportReason>,
  onResult?: (result: R | null) => void,
) => {
  const [loading, setLoading] = useState(false);
  const [open, setOpen] = useState(false);
  const [result, setResult] = useState<R | null>(null);
  const [fileError, setFileError] = useState<string | null>(null);

  const reasonEntries = Object.entries(reasons) as [ImportRowReason, ImportReason][];
  const reasonLabels = Object.fromEntries(reasonEntries.map(([reason, { label }]) => [reason, label]));
  const reasonSeverities = Object.fromEntries(reasonEntries.flatMap(([reason, { severity }]) => severity ? [[reason, severity]] : []));
  const rowMessage = (row: ImportReportRow) => (row.import_row_reason ? reasons[row.import_row_reason]?.message(row.import_row_params) ?? null : null);

  const handleUpload = (formData: FormData, file: File) => {
    setLoading(true);
    setResult(null);
    setFileError(null);
    return importFile(formData, file)
      .then((report) => {
        setResult(report);
        setOpen(report !== null);
        onResult?.(report);
      })
      .catch((error: unknown) => {
        // A file-level failure imports nothing: show it in the report dialog. Any other failure was
        // already notified by the API layer.
        if (error instanceof ImportFileError) {
          setFileError(error.message);
          setOpen(true);
        }
      })
      .finally(() => setLoading(false));
  };

  return {
    loading,
    result,
    handleUpload,
    close: () => setOpen(false),
    dialogProps: {
      open,
      fileError,
      reasonLabels,
      reasonSeverities,
      rowMessage,
    },
  };
};

export default useImportReport;
