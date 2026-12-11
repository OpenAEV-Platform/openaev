import { TooltipProvider } from '@filigran/design-system';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { type ReactNode } from 'react';
import { Provider } from 'react-redux';
import { applyMiddleware, createStore } from 'redux';
import { thunk } from 'redux-thunk';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import InjectorContractPopover from '../../../../../../admin/components/integrations/injectors/injector_contracts/InjectorContractPopover';

const { mockUpdateInjectorContract, mockDeleteInjectorContract, mockDirectFetchInjectorContract, DOMAIN, ATTACK_PATTERN } = vi.hoisted(() => ({
  mockUpdateInjectorContract: vi.fn(),
  mockDirectFetchInjectorContract: vi.fn(),
  mockDeleteInjectorContract: vi.fn(),
  DOMAIN: {
    domain_id: 'domain-1',
    domain_name: 'Endpoint',
    domain_color: '#000000',
  },
  ATTACK_PATTERN: {
    attack_pattern_id: 'attack-pattern-1',
    attack_pattern_external_id: 'T0000',
    attack_pattern_name: 'test-attack-pattern',
    attack_pattern_kill_chain_phases: [],
  },
}));

vi.mock('../../../../../../actions/InjectorContracts.ts', () => ({
  updateInjectorContract: mockUpdateInjectorContract,
  deleteInjectorContract: mockDeleteInjectorContract,
  directFetchInjectorContract: mockDirectFetchInjectorContract,
  updateInjectorContractMapping: vi.fn(),
}));

vi.mock('../../../../../../components/Loader', () => ({ default: () => <div data-testid="loader" /> }));

vi.mock('../../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (value: string) => value }) }));

vi.mock('../../../../../../utils/permissions/permissionsContext', () => ({ Can: ({ children }: { children: ReactNode }) => children }));

// The real Drawer is rendered (it clones a single child: a list of children crashes it), only its banner hooks are stubbed.
vi.mock('../../../../../../utils/hooks/useAuth', () => ({ default: () => ({ settings: {} }) }));

vi.mock('../../../../../../public/components/systembanners/useBannerSettings', () => ({ default: () => ({ bannerHeightNumber: 0 }) }));

// The custom form is replaced by a button that submits its initial values unchanged.
vi.mock('../../../../../../admin/components/integrations/injectors/injector_contracts/InjectorContractCustomForm', () => ({
  default: ({ onSubmit, initialValues }: {
    onSubmit: (data: object, fields: object) => unknown;
    initialValues: object;
  }) => (
    <button type="button" aria-label="submit custom form" onClick={() => onSubmit(initialValues, {})} />
  ),
}));

vi.mock('../../../../../../admin/components/integrations/injectors/injector_contracts/InjectorContractForm', () => ({ default: () => <div data-testid="standard-form" /> }));

const buildContract = (custom: boolean, domains: unknown[] = [DOMAIN.domain_id]) => ({
  injector_contract_id: 'contract-1',
  injector_contract_labels: { en: '[test-claude] custom contract' },
  injector_contract_content: JSON.stringify({ fields: [] }),
  injector_contract_attack_patterns: [ATTACK_PATTERN.attack_pattern_id],
  injector_contract_domains: domains,
  injector_contract_tags: [],
  injector_contract_custom: custom,
});

const renderPopover = (
  custom: boolean,
  domains?: unknown[],
  onDelete = vi.fn(),
  attackPatternsMap: object = { [ATTACK_PATTERN.attack_pattern_id]: ATTACK_PATTERN },
) => {
  const store = createStore((state: object = {}) => state, applyMiddleware(thunk));
  render(
    <Provider store={store}>
      <TooltipProvider>
        <InjectorContractPopover
          injectorContract={buildContract(custom, domains)}
          onUpdate={vi.fn()}
          onDelete={onDelete}
          attackPatternsMap={attackPatternsMap}
          killChainPhasesMap={{}}
          domains={[DOMAIN]}
        />
      </TooltipProvider>
    </Provider>,
  );
  fireEvent.click(screen.getByRole('button', { name: 'More actions' }));
};

describe('InjectorContractPopover', () => {
  beforeEach(() => {
    mockUpdateInjectorContract.mockReset();
    mockUpdateInjectorContract.mockReturnValue(() => Promise.resolve({}));
    mockDeleteInjectorContract.mockReset();
    mockDeleteInjectorContract.mockReturnValue(() => Promise.resolve({}));
    mockDirectFetchInjectorContract.mockReset();
    mockDirectFetchInjectorContract.mockResolvedValue({ data: { injector_contract_execution_threshold_minutes: null } });
  });

  afterEach(() => {
    cleanup();
    vi.restoreAllMocks();
  });

  describe('Delete action', () => {
    it('given_custom_contract_should_delete_it_and_notify_the_list', async () => {
      // Arrange
      const onDelete = vi.fn();
      renderPopover(true, undefined, onDelete);

      // Act
      fireEvent.click(screen.getByRole('menuitem', { name: 'Delete' }));
      fireEvent.click(screen.getByRole('button', { name: 'Delete' }));

      // Assert
      expect(mockDeleteInjectorContract).toHaveBeenCalledWith('contract-1');
      await waitFor(() => expect(onDelete).toHaveBeenCalledWith('contract-1'));
    });

    it('given_delete_failure_should_not_notify_the_list', async () => {
      // Arrange
      const onDelete = vi.fn();
      mockDeleteInjectorContract.mockReturnValue(() => Promise.reject(new Error('contract still used')));
      renderPopover(true, undefined, onDelete);

      // Act
      fireEvent.click(screen.getByRole('menuitem', { name: 'Delete' }));
      fireEvent.click(screen.getByRole('button', { name: 'Delete' }));

      // Assert
      await waitFor(() => expect(mockDeleteInjectorContract).toHaveBeenCalledWith('contract-1'));
      await new Promise(resolve => setTimeout(resolve, 0));
      expect(onDelete).not.toHaveBeenCalled();
    });

    it('given_builtin_contract_should_disable_delete', () => {
      // Arrange + Act
      renderPopover(false);

      // Assert
      expect(screen.getByRole('menuitem', { name: 'Delete' }).getAttribute('aria-disabled')).toBe('true');
    });
  });

  describe('Update action', () => {
    it('given_builtin_contract_should_open_standard_form', () => {
      // Arrange
      renderPopover(false);

      // Act
      fireEvent.click(screen.getByRole('menuitem', { name: 'Update' }));

      // Assert
      expect(screen.getByText('Update the injector contract')).toBeTruthy();
      expect(screen.getByTestId('standard-form')).toBeTruthy();
      expect(screen.queryByRole('button', { name: 'submit custom form' })).toBeNull();
    });

    it.each([
      ['domain ids returned by the contracts search', [DOMAIN.domain_id]],
      ['domain objects returned by an updated contract', [DOMAIN]],
    ])('given_custom_contract_with_%s_should_open_custom_form_and_keep_attack_patterns_and_domains', async (_, domains) => {
      // Arrange
      renderPopover(true, domains);

      // Act
      fireEvent.click(screen.getByRole('menuitem', { name: 'Update' }));
      fireEvent.click(await screen.findByRole('button', { name: 'submit custom form' }));

      // Assert
      await waitFor(() => expect(mockUpdateInjectorContract).toHaveBeenCalledWith('contract-1', expect.objectContaining({
        contract_labels: { en: '[test-claude] custom contract' },
        contract_attack_patterns_ids: [ATTACK_PATTERN.attack_pattern_id],
        contract_domains: [DOMAIN],
      })));
    });

    it('given_custom_contract_and_attack_patterns_not_loaded_yet_should_keep_its_attack_patterns', async () => {
      // Arrange
      renderPopover(true, undefined, vi.fn(), {});

      // Act
      fireEvent.click(screen.getByRole('menuitem', { name: 'Update' }));
      fireEvent.click(await screen.findByRole('button', { name: 'submit custom form' }));

      // Assert
      await waitFor(() => expect(mockUpdateInjectorContract).toHaveBeenCalledWith('contract-1', expect.objectContaining({ contract_attack_patterns_ids: [ATTACK_PATTERN.attack_pattern_id] })));
    });

    it('given_custom_contract_stored_with_60_should_load_it_and_submit_60_unchanged', async () => {
      // Arrange: the contracts search row carries no execution threshold, the contract by id does
      mockDirectFetchInjectorContract.mockResolvedValue({ data: { injector_contract_execution_threshold_minutes: 60 } });
      renderPopover(true);

      // Act
      fireEvent.click(screen.getByRole('menuitem', { name: 'Update' }));
      expect(screen.getByTestId('loader')).toBeTruthy();
      fireEvent.click(await screen.findByRole('button', { name: 'submit custom form' }));

      // Assert: the stored default is kept, never wiped to null
      expect(mockDirectFetchInjectorContract).toHaveBeenCalledWith('contract-1');
      await waitFor(() => expect(mockUpdateInjectorContract).toHaveBeenCalledWith('contract-1', expect.objectContaining({ contract_execution_threshold_minutes: 60 })));
    });

    it('given_custom_contract_with_no_default_should_submit_null', async () => {
      // Arrange: beforeEach stores no default
      renderPopover(true);

      // Act
      fireEvent.click(screen.getByRole('menuitem', { name: 'Update' }));
      fireEvent.click(await screen.findByRole('button', { name: 'submit custom form' }));

      // Assert
      await waitFor(() => expect(mockUpdateInjectorContract).toHaveBeenCalledWith('contract-1', expect.objectContaining({ contract_execution_threshold_minutes: null })));
    });

    it('given_contract_load_failure_should_not_open_the_custom_form', async () => {
      // Arrange: a form opened without the stored value would save it back as empty
      mockDirectFetchInjectorContract.mockRejectedValue(new Error('not found'));
      renderPopover(true);

      // Act
      fireEvent.click(screen.getByRole('menuitem', { name: 'Update' }));

      // Assert
      await waitFor(() => expect(screen.queryByText('Update the injector contract')).toBeNull());
      expect(mockUpdateInjectorContract).not.toHaveBeenCalled();
    });
  });
});
