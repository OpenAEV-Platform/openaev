import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';

import InjectExpectationCard from '../../../../../../admin/components/atomic_testings/atomic_testing/target_result/InjectExpectationCard';
import type { InjectExpectationsStore } from '../../../../../../admin/components/common/injects/expectations/Expectation';
import type { InjectResultOverviewOutput, InjectTarget } from '../../../../../../utils/api-types';

vi.mock('../../../../../../components/i18n', () => ({
  useFormatter: () => ({
    t: (s: string) => s,
    nsdt: (s: string) => s,
  }),
}));
vi.mock('../../../../../../utils/permissions/permissionsContext', () => ({ useAbility: () => ({ can: () => false }) }));
vi.mock('../../../../../../components/common/ButtonPopover', () => ({ default: () => null }));
vi.mock('../../../../../../components/ItemSecurityPlatformType', () => ({ default: () => null }));
vi.mock('../../../../../../admin/components/common/injects/InjectIcon', () => ({ default: () => null }));
vi.mock('../../../../../../admin/components/atomic_testings/atomic_testing/ExpirationChip', () => ({ default: () => null }));
vi.mock('../../../../../../admin/components/atomic_testings/atomic_testing/target_result/useExpectationSourceLogo', () => ({
  default: () => ({
    resolveSecurityPlatformId: () => undefined,
    resolveLogoSrc: () => undefined,
    onLogoError: () => {},
  }),
}));
vi.mock('../../../../../../admin/components/atomic_testings/atomic_testing/target_result/TargetResultAlertNumber', () => ({ default: () => <span data-testid="alert-number" /> }));

const target = {
  target_id: 'asset-1',
  target_type: 'ASSETS',
} as InjectTarget;

const expectation = (overrides: Partial<InjectExpectationsStore>) => ({
  inject_expectation_id: 'expectation-1',
  inject_expectation_type: 'LOGGING',
  inject_expectation_score: 100,
  inject_expectation_results: [{
    sourceId: 'collector-1',
    sourceType: 'collector',
    sourceName: 'Splunk ES',
    result: 'Logged',
  }],
  ...overrides,
} as InjectExpectationsStore);

const renderAgentlessCard = (injectExpectation: InjectExpectationsStore) => render(
  <MemoryRouter>
    <ThemeProvider theme={createTheme()}>
      <TooltipProvider>
        <InjectExpectationCard
          inject={{ inject_id: 'inject-1' } as InjectResultOverviewOutput}
          injectExpectation={injectExpectation}
          isAgentless
          target={target}
        />
      </TooltipProvider>
    </ThemeProvider>
  </MemoryRouter>,
);

describe('InjectExpectationCard', () => {
  afterEach(cleanup);

  it('given an asset expectation of an injector run, should show its log events count', () => {
    // Arrange
    const injectExpectation = expectation({ inject_expectation_asset: 'asset-1' });

    // Act
    renderAgentlessCard(injectExpectation);

    // Assert
    expect(screen.queryByTestId('alert-number')).not.toBeNull();
  });

  it('given an asset group expectation, should not show a log events count', () => {
    // Arrange
    const injectExpectation = expectation({ inject_expectation_asset_group: 'group-1' });

    // Act
    renderAgentlessCard(injectExpectation);

    // Assert
    expect(screen.queryByTestId('alert-number')).toBeNull();
  });

  const prevention = (result: string, metadata: Record<string, string>) => expectation({
    inject_expectation_type: 'PREVENTION',
    inject_expectation_asset: 'asset-1',
    inject_expectation_results: [{
      inject_expectation_id: 'result-1',
      sourceId: 'collector-1',
      sourceType: 'collector',
      sourceName: 'EDR',
      result,
      metadata,
    }],
  });

  it('given a block reported on a payload that completed, should say why it is not prevented', () => {
    // Act
    renderAgentlessCard(prevention('Not Prevented', { not_prevented_reason: 'payload_completed' }));

    // Assert
    expect(screen.queryByRole('img', { name: 'A block was reported, but the payload ran to completion.' })).not.toBeNull();
  });

  it('given a payload that was never blocked, should show no reason', () => {
    // Act
    renderAgentlessCard(prevention('Not Prevented', {}));

    // Assert
    expect(screen.queryByRole('img', { name: 'A block was reported, but the payload ran to completion.' })).toBeNull();
  });
});
