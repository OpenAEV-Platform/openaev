import '@testing-library/jest-dom/vitest';

import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { IntlProvider } from 'react-intl';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import Findings from '../../../../admin/components/findings/Findings';
import { defineAbility } from '../../../../utils/permissions/ability';
import { AbilityProvider } from '../../../../utils/permissions/permissionsContext';
import { aFinding } from './findingTestUtils';

// The page with its real filters: only the network and what reads the store are replaced.
const { mockSearch } = vi.hoisted(() => ({ mockSearch: vi.fn() }));

vi.mock('../../../../actions/findings/finding-actions', () => ({
  bulkDeleteFindings: vi.fn(),
  searchFindings: mockSearch,
}));
vi.mock('../../../../components/common/queryable/filter/fetchFilterableProperties', () => ({
  default: (_prefix: string, names: string[]) => Promise.resolve([
    {
      schema_property_name: 'finding_type',
      schema_property_type: 'string',
      schema_property_values: ['cve', 'ipv4'],
    },
    {
      schema_property_name: 'finding_value',
      schema_property_type: 'string',
    },
  ].filter(property => names.includes(property.schema_property_name))),
}));
vi.mock('../../../../admin/components/findings/components/FindingSidebar', () => ({ default: () => null }));
vi.mock('../../../../admin/components/common/filters/useKillChains', () => ({
  default: () => ({
    killChains: [],
    activeKillChain: undefined,
    selectKillChain: () => {},
  }),
}));
vi.mock('../../../../admin/components/common/filters/MitreFilter', () => ({
  default: () => null,
  MITRE_FILTER_KEY: 'injector_contract_attack_patterns',
}));
vi.mock('../../../../utils/utils', async importOriginal => ({
  ...(await importOriginal<Record<string, unknown>>()),
  useIsFeatureEnabled: () => false,
}));

const CVE = 'CVE-2024-3094';

const renderAt = (url: string) => render(
  <MemoryRouter initialEntries={[url]}>
    <AbilityProvider value={defineAbility([], {}, false)}>
      <ThemeProvider theme={createTheme()}>
        <TooltipProvider>
          <IntlProvider locale="en" defaultLocale="en" onError={() => {}}><Findings /></IntlProvider>
        </TooltipProvider>
      </ThemeProvider>
    </AbilityProvider>
  </MemoryRouter>,
);

const lastFilters = () => mockSearch.mock.calls.at(-1)?.[0].filterGroup?.filters ?? [];

describe('Findings opened on a CVE', () => {
  beforeEach(() => {
    localStorage.clear();
    mockSearch.mockReset();
    mockSearch.mockResolvedValue({
      data: {
        content: [aFinding({
          finding_type: 'cve',
          finding_value: CVE,
        })],
        pageable: { pageNumber: 0 },
        totalElements: 1,
        totalPages: 1,
      },
    });
  });
  afterEach(() => cleanup());

  it('given_external_id_should_search_the_cve_findings_of_that_id_only', async () => {
    // Act
    renderAt(`/admin/findings?external_id=${CVE}`);

    // Assert
    await waitFor(() => expect(mockSearch).toHaveBeenCalled());
    expect(mockSearch.mock.calls[0][0].filterGroup).toMatchObject({
      mode: 'and',
      filters: [{
        key: 'finding_type',
        operator: 'eq',
        values: ['cve'],
      }, {
        key: 'finding_value',
        operator: 'eq',
        values: [CVE],
      }],
    });
  });

  it('given_external_id_should_show_the_filter_and_let_the_user_clear_it', async () => {
    // Arrange
    renderAt(`/admin/findings?external_id=${CVE}`);
    const chips = await screen.findByTestId('toolbar-chips-row');
    expect(await within(chips).findByText(CVE)).toBeInTheDocument();

    // Act
    fireEvent.click(screen.getByRole('button', { name: 'Clear filters' }));

    // Assert
    await waitFor(() => expect(lastFilters()).toEqual([]));
    expect(screen.queryByTestId('toolbar-chips-row')).not.toBeInTheDocument();
  });

  it('given_no_external_id_should_search_every_finding', async () => {
    // Act
    renderAt('/admin/findings');

    // Assert
    await waitFor(() => expect(mockSearch).toHaveBeenCalled());
    expect(lastFilters()).toEqual([]);
  });
});
