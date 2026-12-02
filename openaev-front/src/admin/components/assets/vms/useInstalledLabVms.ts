import { useCallback, useMemo, useState } from 'react';

import { LAB_VM_QUOTA, LAB_VMS, type LabVm } from './labVmCatalog';

// Hackathon mockup: what the tenant installed, kept in the browser only (no VM is provisioned). An
// installed VM remembers the endpoint its install registered, so that Remove can delete it.
interface InstalledLabVm {
  id: string;
  endpointId?: string;
}

const STORAGE_KEY = 'openaev:lab-vms:installed';
const DEFAULT_INSTALLED: InstalledLabVm[] = LAB_VMS.filter(vm => vm.preinstalled).map(vm => ({ id: vm.id }));

// The list used to hold bare ids: they are read as installed VMs with no endpoint.
const toInstalled = (entry: unknown): InstalledLabVm[] => {
  if (typeof entry === 'string') return [{ id: entry }];
  if (entry && typeof entry === 'object' && 'id' in entry && typeof entry.id === 'string') {
    const endpointId = 'endpointId' in entry && typeof entry.endpointId === 'string' ? entry.endpointId : undefined;
    return [{
      id: entry.id,
      endpointId,
    }];
  }
  return [];
};

const readInstalled = (): InstalledLabVm[] => {
  try {
    const stored = localStorage.getItem(STORAGE_KEY);
    const parsed: unknown = stored ? JSON.parse(stored) : null;
    return Array.isArray(parsed) ? parsed.flatMap(toInstalled) : DEFAULT_INSTALLED;
  } catch {
    return DEFAULT_INSTALLED;
  }
};

const writeInstalled = (installed: InstalledLabVm[]) => {
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(installed));
  } catch {
    // Private mode or blocked storage: the change lasts until the next reload.
  }
};

const usedBy = (installed: InstalledLabVm[]) => LAB_VMS
  .filter(vm => installed.some(item => item.id === vm.id))
  .reduce((total, vm) => total + vm.vms, 0);

const useInstalledLabVms = () => {
  const [installed, setInstalled] = useState<InstalledLabVm[]>(readInstalled);
  const active = useMemo(() => LAB_VMS.filter(vm => installed.some(item => item.id === vm.id)), [installed]);
  const available = useMemo(() => LAB_VMS.filter(vm => !installed.some(item => item.id === vm.id)), [installed]);
  const used = active.reduce((total, vm) => total + vm.vms, 0);
  const left = Math.max(LAB_VM_QUOTA - used, 0);

  const update = useCallback((next: (items: InstalledLabVm[]) => InstalledLabVm[]) => {
    setInstalled((items) => {
      const updated = next(items);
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
    endpointIdOf: (vm: LabVm) => installed.find(item => item.id === vm.id)?.endpointId,
    // The quota is checked again on the latest list, not on this render's.
    install: (vm: LabVm, endpointId?: string) => update(items => (
      items.some(item => item.id === vm.id) || usedBy(items) + vm.vms > LAB_VM_QUOTA
        ? items
        : [...items, {
            id: vm.id,
            endpointId,
          }]
    )),
    remove: (vm: LabVm) => update(items => items.filter(item => item.id !== vm.id)),
  };
};

export default useInstalledLabVms;
