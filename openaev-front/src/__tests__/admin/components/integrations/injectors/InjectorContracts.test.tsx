import '@testing-library/jest-dom/vitest';

import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { type ComponentType, type ReactNode } from 'react';
import { Provider } from 'react-redux';
import { MemoryRouter, Route, Routes } from 'react-router';
import { applyMiddleware, createStore } from 'redux';
import { thunk } from 'redux-thunk';
import { afterEach, describe, expect, it, vi } from 'vitest';

const { mockSearchInjectorContracts, INJECTOR } = vi.hoisted(() => ({
  mockSearchInjectorContracts: vi.fn(),
  INJECTOR: {
    injector_id: 'injector-id',
    injector_name: 'Manual',
    injector_custom_contracts: true,
  },
}));

vi.mock('../../../../../actions/InjectorContracts.ts', () => ({
  addInjectorContract: vi.fn(),
  searchInjectorContracts: mockSearchInjectorContracts,
}));

vi.mock('../../../../../components/i18n', () => ({
  default: (Wrapped: ComponentType<Record<string, unknown>>) => (props: Record<string, unknown>) => (
    <Wrapped {...props} t={(value: string) => value} tPick={(labels: { en: string }) => labels?.en} />
  ),
  useFormatter: () => ({
    t: (value: string) => value,
    tPick: (labels: { en: string }) => labels?.en,
    nsdt: (value: string) => value,
  }),
}));

vi.mock('../../../../../store', () => ({
  useHelper: (selector: (helper: unknown) => unknown) => selector({
    getInjector: () => INJECTOR,
    getAttackPatternsMap: () => ({}),
    getKillChainPhasesMap: () => ({}),
    getKillChainPhases: () => [],
    getDomains: () => [],
    getTagsMap: () => ({}),
  }),
}));

vi.mock('../../../../../utils/permissions/permissionsContext', () => ({
  Can: ({ children }: { children: ReactNode }) => children,
  useAbility: () => ({ can: () => true }),
}));

vi.mock('../../../../../components/common/Drawer', () => ({
  default: ({
    open,
    children,
  }: {
    open: boolean;
    children: ReactNode;
  }) => (open ? <div>{children}</div> : null),
}));

import InjectorContracts from '../../../../../admin/components/integrations/injectors/InjectorContracts';

const TEMPLATE_LABEL = 'Manual template';
const TEMPLATE = {
  injector_contract_id: 'template-id',
  injector_contract_labels: { en: TEMPLATE_LABEL },
  injector_contract_content: JSON.stringify({
    contract_id: 'template-id',
    label: { en: TEMPLATE_LABEL },
    fields: [],
  }),
  injector_contract_domains: [],
  injector_contract_attack_patterns: [],
};

const renderInjectorContracts = () => render(
  <Provider store={createStore((state = {}) => state, applyMiddleware(thunk))}>
    <ThemeProvider theme={createTheme()}>
      <TooltipProvider>
        <MemoryRouter initialEntries={['/injectors/injector-id']}>
          <Routes>
            <Route path="injectors/:injectorId" element={<InjectorContracts />} />
          </Routes>
        </MemoryRouter>
      </TooltipProvider>
    </ThemeProvider>
  </Provider>,
);

describe('InjectorContracts', () => {
  afterEach(() => {
    cleanup();
    vi.resetAllMocks();
  });

  describe('when the list search matches no contract', () => {
    it('given_templatesOfTheInjector_should_stillOfferThemInTheCreateDrawer', async () => {
      // Arrange
      mockSearchInjectorContracts.mockImplementation((input: { textSearch?: string }) => Promise.resolve({
        data: {
          content: input.textSearch ? [] : [TEMPLATE],
          totalElements: input.textSearch ? 0 : 1,
          totalPages: input.textSearch ? 0 : 1,
        },
      }));
      renderInjectorContracts();
      await screen.findByText(TEMPLATE_LABEL);
      fireEvent.change(screen.getByRole('searchbox', { name: 'Search these results' }), { target: { value: 'no match' } });
      await waitFor(() => expect(screen.queryByText(TEMPLATE_LABEL)).not.toBeInTheDocument());

      // Act
      fireEvent.click(screen.getByTestId('button-create'));

      // Assert
      expect(await screen.findByRole('button', { name: TEMPLATE_LABEL })).toBeInTheDocument();
    });
  });
});
