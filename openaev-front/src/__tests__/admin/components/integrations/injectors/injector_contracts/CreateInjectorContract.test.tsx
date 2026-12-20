import '@testing-library/jest-dom/vitest';

import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { type ComponentType, type ReactNode } from 'react';
import { Provider } from 'react-redux';
import { applyMiddleware, createStore } from 'redux';
import { thunk } from 'redux-thunk';
import { afterEach, describe, expect, it, vi } from 'vitest';

const { mockAddInjectorContract, mockSearchInjectorContracts, DOMAIN } = vi.hoisted(() => ({
  mockAddInjectorContract: vi.fn(),
  mockSearchInjectorContracts: vi.fn(),
  DOMAIN: {
    domain_id: 'domain-id',
    domain_name: 'Endpoint',
    domain_color: '#ffffff',
  },
}));

vi.mock('../../../../../../actions/InjectorContracts.ts', () => ({
  addInjectorContract: mockAddInjectorContract,
  searchInjectorContracts: mockSearchInjectorContracts,
}));

vi.mock('../../../../../../components/i18n', () => ({
  default: (Wrapped: ComponentType<Record<string, unknown>>) => (props: Record<string, unknown>) => (
    <Wrapped {...props} t={(value: string) => value} tPick={(labels: { en: string }) => labels?.en} />
  ),
  useFormatter: () => ({ t: (value: string) => value }),
}));

vi.mock('../../../../../../store', () => ({ useHelper: (selector: (helper: unknown) => unknown) => selector({ getDomains: () => [DOMAIN] }) }));

vi.mock('../../../../../../components/common/Drawer', () => ({
  default: ({
    open,
    children,
  }: {
    open: boolean;
    children: ReactNode;
  }) => (open ? <div>{children}</div> : null),
}));
vi.mock('../../../../../../components/OldAttackPatternField', () => ({ default: () => <div /> }));

// Picks the one domain the form requires.
vi.mock('../../../../../../components/DomainsAutocompleteField.tsx', () => ({
  default: ({ input }: { input: { onChange: (value: unknown) => void } }) => (
    <button type="button" aria-label="pick domain" onClick={() => input.onChange([DOMAIN])} />
  ),
}));

import CreateInjectorContract from '../../../../../../admin/components/integrations/injectors/injector_contracts/CreateInjectorContract';

const TEMPLATE_ID = 'd02e9132-b9d0-4daa-b3b1-4b9871f8472c';

const TEMPLATE = {
  injector_contract_id: TEMPLATE_ID,
  injector_contract_labels: { en: 'Manual' },
  injector_contract_content: JSON.stringify({
    contract_id: TEMPLATE_ID,
    label: { en: 'Manual' },
    fields: [],
  }),
};

const renderCreateInjectorContract = () => {
  const store = createStore((state = {}) => state, applyMiddleware(thunk));
  return render(
    <Provider store={store}>
      <ThemeProvider theme={createTheme()}>
        <TooltipProvider>
          <CreateInjectorContract
            injector={{
              injector_id: 'injector-id',
              injector_name: 'Manual',
            }}
          />
        </TooltipProvider>
      </ThemeProvider>
    </Provider>,
  );
};

describe('CreateInjectorContract', () => {
  afterEach(() => {
    cleanup();
    vi.clearAllMocks();
  });

  describe('when a contract is created from a template', () => {
    it('given_aTemplateContract_should_storeTheNewContractIdInTheCopiedContent', async () => {
      // Arrange
      mockAddInjectorContract.mockReturnValue(() => Promise.resolve({ result: 'new-contract-id' }));
      mockSearchInjectorContracts.mockResolvedValue({
        data: {
          content: [TEMPLATE],
          totalPages: 1,
        },
      });
      const { container } = renderCreateInjectorContract();

      // Act
      fireEvent.click(screen.getByTestId('button-create'));
      fireEvent.click(await screen.findByRole('button', { name: 'Manual' }));
      fireEvent.change(screen.getByLabelText('Name'), { target: { value: '[test] custom' } });
      fireEvent.click(screen.getByRole('button', { name: 'pick domain' }));
      const form = container.querySelector<HTMLFormElement>('#injectorContractCustomForm')!;
      fireEvent.click(within(form).getByRole('button', { name: 'Create' }));

      // Assert
      await waitFor(() => expect(mockAddInjectorContract).toHaveBeenCalledTimes(1));
      const input = mockAddInjectorContract.mock.calls[0][0];
      expect(input.contract_id).toMatch(/^manual--/);
      expect(JSON.parse(input.contract_content).contract_id).toBe(input.contract_id);
    });
  });
});
