import { useCallback, useMemo, useState } from 'react';

import { DEFAULT_LAB_VM_PROVIDER, LAB_VM_PROVIDERS, LAB_VM_QUOTA, LAB_VMS, type LabVm, type LabVmProvider } from './labVmCatalog';

// Hackathon mockup: what the tenant installed, kept in the browser only (no VM is provisioned). An
// installed VM remembers what its install chose (provider, name) and the endpoint it registered, so that
// Remove can delete it.
interface InstalledLabVm {
  id: string;
  provider: LabVmProvider;
  // Only when the person renamed it: the catalog's name otherwise.
  name?: string;
  endpointId?: string;
}

export interface LabVmInstallation {
  provider: LabVmProvider;
  name?: string;
  endpointId?: string;
}

const STORAGE_KEY = 'openaev:lab-vms:installed';
const DEFAULT_INSTALLED: InstalledLabVm[] = LAB_VMS.filter(vm => vm.preinstalled).map(vm => ({
  id: vm.id,
  provider: DEFAULT_LAB_VM_PROVIDER,
}));

const isProvider = (value: unknown): value is LabVmProvider => LAB_VM_PROVIDERS.some(provider => provider === value);

// The list used to hold bare ids, then ids and endpoints: what an older install did not record falls back
// to the default provider.
const toInstalled = (entry: unknown): InstalledLabVm[] => {
  if (typeof entry === 'string') return [{
    id: entry,
    provider: DEFAULT_LAB_VM_PROVIDER,
  }];
  if (entry && typeof entry === 'object' && 'id' in entry && typeof entry.id === 'string') {
    return [{
      id: entry.id,
      provider: 'provider' in entry && isProvider(entry.provider) ? entry.provider : DEFAULT_LAB_VM_PROVIDER,
      name: 'name' in entry && typeof entry.name === 'string' ? entry.name : undefined,
      endpointId: 'endpointId' in entry && typeof entry.endpointId === 'string' ? entry.endpointId : undefined,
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
  // An installed VM is its catalog entry, under the name it was given, with where it runs.
  const active = useMemo(() => LAB_VMS.flatMap((vm) => {
    const item = installed.find(entry => entry.id === vm.id);
    return item
      ? [{
          ...vm,
          name: item.name ?? vm.name,
          provider: item.provider,
        }]
      : [];
  }), [installed]);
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
    install: (vm: LabVm, installation: LabVmInstallation) => update(items => (
      items.some(item => item.id === vm.id) || usedBy(items) + vm.vms > LAB_VM_QUOTA
        ? items
        : [...items, {
            id: vm.id,
            provider: installation.provider,
            name: installation.name && installation.name !== vm.name ? installation.name : undefined,
            endpointId: installation.endpointId,
          }]
    )),
    remove: (vm: LabVm) => update(items => items.filter(item => item.id !== vm.id)),
  };
};

export default useInstalledLabVms;
