import { TooltipProvider } from '@filigran/design-system';
import { cleanup, render, screen } from '@testing-library/react';
import { type ReactNode } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import ActionScopeChips from '../../../../../../admin/components/chaining/logic/drawer/ActionScopeChips';
import type { ScopeCsvRule } from '../../../../../../admin/components/chaining/scope-rules-csv';

// Identity translator so assertions read the English source strings.
vi.mock('../../../../../../components/i18n', () => ({
  useFormatter: () => ({
    t: (s: string) => s,
    tPick: (s: string) => s,
  }),
}));

// The app mounts the library TooltipProvider once in index.tsx.
const wrapper = ({ children }: { children: ReactNode }) => <TooltipProvider>{children}</TooltipProvider>;

describe('ActionScopeChips manual targets', () => {
  afterEach(cleanup);

  const manualTargets: ScopeCsvRule[] = [{
    type: 'DOMAIN',
    value: 'filigran.io',
  }];

  it('given_anExternalInjector_should_showTheDomainRule', () => {
    // Act
    render(<ActionScopeChips isPayload={false} assets={[]} manualTargets={manualTargets} />, { wrapper });

    // Assert
    expect(screen.getByText('filigran.io')).toBeTruthy();
    expect(screen.queryByText('No targets configured.')).toBeNull();
  });

  it('given_aPayloadAction_should_notShowTheDomainRule', () => {
    // Act
    render(<ActionScopeChips isPayload assets={[]} manualTargets={manualTargets} />, { wrapper });

    // Assert
    expect(screen.queryByText('filigran.io')).toBeNull();
    expect(screen.getByText('No assets in the allow list.')).toBeTruthy();
  });
});
