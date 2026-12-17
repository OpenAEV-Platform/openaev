/* eslint-disable react-refresh/only-export-components -- shared test helpers, never hot-reloaded */
import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { render } from '@testing-library/react';
import { type ReactElement, useEffect } from 'react';
import { IntlProvider } from 'react-intl';
import { MemoryRouter } from 'react-router';
import { vi } from 'vitest';

import { type Page } from '../../../../components/common/queryable/Page';
import { type QueryableHelpers } from '../../../../components/common/queryable/QueryableHelpers';
import { type FindingSimple, type SearchPaginationInput } from '../../../../utils/api-types';
import { defineAbility } from '../../../../utils/permissions/ability';
import { AbilityProvider } from '../../../../utils/permissions/permissionsContext';

// Real i18n (the keys are the English texts), router, theme, tooltip provider and permissions, as in the app.
// The caller holds no capability unless the test names some.
export const renderInApp = (ui: ReactElement, capabilities: string[] = []) => render(
  <MemoryRouter>
    <AbilityProvider value={defineAbility(capabilities, {}, false)}>
      <ThemeProvider theme={createTheme()}>
        <TooltipProvider>
          <IntlProvider locale="en" defaultLocale="en" onError={() => {}}>{ui}</IntlProvider>
        </TooltipProvider>
      </ThemeProvider>
    </AbilityProvider>
  </MemoryRouter>,
);

export const aFinding = (overrides: Partial<FindingSimple> = {}): FindingSimple => ({
  finding_first_seen: '2026-01-01T10:00:00Z',
  finding_id: 'finding-1',
  finding_last_seen: '2026-02-01T10:00:00Z',
  finding_type: 'ipv4',
  finding_value: '10.0.0.1',
  ...overrides,
});

export const aPage = (content: FindingSimple[], totalElements = content.length) => ({
  data: {
    content,
    totalElements,
  } as Page<FindingSimple>,
});

export const aQueryableHelpers = (): QueryableHelpers => {
  // Keeps the total the pagination reports, as the real helpers do.
  let totalElements = 0;
  return {
    textSearchHelpers: { handleTextSearch: vi.fn() },
    paginationHelpers: {
      handleChangePage: vi.fn(),
      handleChangeTotalElements: vi.fn((total: number) => {
        totalElements = total;
      }),
      getTotalElements: vi.fn(() => totalElements),
    },
    filterHelpers: {
      handleAddFilterWithEmptyValue: vi.fn(),
      handleRemoveFilterById: vi.fn(),
      handleRemoveFilterByKey: vi.fn(),
      handleUpdateValuesById: vi.fn(),
    },
    sortHelpers: {
      handleSort: vi.fn(),
      handleDirectedSort: vi.fn(),
      getSortBy: () => 'finding_last_seen',
      getSortAsc: () => false,
    },
  } as unknown as QueryableHelpers;
};

interface PaginationStubProps {
  fetch: (input: SearchPaginationInput) => Promise<{ data: Page<FindingSimple> }>;
  setContent: (content: FindingSimple[]) => void;
  queryableHelpers: QueryableHelpers;
  topBarButtons?: ReactElement | null;
  filtersEndSlot?: ReactElement | null;
}

// Stands for PaginationComponentV2 (filters, schemas, pager): loads the page once and reports its total, like the
// real one, and shows the buttons given to its top bar and the end of its filters bar.
export const PaginationStub = ({ fetch, setContent, queryableHelpers, topBarButtons, filtersEndSlot }: PaginationStubProps) => {
  useEffect(() => {
    fetch({} as SearchPaginationInput)
      .then((res) => {
        queryableHelpers.paginationHelpers.handleChangeTotalElements(res.data.totalElements);
        setContent(res.data.content);
      })
      .catch(() => {});
  }, []);
  return (
    <>
      {topBarButtons}
      {filtersEndSlot}
    </>
  );
};
