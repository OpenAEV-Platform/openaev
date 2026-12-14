import { act, renderHook } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';

import { ImportFileError, type ImportReason, type ImportRowReason } from '../../../../components/common/import/import-report-types';
import useImportReport from '../../../../components/common/import/useImportReport';

const reason = (label: string, severity?: ImportReason['severity']): ImportReason => ({
  label,
  severity,
  message: params => `${label} in ${params.column}`,
});

const reasons: Record<ImportRowReason, ImportReason> = {
  MISSING_FIELD: reason('Missing value'),
  VALUE_TOO_LONG: reason('Value too long'),
  INVALID_VALUE: reason('Invalid value'),
  CONFLICT: reason('Conflict', 'medium'),
  INSUFFICIENT_ACCESS: reason('Insufficient access', 'medium'),
};

const file = new File(['name'], 'rows.csv', { type: 'text/csv' });

describe('useImportReport', () => {
  it('opens the dialog with the report and hands it to onResult when the import returns a report', async () => {
    // Arrange
    const onResult = vi.fn();
    const { result } = renderHook(() => useImportReport(() => Promise.resolve({ created: 1 }), reasons, onResult));

    // Act
    await act(() => result.current.handleUpload(new FormData(), file));

    // Assert
    expect(result.current.result).toEqual({ created: 1 });
    expect(result.current.dialogProps.open).toBe(true);
    expect(result.current.loading).toBe(false);
    expect(onResult).toHaveBeenCalledWith({ created: 1 });
  });

  it('keeps the dialog closed and hands null to onResult when the import returns no report', async () => {
    // Arrange
    const onResult = vi.fn();
    const { result } = renderHook(() => useImportReport(() => Promise.resolve(null), reasons, onResult));

    // Act
    await act(() => result.current.handleUpload(new FormData(), file));

    // Assert
    expect(result.current.dialogProps.open).toBe(false);
    expect(onResult).toHaveBeenCalledWith(null);
  });

  it('opens the dialog with the message when the file is refused as a whole', async () => {
    // Arrange
    const onResult = vi.fn();
    const { result } = renderHook(() => useImportReport(() => Promise.reject(new ImportFileError('The file is empty')), reasons, onResult));

    // Act
    await act(() => result.current.handleUpload(new FormData(), file));

    // Assert
    expect(result.current.dialogProps.fileError).toBe('The file is empty');
    expect(result.current.dialogProps.open).toBe(true);
    expect(onResult).not.toHaveBeenCalled();
  });

  it('keeps the dialog closed when the import fails for another reason, already notified', async () => {
    // Arrange
    const { result } = renderHook(() => useImportReport(() => Promise.reject(new Error('Server error')), reasons));

    // Act
    await act(() => result.current.handleUpload(new FormData(), file));

    // Assert
    expect(result.current.dialogProps.open).toBe(false);
    expect(result.current.dialogProps.fileError).toBeNull();
    expect(result.current.loading).toBe(false);
  });

  it('gives the dialog the label and tone of each reason and the sentence of a skipped row', () => {
    // Arrange
    const { result } = renderHook(() => useImportReport(() => Promise.resolve(null), reasons));

    // Act
    const { reasonLabels, reasonSeverities, rowMessage } = result.current.dialogProps;

    // Assert
    expect(reasonLabels.CONFLICT).toBe('Conflict');
    expect(reasonSeverities).toEqual({
      CONFLICT: 'medium',
      INSUFFICIENT_ACCESS: 'medium',
    });
    expect(rowMessage({
      import_row_position: 1,
      import_row_status: 'SKIPPED',
      import_row_reason: 'INVALID_VALUE',
      import_row_params: { column: 'color' },
      import_row_values: {},
    })).toBe('Invalid value in color');
  });

  it('closes the dialog', async () => {
    // Arrange
    const { result } = renderHook(() => useImportReport(() => Promise.resolve({ created: 1 }), reasons));
    await act(() => result.current.handleUpload(new FormData(), file));

    // Act
    act(() => result.current.close());

    // Assert
    expect(result.current.dialogProps.open).toBe(false);
  });
});
