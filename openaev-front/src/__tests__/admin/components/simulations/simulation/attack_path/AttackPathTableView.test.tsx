import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, type MockInstance, vi } from 'vitest';

import AttackPathTableView, { type AttackPathEndpointRow } from '../../../../../../admin/components/simulations/simulation/attack_path/AttackPathTableView';

vi.mock('../../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (s: string) => s }) }));

const endpointRow = (label: string): AttackPathEndpointRow => ({
  nodeId: 'node-1',
  ref: 'endpoint-1',
  label,
  score: 2,
  chokepointScore: 4,
  findingCounts: {},
});

const renderTable = (label: string) => render(
  <ThemeProvider theme={createTheme()}>
    <AttackPathTableView rows={[endpointRow(label)]} typeColumns={[]} chokepointTopN={1} onRowFocus={vi.fn()} />
  </ThemeProvider>,
);

describe('AttackPathTableView CSV export', () => {
  let createObjectURL: MockInstance<typeof URL.createObjectURL>;

  // The file goes to a blob URL that an anchor click downloads: catch the blob, skip the download.
  beforeEach(() => {
    createObjectURL = vi.spyOn(URL, 'createObjectURL').mockReturnValue('blob:attack-path');
    vi.spyOn(URL, 'revokeObjectURL').mockImplementation(() => {});
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {});
  });

  afterEach(() => {
    cleanup();
    vi.restoreAllMocks();
  });

  const exportedRow = async (): Promise<string> => {
    const csv = await (createObjectURL.mock.calls[0][0] as Blob).text();
    return csv.split('\n')[1];
  };

  describe.each(['=1+1', '+1', '-1', '@A1', '\tx', '\rx'])('when the endpoint label is %j', (label) => {
    it('writes the label after a quote and the numbers as they are', async () => {
      // Arrange
      renderTable(label);

      // Act
      fireEvent.click(screen.getByRole('button', { name: 'Export CSV' }));

      // Assert
      expect(createObjectURL).toHaveBeenCalledTimes(1);
      expect(await exportedRow()).toBe(`"1","'${label}","","Unknown","2","4"`);
    });
  });

  it('writes a label that starts with a letter as it is', async () => {
    // Arrange
    renderTable('web-01');

    // Act
    fireEvent.click(screen.getByRole('button', { name: 'Export CSV' }));

    // Assert
    expect(createObjectURL).toHaveBeenCalledTimes(1);
    expect(await exportedRow()).toBe('"1","web-01","","Unknown","2","4"');
  });
});
