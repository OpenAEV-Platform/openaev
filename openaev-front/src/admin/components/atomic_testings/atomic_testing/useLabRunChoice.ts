import { useState } from 'react';

import { fetchAtomicTestingLabVms } from '../../../../actions/atomic_testings/atomic-testing-actions';
import type { LabRunCreateInput, LabVmsOutput } from '../../../../utils/api-types';
import { LAB_VMS } from '../../assets/vms/labVmCatalog';

export type RunOn = 'REAL_ASSETS' | NonNullable<LabRunCreateInput['lab_run_mode']>;

export const RUN_ON_VALUES: RunOn[] = ['REAL_ASSETS', 'LAB_VMS', 'DISPOSABLE_VMS'];

// The "Run on" choice of the launch and relaunch dialog (LAB preview feature):
// the real assets (today's launch), lab VMs picked by the user, or disposable VMs
// created for the run. The lab VMs and the quota are fetched on the first lab choice.
// Hackathon mockup: a dry run also picks a VM of the catalog (Assets > VMs, Available tab) of the payload's
// platforms. The pick is front-only: it is not sent, and the VM stays a blank Ubuntu.
const useLabRunChoice = (atomicTestingId: string, payloadPlatforms: string[]) => {
  const [runOn, setRunOn] = useState<RunOn>('REAL_ASSETS');
  const [labVms, setLabVms] = useState<LabVmsOutput | null>(null);
  const [loading, setLoading] = useState(false);
  const [pickedVmIds, setPickedVmIds] = useState<string[]>([]);
  const [catalogVmId, setCatalogVmId] = useState<string | null>(null);

  const loadLabVms = () => {
    setLoading(true);
    fetchAtomicTestingLabVms(atomicTestingId)
      .then((result: { data: LabVmsOutput }) => setLabVms(result.data))
      // simpleCall has already notified the user; the confirm button stays disabled.
      .catch(() => {})
      .finally(() => setLoading(false));
  };

  const selectRunOn = (value: RunOn) => {
    setRunOn(value);
    if (value !== 'REAL_ASSETS' && labVms === null && !loading) {
      loadLabVms();
    }
  };

  const togglePickedVm = (assetId: string, picked: boolean) => {
    setPickedVmIds(current => (picked ? [...current.filter(id => id !== assetId), assetId] : current.filter(id => id !== assetId)));
  };

  // On each opening of the dialog: real assets again, and fresh busy states and quota.
  const reset = () => {
    setRunOn('REAL_ASSETS');
    setLabVms(null);
    setPickedVmIds([]);
    setCatalogVmId(null);
  };

  const catalogVms = LAB_VMS.filter(vm => vm.platforms.some(platform => payloadPlatforms.includes(platform)));
  const disposablePlatforms = labVms?.lab_disposable?.lab_disposable_platforms ?? [];
  const runningVms = labVms?.lab_disposable?.lab_disposable_running_vms ?? 0;
  const maxVms = labVms?.lab_disposable?.lab_disposable_max_vms ?? 0;
  const quotaExceeded = runningVms + disposablePlatforms.length > maxVms;
  // Set when the platform's machine cannot create VMs (Lima missing, Windows): the backend says why.
  const unavailableReason = labVms?.lab_disposable?.lab_disposable_unavailable_reason;

  let ready = true;
  if (runOn === 'LAB_VMS') {
    ready = pickedVmIds.length > 0;
  } else if (runOn === 'DISPOSABLE_VMS') {
    ready = labVms !== null && !unavailableReason && disposablePlatforms.length > 0 && !quotaExceeded
      && (catalogVms.length === 0 || catalogVmId !== null);
  }

  const toInput = (relaunch: boolean): LabRunCreateInput => ({
    lab_run_mode: runOn === 'LAB_VMS' ? 'LAB_VMS' : 'DISPOSABLE_VMS',
    lab_asset_ids: runOn === 'LAB_VMS' ? pickedVmIds : [],
    lab_run_relaunch: relaunch,
  });

  return {
    runOn,
    selectRunOn,
    labVms,
    loading,
    pickedVmIds,
    togglePickedVm,
    disposablePlatforms,
    runningVms,
    maxVms,
    quotaExceeded,
    unavailableReason,
    catalogVms,
    catalogVmId,
    setCatalogVmId,
    ready,
    reset,
    toInput,
  };
};

export type LabRunChoice = ReturnType<typeof useLabRunChoice>;

export default useLabRunChoice;
