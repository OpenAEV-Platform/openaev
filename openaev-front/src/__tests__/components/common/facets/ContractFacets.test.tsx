import { render } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';

import ContractOutputElementType, { CONTRACT_OUTPUT_ELEMENT_TYPE_KEYS } from '../../../../admin/components/findings/ContractOutputElementType';
import { buildFindingTypeRows } from '../../../../components/common/facets/ContractFacets';

// -- HELPERS --

const t = (key: string) => key;

const typeRows = (overrides: Partial<Parameters<typeof buildFindingTypeRows>[0]> = {}) => buildFindingTypeRows({
  t,
  statusValues: [],
  statusCounts: undefined,
  toggle: vi.fn(),
  ...overrides,
});

// -- TESTS --

describe('buildFindingTypeRows', () => {
  it('should list every finding type but the technical ones, sorted by label', () => {
    // Act
    const rows = typeRows();

    // Assert
    expect(rows).toHaveLength(CONTRACT_OUTPUT_ELEMENT_TYPE_KEYS.length - 2);
    expect(rows.map(row => row.value)).not.toContain('action_output');
    expect(rows.map(row => row.value)).not.toContain('expectation_signature');
    const labels = rows.map(row => row.label);
    expect(labels).toEqual([...labels].sort((a, b) => a.localeCompare(b)));
    expect(rows.find(row => row.value === 'ipv4')?.label).toBe(ContractOutputElementType.ipv4);
  });

  it('should check the selected types and toggle the value of the clicked row', () => {
    // Arrange
    const toggle = vi.fn();
    const rows = typeRows({
      statusValues: ['ipv4'],
      toggle,
    });

    // Act
    rows.find(row => row.value === 'cve')?.onToggle();

    // Assert
    expect(rows.filter(row => row.checked).map(row => row.value)).toEqual(['ipv4']);
    expect(toggle).toHaveBeenCalledWith('cve');
  });

  it('should only carry a count when counts are given, defaulting to 0', () => {
    // Act
    const withoutCounts = typeRows();
    const withCounts = typeRows({ statusCounts: { ipv4: 3 } });

    // Assert
    expect(withoutCounts.every(row => row.count === undefined)).toBe(true);
    expect(withCounts.find(row => row.value === 'ipv4')?.count).toBe(3);
    expect(withCounts.find(row => row.value === 'cve')?.count).toBe(0);
  });

  it('should sort the rows by count, most found first, then by label', () => {
    // Act
    const rows = typeRows({
      statusCounts: {
        ipv4: 2,
        cve: 5,
        port: 2,
      },
    });

    // Assert
    expect(rows.slice(0, 3).map(row => row.value)).toEqual(['cve', 'ipv4', 'port']);
    expect(rows.slice(3).every(row => row.count === 0)).toBe(true);
    const zeroLabels = rows.slice(3).map(row => row.label);
    expect(zeroLabels).toEqual([...zeroLabels].sort((a, b) => a.localeCompare(b)));
  });

  it('should give each row the icon of its finding type', () => {
    // Arrange
    const row = typeRows().find(r => r.value === 'ipv4');

    // Act
    const { container } = render(<>{row?.icon?.()}</>);

    // Assert
    expect(container.querySelector('svg')).not.toBeNull();
  });
});
