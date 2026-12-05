import '@testing-library/jest-dom/vitest';

import { TooltipProvider } from '@filigran/design-system';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import AtomicTestingHeaderActions from '../../../../../admin/components/atomic_testings/atomic_testing/AtomicTestingHeaderActions';
import { type InjectResultOverviewOutput, type LabVmsOutput } from '../../../../../utils/api-types';
import { defineAbility } from '../../../../../utils/permissions/ability';
import { AbilityProvider } from '../../../../../utils/permissions/permissionsContext';

const actions = vi.hoisted(() => ({
  createAtomicTestingLabRun: vi.fn(),
  dismissAtomicTestingExpectationsDrift: vi.fn(),
  fetchAtomicTestingExpectationsDrift: vi.fn(),
  fetchAtomicTestingLabVms: vi.fn(),
  fetchInjectResultOverviewOutput: vi.fn(),
  launchAtomicTesting: vi.fn(),
  realignAtomicTestingExpectations: vi.fn(),
  relaunchAtomicTesting: vi.fn(),
  stopAtomicTesting: vi.fn(),
  updateAtomicTestingRecurrence: vi.fn(),
}));
const navigate = vi.hoisted(() => vi.fn());
const featureEnabled = vi.hoisted(() => vi.fn((_feature: string) => false));
const JUICE_SHOP = {
  id: 'owasp-juice-shop',
  name: 'OWASP Juice Shop',
  category: 'Web application',
  platforms: ['Linux'],
};
const GOAD = {
  id: 'goad',
  name: 'GOAD (Game of Active Directory)',
  category: 'Active Directory',
  platforms: ['Windows'],
};
const availableLabVms = vi.hoisted(() => vi.fn((): object[] => []));

vi.mock('../../../../../actions/atomic_testings/atomic-testing-actions', () => actions);
vi.mock('../../../../../actions/Application', () => ({ fetchMe: () => 'fetchMe' }));
vi.mock('../../../../../admin/components/assets/vms/labVmCatalog', () => ({
  get LAB_VMS() {
    return availableLabVms();
  },
}));
vi.mock('../../../../../utils/hooks', () => ({ useAppDispatch: () => () => Promise.resolve() }));
vi.mock('../../../../../utils/hooks/useEnterpriseEdition', () => ({ default: () => ({ setEEFeatureDetectedInfo: vi.fn() }) }));
vi.mock('../../../../../utils/utils', () => ({ isFeatureEnabled: (feature: string) => featureEnabled(feature) }));
vi.mock('../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (message: string, values?: Record<string, string>) => message.replace(/\{(\w+)\}/g, (_, key: string) => values?.[key] ?? key) }) }));
vi.mock('react-router', async (importOriginal) => {
  const original = await importOriginal();
  return {
    ...(original as Record<string, unknown>),
    useNavigate: () => navigate,
  };
});
vi.mock('../../../../../admin/components/common/injects/expectations/ExpectationsDriftIndicator', () => ({ default: () => null }));
vi.mock('../../../../../admin/components/common/scheduling/SchedulingDialog', () => ({ default: () => null }));
vi.mock('../../../../../admin/components/reporting/EntityReportsPanel', () => ({ default: () => null }));
vi.mock('../../../../../admin/components/atomic_testings/atomic_testing/AtomicTestingPopover', () => ({ default: () => null }));
vi.mock('../../../../../admin/components/atomic_testings/atomic_testing/AtomicTestingUpdate', () => ({ default: () => null }));

const atomicTesting = (launched: boolean): InjectResultOverviewOutput => ({
  inject_id: 'atomic-1',
  inject_title: 'ECHO HOSTNAME',
  inject_ready: true,
  inject_status: launched
    ? {
        status_id: 'status-1',
        status_name: 'SUCCESS',
      }
    : undefined,
  inject_injector_contract: {
    injector_contract_id: 'contract-1',
    injector_contract_content: '{}',
    injector_contract_labels: {},
    injector_contract_platforms: ['Linux'],
  },
} as InjectResultOverviewOutput);

const labVms = (overrides: Partial<LabVmsOutput> = {}): LabVmsOutput => ({
  lab_vms: [
    {
      lab_vm_asset_id: 'vm-1',
      lab_vm_name: 'lab-starter-1',
      lab_vm_platform: 'Linux',
      lab_vm_arch: 'x86_64',
      lab_vm_busy: false,
    },
    {
      lab_vm_asset_id: 'vm-2',
      lab_vm_name: 'lab-starter-2',
      lab_vm_platform: 'Linux',
      lab_vm_arch: 'arm64',
      lab_vm_busy: true,
    },
  ],
  lab_disposable: {
    lab_disposable_platforms: ['Linux'],
    lab_disposable_running_vms: 0,
    lab_disposable_max_vms: 3,
  },
  ...overrides,
} as LabVmsOutput);

const renderActions = (launched = false) => render(
  <AbilityProvider value={defineAbility(['ACCESS_ASSESSMENT', 'LAUNCH_ASSESSMENT'], {}, false)}>
    <TooltipProvider>
      <AtomicTestingHeaderActions injectResultOverview={atomicTesting(launched)} setInjectResultOverview={vi.fn()} labPreparing={false} />
    </TooltipProvider>
  </AbilityProvider>,
);

const confirmButton = () => screen.getByRole('button', { name: 'Confirm' });

const pickCatalogVm = async (name: string) => {
  fireEvent.keyDown(screen.getByRole('combobox', { name: 'VM of the catalog' }), { key: 'ArrowDown' });
  await screen.findByRole('listbox');
  fireEvent.click(screen.getByRole('option', { name }));
  await waitFor(() => expect(screen.queryByRole('listbox')).toBeNull());
};

describe('AtomicTestingHeaderActions launch dialog', () => {
  beforeEach(() => {
    actions.fetchAtomicTestingExpectationsDrift.mockResolvedValue({ data: { drift_detected: false } });
    actions.fetchAtomicTestingLabVms.mockResolvedValue({ data: labVms() });
    availableLabVms.mockReturnValue([JUICE_SHOP, GOAD]);
    actions.launchAtomicTesting.mockResolvedValue({ data: atomicTesting(true) });
    actions.createAtomicTestingLabRun.mockResolvedValue({
      data: {
        lab_run_id: 'run-1',
        lab_run_mode: 'LAB_VMS',
        lab_run_status: 'RUNNING',
        lab_run_inject: 'copy-1',
        lab_run_vms: ['vm-1'],
      },
    });
  });

  afterEach(() => {
    cleanup();
    vi.clearAllMocks();
    featureEnabled.mockImplementation(() => false);
  });

  describe('with the LAB preview feature off (the default)', () => {
    it('given_LABOff_should_showTheDialogOfTodayWithoutRunOnChoices', async () => {
      // Arrange
      renderActions();

      // Act
      fireEvent.click(screen.getByRole('button', { name: 'Launch now' }));
      fireEvent.click(confirmButton());

      // Assert
      expect(screen.queryByRole('radiogroup', { name: 'Run on' })).not.toBeInTheDocument();
      await waitFor(() => expect(actions.launchAtomicTesting).toHaveBeenCalledWith('atomic-1'));
      expect(actions.fetchAtomicTestingLabVms).not.toHaveBeenCalled();
      expect(actions.createAtomicTestingLabRun).not.toHaveBeenCalled();
    });
  });

  describe('with the LAB preview feature on', () => {
    beforeEach(() => {
      featureEnabled.mockImplementation(feature => feature === 'LAB');
    });

    it('given_LABOn_should_offerTheThreeChoicesWithRealAssetsSelected', () => {
      // Arrange
      renderActions();

      // Act
      fireEvent.click(screen.getByRole('button', { name: 'Launch now' }));

      // Assert
      expect(screen.getByRole('radiogroup', { name: 'Run on' })).toBeInTheDocument();
      expect(screen.getByRole('radio', { name: 'Run on my real assets' })).toBeChecked();
      expect(screen.getByRole('radio', { name: 'Run on lab VMs' })).not.toBeChecked();
      expect(screen.getByRole('radio', { name: 'Disposable dry-run VM' })).not.toBeChecked();
      expect(confirmButton()).toBeEnabled();
    });

    it('given_realAssets_should_launchAsToday', async () => {
      // Arrange
      renderActions();
      fireEvent.click(screen.getByRole('button', { name: 'Launch now' }));

      // Act
      fireEvent.click(confirmButton());

      // Assert
      await waitFor(() => expect(actions.launchAtomicTesting).toHaveBeenCalledWith('atomic-1'));
      expect(actions.createAtomicTestingLabRun).not.toHaveBeenCalled();
    });

    it('given_disposableVms_should_showTheQuotaAndAskForAVmOfTheCatalogOfThePayloadPlatforms', async () => {
      // Arrange
      renderActions();
      fireEvent.click(screen.getByRole('button', { name: 'Launch now' }));
      fireEvent.click(screen.getByRole('radio', { name: 'Disposable dry-run VM' }));
      expect(screen.getByText('This option creates the VMs on the spot and deletes them at the end of the run, keeping their endpoint traces.')).toBeInTheDocument();
      expect(await screen.findByText('1 VM (Linux). 0 of 3 lab VMs running.')).toBeInTheDocument();
      expect(confirmButton()).toBeDisabled();

      // Act
      fireEvent.keyDown(screen.getByRole('combobox', { name: 'VM of the catalog' }), { key: 'ArrowDown' });
      const options = (await screen.findAllByRole('option')).map(option => option.textContent);
      fireEvent.click(screen.getByRole('option', { name: JUICE_SHOP.name }));

      // Assert
      expect(options).toEqual([JUICE_SHOP.name]);
      await waitFor(() => expect(confirmButton()).toBeEnabled());
    });

    it('given_noVmOfTheCatalogForThePayloadPlatforms_should_sayItAndStillOfferTheDryRun', async () => {
      // Arrange
      availableLabVms.mockReturnValue([GOAD]);
      renderActions();
      fireEvent.click(screen.getByRole('button', { name: 'Launch now' }));

      // Act
      fireEvent.click(screen.getByRole('radio', { name: 'Disposable dry-run VM' }));

      // Assert
      expect(screen.getByText('No available VM of the catalog matches the platforms of this payload.')).toBeInTheDocument();
      expect(screen.queryByRole('combobox', { name: 'VM of the catalog' })).not.toBeInTheDocument();
      await waitFor(() => expect(confirmButton()).toBeEnabled());
    });

    it.each([
      ['the quota is full', labVms({
        lab_disposable: {
          lab_disposable_platforms: ['Linux'],
          lab_disposable_running_vms: 3,
          lab_disposable_max_vms: 3,
        },
      }), 'Not enough lab VMs left in the quota: wait for a run in progress to end.'],
      ['the provider runs none of the payload platforms', labVms({
        lab_disposable: {
          lab_disposable_platforms: [],
          lab_disposable_running_vms: 0,
          lab_disposable_max_vms: 3,
        },
      }), 'The lab provider runs none of the platforms of this payload.'],
      ['the platform machine cannot create VMs', labVms({
        lab_disposable: {
          lab_disposable_platforms: ['Linux'],
          lab_disposable_running_vms: 0,
          lab_disposable_max_vms: 3,
          lab_disposable_unavailable_reason: 'Lima is not installed on the platform\'s machine',
        },
      }), 'Lima is not installed on the platform\'s machine'],
    ])('given_%s_should_refuseDisposableVms', async (_, output, message) => {
      // Arrange
      actions.fetchAtomicTestingLabVms.mockResolvedValue({ data: output });
      renderActions();
      fireEvent.click(screen.getByRole('button', { name: 'Launch now' }));

      // Act
      fireEvent.click(screen.getByRole('radio', { name: 'Disposable dry-run VM' }));

      // Assert
      expect(await screen.findByText(message)).toBeInTheDocument();
      expect(confirmButton()).toBeDisabled();
    });

    it('given_labVms_should_listThemAndKeepABusyOneUnpickable', async () => {
      // Arrange
      renderActions();
      fireEvent.click(screen.getByRole('button', { name: 'Launch now' }));

      // Act
      fireEvent.click(screen.getByRole('radio', { name: 'Run on lab VMs' }));

      // Assert
      expect(await screen.findByRole('checkbox', { name: 'lab-starter-1' })).toBeEnabled();
      expect(screen.getByRole('checkbox', { name: 'lab-starter-2' })).toBeDisabled();
      expect(screen.getByText('Used by another run: one run at a time per lab VM')).toBeInTheDocument();
      expect(screen.getByText('Lab VMs for the payload platforms: Linux')).toBeInTheDocument();
      expect(confirmButton()).toBeDisabled();
    });

    it('given_noMatchingLabVm_should_explainIt', async () => {
      // Arrange
      actions.fetchAtomicTestingLabVms.mockResolvedValue({ data: labVms({ lab_vms: [] }) });
      renderActions();
      fireEvent.click(screen.getByRole('button', { name: 'Launch now' }));

      // Act
      fireEvent.click(screen.getByRole('radio', { name: 'Run on lab VMs' }));

      // Assert
      expect(await screen.findByText('No lab VM matches the platforms of this payload.')).toBeInTheDocument();
      expect(confirmButton()).toBeDisabled();
    });

    it.each([
      ['Launch now', false, false],
      ['Relaunch now', true, true],
    ])('given_aPickedLabVmOn%s_should_createALabRunAndOpenTheCopy', async (button, launched, relaunch) => {
      // Arrange
      renderActions(launched);
      fireEvent.click(screen.getByRole('button', { name: button }));
      fireEvent.click(screen.getByRole('radio', { name: 'Run on lab VMs' }));
      fireEvent.click(await screen.findByRole('checkbox', { name: 'lab-starter-1' }));

      // Act
      fireEvent.click(confirmButton());

      // Assert
      await waitFor(() => expect(navigate).toHaveBeenCalledWith('/admin/atomic_testings/copy-1'));
      expect(actions.createAtomicTestingLabRun).toHaveBeenCalledWith('atomic-1', {
        lab_run_mode: 'LAB_VMS',
        lab_asset_ids: ['vm-1'],
        lab_run_relaunch: relaunch,
      });
      expect(actions.launchAtomicTesting).not.toHaveBeenCalled();
      expect(actions.relaunchAtomicTesting).not.toHaveBeenCalled();
    });

    it('given_aRefusedLabRun_should_stayOnTheAtomicTesting', async () => {
      // Arrange
      actions.createAtomicTestingLabRun.mockRejectedValue({
        status: 409,
        message: 'Lab VM lab-starter-1 is used by another run',
      });
      renderActions();
      fireEvent.click(screen.getByRole('button', { name: 'Launch now' }));
      fireEvent.click(screen.getByRole('radio', { name: 'Disposable dry-run VM' }));
      await screen.findByText('1 VM (Linux). 0 of 3 lab VMs running.');
      await pickCatalogVm(JUICE_SHOP.name);

      // Act
      fireEvent.click(confirmButton());

      // Assert
      await waitFor(() => expect(actions.createAtomicTestingLabRun).toHaveBeenCalledWith('atomic-1', {
        lab_run_mode: 'DISPOSABLE_VMS',
        lab_asset_ids: [],
        lab_run_relaunch: false,
      }));
      await waitFor(() => expect(screen.getByRole('button', { name: 'Launch now' })).toBeEnabled());
      expect(navigate).not.toHaveBeenCalled();
    });

    it('given_aLabBeingPrepared_should_offerNeitherConfigureNorLaunch', () => {
      // Act: a copy with no target yet, which a manager could otherwise configure
      render(
        <AbilityProvider value={defineAbility(['ACCESS_ASSESSMENT', 'LAUNCH_ASSESSMENT', 'MANAGE_ASSESSMENT'], {}, false)}>
          <TooltipProvider>
            <AtomicTestingHeaderActions
              injectResultOverview={{
                ...atomicTesting(false),
                inject_ready: false,
              }}
              setInjectResultOverview={vi.fn()}
              labPreparing
            />
          </TooltipProvider>
        </AbilityProvider>,
      );

      // Assert
      expect(screen.queryByRole('button', { name: 'Launch now' })).toBeNull();
      expect(screen.queryByRole('button', { name: 'Configure' })).toBeNull();
    });
  });
});
