import '@testing-library/jest-dom/vitest';

import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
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
    handleClose,
  }: {
    open: boolean;
    children: ReactNode;
    handleClose: () => void;
  }) => (open
    ? (
        <div>
          <button type="button" aria-label="close drawer" onClick={handleClose} />
          {children}
        </div>
      )
    : null),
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

const template = (id: string, label: string) => ({
  injector_contract_id: id,
  injector_contract_labels: { en: label },
  injector_contract_content: JSON.stringify({
    contract_id: id,
    label: { en: label },
    fields: [],
  }),
});

const templatesPage = (content: unknown[], totalPages: number) => ({
  data: {
    content,
    totalPages,
  },
});

const deferred = () => {
  let resolve: (value: unknown) => void = () => {};
  let reject: (reason: unknown) => void = () => {};
  const promise = new Promise((resolvePromise, rejectPromise) => {
    resolve = resolvePromise;
    reject = rejectPromise;
  });
  return {
    promise,
    resolve,
    reject,
  };
};

const openDrawer = () => fireEvent.click(screen.getByTestId('button-create'));
const closeDrawer = () => fireEvent.click(screen.getByRole('button', { name: 'close drawer' }));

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
    vi.resetAllMocks();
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

  describe('when the templates are loaded', () => {
    it('given_templatesOnTwoPages_should_offerTheTemplatesOfEveryPageOfTheInjector', async () => {
      // Arrange
      mockSearchInjectorContracts.mockImplementation((input: { page: number }) => Promise.resolve(input.page === 0
        ? templatesPage([template('template-1', 'First page template')], 2)
        : templatesPage([template('template-2', 'Second page template')], 2)));
      renderCreateInjectorContract();

      // Act
      openDrawer();
      fireEvent.click(await screen.findByRole('button', { name: 'Second page template' }));

      // Assert
      expect(screen.getByLabelText('Name')).toBeInTheDocument();
      const requests = mockSearchInjectorContracts.mock.calls.map(([input]) => input);
      expect(requests.map(input => input.page)).toEqual([0, 1]);
      requests.forEach(input => expect(input.filterGroup.filters).toEqual([
        expect.objectContaining({
          key: 'injector_contract_injectors',
          operator: 'contains',
          values: ['injector-id'],
        }),
      ]));
    });

    it('given_aResponseAfterTheDrawerClosed_should_notOfferItsTemplatesOnReopening', async () => {
      // Arrange
      const former = deferred();
      mockSearchInjectorContracts
        .mockImplementationOnce(() => former.promise)
        .mockImplementationOnce(() => new Promise(() => {}));
      renderCreateInjectorContract();
      openDrawer();
      closeDrawer();
      openDrawer();

      // Act
      await act(async () => former.resolve(templatesPage([template('template-1', 'Former template')], 1)));

      // Assert
      expect(screen.queryByRole('button', { name: 'Former template' })).not.toBeInTheDocument();
    });

    it('given_aRefusalAfterTheDrawerReopened_should_notShowItInTheNewDrawer', async () => {
      // Arrange
      const former = deferred();
      mockSearchInjectorContracts
        .mockImplementationOnce(() => former.promise)
        .mockImplementationOnce(() => Promise.resolve(templatesPage([template('template-1', 'Current template')], 1)));
      renderCreateInjectorContract();
      openDrawer();
      closeDrawer();
      openDrawer();
      await screen.findByRole('button', { name: 'Current template' });

      // Act
      await act(async () => former.reject(new Error('refused')));

      // Assert
      expect(screen.getByRole('button', { name: 'Current template' })).toBeInTheDocument();
      expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    });

    it('given_aRefusedLaterPage_should_showTheErrorInTheOpenDrawer', async () => {
      // Arrange
      mockSearchInjectorContracts.mockImplementation((input: { page: number }) => (input.page === 0
        ? Promise.resolve(templatesPage([template('template-1', 'First page template')], 2))
        : Promise.reject(new Error('refused'))));
      renderCreateInjectorContract();

      // Act
      openDrawer();

      // Assert
      expect(await screen.findByRole('alert')).toBeInTheDocument();
      expect(screen.getByText('Select the template')).toBeInTheDocument();
      expect(screen.queryByRole('button', { name: 'First page template' })).not.toBeInTheDocument();
    });

    it('given_aFailedOpening_should_offerTheTemplatesOnReopening', async () => {
      // Arrange
      mockSearchInjectorContracts
        .mockImplementationOnce(() => Promise.reject(new Error('refused')))
        .mockImplementationOnce(() => Promise.resolve(templatesPage([template('template-1', 'Current template')], 1)));
      renderCreateInjectorContract();
      openDrawer();
      await screen.findByRole('alert');
      closeDrawer();

      // Act
      openDrawer();

      // Assert
      expect(await screen.findByRole('button', { name: 'Current template' })).toBeInTheDocument();
      expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    });

    it('given_aRefusalAfterUnmount_should_leaveNoUnhandledRejection', async () => {
      // Arrange
      const pending = deferred();
      mockSearchInjectorContracts.mockImplementationOnce(() => pending.promise);
      const onUnhandledRejection = vi.fn();
      process.on('unhandledRejection', onUnhandledRejection);
      const { unmount } = renderCreateInjectorContract();
      openDrawer();
      unmount();

      // Act
      await act(async () => pending.reject(new Error('refused')));
      await new Promise(resolve => setTimeout(resolve, 0));
      process.off('unhandledRejection', onUnhandledRejection);

      // Assert
      expect(onUnhandledRejection).not.toHaveBeenCalled();
    });
  });
});
