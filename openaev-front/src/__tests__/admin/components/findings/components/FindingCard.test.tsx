import '@testing-library/jest-dom/vitest';

import { cleanup, screen } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';

import FindingCard from '../../../../../admin/components/findings/components/FindingCard';
import { aFinding, renderInApp } from '../findingTestUtils';

describe('FindingCard', () => {
  afterEach(cleanup);

  it('should link to the finding and show its type, value and last seen date', () => {
    // Arrange + Act
    const { container } = renderInApp(<FindingCard finding={aFinding()} />);

    // Assert
    expect(container.querySelector('a[href="/admin/findings/finding-1"]')).not.toBeNull();
    expect(screen.getByText('IPv4')).toBeInTheDocument();
    expect(screen.getByText('10.0.0.1')).toBeInTheDocument();
    expect(screen.getByText('Last seen:')).toBeInTheDocument();
    expect(screen.getByText(/2026/)).toBeInTheDocument();
  });

  it.each([
    ['its asset', {
      asset_id: 'asset-1',
      asset_name: 'Host A',
    }, 'Host A'],
    ['a dash when it is on no asset', undefined, '-'],
  ])('should show %s', (_, asset, expected) => {
    // Arrange + Act
    renderInApp(<FindingCard finding={aFinding({ finding_asset: asset })} />);

    // Assert
    expect(screen.getByText('Asset:')).toBeInTheDocument();
    expect(screen.getByText(expected)).toBeInTheDocument();
  });

  const aCveFinding = (score?: number) => aFinding({
    finding_type: 'cve',
    finding_value: 'CVE-2024-3094',
    finding_cvss_score: score,
    finding_asset: {
      asset_id: 'asset-1',
      asset_name: 'Host A',
    },
  });

  it.each([
    [9.8, '9.8 Critical'],
    [0, '0.0 None'],
  ])('should show, on a CVE, its score %s and severity', (score, expected) => {
    // Arrange + Act
    renderInApp(<FindingCard finding={aCveFinding(score)} />);

    // Assert
    expect(screen.getByText(expected)).toBeInTheDocument();
  });

  it('should show no score, not even a dash, on a CVE without a known score', () => {
    // Arrange + Act
    renderInApp(<FindingCard finding={aCveFinding()} />);

    // Assert: the asset is set, so a dash could only come from the score
    expect(screen.getByText('Host A')).toBeInTheDocument();
    expect(screen.queryByText('-')).not.toBeInTheDocument();
  });

  it('should not show a CVSS score on a finding that is not a CVE', () => {
    // Arrange + Act
    renderInApp(<FindingCard finding={aFinding({ finding_cvss_score: 9.8 })} />);

    // Assert
    expect(screen.queryByText('9.8 Critical')).not.toBeInTheDocument();
  });

  it('should fall back to the raw type of a finding whose type has no label', () => {
    // Arrange + Act
    renderInApp(<FindingCard finding={aFinding({ finding_type: 'brand_new' as never })} />);

    // Assert
    expect(screen.getByText('brand_new')).toBeInTheDocument();
  });
});
