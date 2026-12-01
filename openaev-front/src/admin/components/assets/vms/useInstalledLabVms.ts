import { useCallback, useMemo, useState } from 'react';

import { LAB_VM_QUOTA, LAB_VMS, type LabVm } from './labVmCatalog';

// Hackathon mockup: what the tenant installed, kept in the browser only (no VM is provisioned).
const STORAGE_KEY = 'openaev:lab-vms:installed';
const DEFAULT_INSTALLED = LAB_VMS.filter(vm => vm.preinstalled).map(vm => vm.id);

const readInstalled = (): string[] => {
  try {
    const stored = localStorage.getItem(STORAGE_KEY);
    const parsed: unknown = stored ? JSON.parse(stored) : null;
    return Array.isArray(parsed) ? parsed.filter((id): id is string => typeof id === 'string') : DEFAULT_INSTALLED;
  } catch {
    return DEFAULT_INSTALLED;
  }
};

const writeInstalled = (ids: string[]) => {
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(ids));
  } catch {
    // Private mode or blocked storage: the change lasts until the next reload.
  }
};

const useInstalledLabVms = () => {
  const [installedIds, setInstalledIds] = useState<string[]>(readInstalled);
  const active = useMemo(() => LAB_VMS.filter(vm => installedIds.includes(vm.id)), [installedIds]);
  const available = useMemo(() => LAB_VMS.filter(vm => !installedIds.includes(vm.id)), [installedIds]);
  const used = active.reduce((total, vm) => total + vm.vms, 0);
  const left = Math.max(LAB_VM_QUOTA - used, 0);

  const update = useCallback((next: (ids: string[]) => string[]) => {
    setInstalledIds((ids) => {
      const updated = next(ids);
      writeInstalled(updated);
      return updated;
    });
  }, []);

  return {
    active,
    available,
    used,
    left,
    fits: (vm: LabVm) => vm.vms <= left,
    // The quota is checked again on the latest ids, not on this render's.
    install: (vm: LabVm) => update((ids) => {
      const usedNow = LAB_VMS.filter(item => ids.includes(item.id)).reduce((total, item) => total + item.vms, 0);
      return ids.includes(vm.id) || usedNow + vm.vms > LAB_VM_QUOTA ? ids : [...ids, vm.id];
    }),
    remove: (vm: LabVm) => update(ids => ids.filter(id => id !== vm.id)),
  };
};

export default useInstalledLabVms;
