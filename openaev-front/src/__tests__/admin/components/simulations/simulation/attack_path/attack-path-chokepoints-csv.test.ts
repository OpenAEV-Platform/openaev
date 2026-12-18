import { afterEach, describe, expect, it, vi } from 'vitest';

import { exportChokepointsCsv } from '../../../../../../admin/components/simulations/simulation/attack_path/attack-path-chokepoints-csv';
import { type AttackPathEndpointRow } from '../../../../../../admin/components/simulations/simulation/attack_path/AttackPathTableView';

const mocks = vi.hoisted(() => ({ download: vi.fn() }));

vi.mock('../../../../../../utils/utils', () => ({ download: mocks.download }));

const endpointRow = (label: string): AttackPathEndpointRow => ({
  nodeId: 'node-1',
  ref: 'endpoint-1',
  label,
  score: 2,
  chokepointScore: 4,
  findingCounts: {},
});

const exportedRow = (label: string): string => {
  exportChokepointsCsv([endpointRow(label)], [], (s: string) => s);
  return (mocks.download.mock.calls[0][0] as string).split('\n')[1];
};

describe('exportChokepointsCsv', () => {
  afterEach(() => {
    mocks.download.mockReset();
  });

  describe.each(['=1+1', '+1', '-1', '@A1', '\tx', '\rx'])('when the endpoint label is %j', (label) => {
    it('writes the label after a quote and the numbers as they are', () => {
      // Arrange & Act
      const row = exportedRow(label);

      // Assert
      expect(row).toBe(`"1","'${label}","","Unknown","2","4"`);
    });
  });

  it('writes a label that starts with a letter as it is', () => {
    // Arrange & Act
    const row = exportedRow('web-01');

    // Assert
    expect(row).toBe('"1","web-01","","Unknown","2","4"');
  });
});
