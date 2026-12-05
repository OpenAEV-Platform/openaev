import { useCallback, useEffect, useMemo, useState } from 'react';

import { DEFAULT_LAB_VM_PROVIDER, LAB_VM_PROVIDERS, LAB_VM_QUOTA, LAB_VMS, type LabVm, type LabVmProvider } from './labVmCatalog';
import { fetchLabVmInstall, LAB_VM_INSTALL_POLL_INTERVAL } from './labVmInstall';

// Hackathon mockup: what the tenant installed, kept in the browser only. A VM of the catalog can be installed
// several times, so it stays in Available. An installed VM remembers what its install chose (provider, name)
// and the VM the backend created for it, so that Remove can delete it. A VM takes minutes to install: it is
// `installing` until its agent has registered, `failed` if it never did.
type InstallState = 'installing' | 'failed';

interface InstalledLabVm {
  // The VM of the catalog.
  id: string;
  // This installation: the id of its entry in Active.
  key: string;
  provider: LabVmProvider;
  // Only when the person renamed it: the catalog's name otherwise.
  name?: string;
  // The VM of the lab provider (and hostname of its endpoint). None on the starter pack.
  vmName?: string;
  endpointId?: string;
  // Absent: running.
  state?: InstallState;
  error?: string;
}

export interface LabVmInstallation {
  provider: LabVmProvider;
  name?: string;
  vmName?: string;
  state?: InstallState;
}

const STORAGE_KEY = 'openaev:lab-vms:installed';
const DEFAULT_INSTALLED: InstalledLabVm[] = LAB_VMS.filter(vm => vm.preinstalled).map(vm => ({
  id: vm.id,
  key: vm.id,
  provider: DEFAULT_LAB_VM_PROVIDER,
}));

const isProvider = (value: unknown): value is LabVmProvider => LAB_VM_PROVIDERS.some(provider => provider === value);
const isState = (value: unknown): value is InstallState => value === 'installing' || value === 'failed';

const stringField = (entry: object, key: string): string | undefined => {
  const value = (entry as Record<string, unknown>)[key];
  return typeof value === 'string' ? value : undefined;
};

// The list used to hold bare ids, then ids and endpoints: what an older install did not record falls back
// to the default provider, to a running VM, and to one installation per VM of the catalog.
const toInstalled = (entry: unknown): InstalledLabVm[] => {
  if (typeof entry === 'string') return [{
    id: entry,
    key: entry,
    provider: DEFAULT_LAB_VM_PROVIDER,
  }];
  if (entry && typeof entry === 'object' && 'id' in entry && typeof entry.id === 'string') {
    return [{
      id: entry.id,
      key: stringField(entry, 'key') ?? stringField(entry, 'vmName') ?? entry.id,
      provider: 'provider' in entry && isProvider(entry.provider) ? entry.provider : DEFAULT_LAB_VM_PROVIDER,
      name: stringField(entry, 'name'),
      vmName: stringField(entry, 'vmName'),
      endpointId: stringField(entry, 'endpointId'),
      state: 'state' in entry && isState(entry.state) ? entry.state : undefined,
      error: stringField(entry, 'error'),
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

const usedBy = (installed: InstalledLabVm[]) => installed
  .reduce((total, item) => total + (LAB_VMS.find(vm => vm.id === item.id)?.vms ?? 0), 0);

// The backend forgets the installations in progress when the platform restarts.
const NOT_FOUND = 404;
const LOST_INSTALL_ERROR = 'The installation was lost: the platform restarted while the VM was being created.';

const useInstalledLabVms = () => {
  const [installed, setInstalled] = useState<InstalledLabVm[]>(readInstalled);
  // An installed VM is its catalog entry, under the id of its installation and the name it was given, with
  // where it runs.
  const active = useMemo(() => installed.flatMap((item) => {
    const vm = LAB_VMS.find(entry => entry.id === item.id);
    return vm
      ? [{
          ...vm,
          id: item.key,
          name: item.name ?? vm.name,
          provider: item.provider,
          installStatus: item.state,
          installError: item.error,
        }]
      : [];
  }), [installed]);
  const available = LAB_VMS;
  const used = active.reduce((total, vm) => total + vm.vms, 0);
  const left = Math.max(LAB_VM_QUOTA - used, 0);

  const update = useCallback((next: (items: InstalledLabVm[]) => InstalledLabVm[]) => {
    setInstalled((items) => {
      const updated = next(items);
      writeInstalled(updated);
      return updated;
    });
  }, []);

  const patch = useCallback((key: string, changes: Partial<InstalledLabVm>) => {
    update(items => items.map(item => (item.key === key
      ? {
          ...item,
          ...changes,
        }
      : item)));
  }, [update]);

  // Follows the VMs being installed until their agent has registered, or the install has failed.
  useEffect(() => {
    const pending = installed.filter(item => item.state === 'installing' && item.vmName);
    if (pending.length === 0) return undefined;
    const timer = setInterval(() => {
      pending.forEach((item) => {
        fetchLabVmInstall(item.vmName!).then((install) => {
          if (install.lab_vm_install_status === 'READY') {
            patch(item.key, {
              state: undefined,
              endpointId: install.lab_vm_install_endpoint_id,
              error: undefined,
            });
          } else if (install.lab_vm_install_status === 'FAILED') {
            patch(item.key, {
              state: 'failed',
              error: install.lab_vm_install_error,
            });
          }
        }).catch((error: { response?: { status?: number } }) => {
          if (error.response?.status === NOT_FOUND) {
            patch(item.key, {
              state: 'failed',
              error: LOST_INSTALL_ERROR,
            });
          }
        });
      });
    }, LAB_VM_INSTALL_POLL_INTERVAL);
    return () => clearInterval(timer);
  }, [installed, patch]);

  return {
    active,
    available,
    used,
    left,
    fits: (vm: LabVm) => vm.vms <= left,
    // On an entry of Active.
    vmNameOf: (vm: LabVm) => installed.find(item => item.key === vm.id)?.vmName,
    // On an entry of the catalog. The quota is checked again on the latest list, not on this render's.
    install: (vm: LabVm, installation: LabVmInstallation) => update(items => (
      usedBy(items) + vm.vms > LAB_VM_QUOTA
        ? items
        : [...items, {
            id: vm.id,
            key: installation.vmName ?? `${vm.id}-${Date.now()}`,
            provider: installation.provider,
            name: installation.name && installation.name !== vm.name ? installation.name : undefined,
            vmName: installation.vmName,
            state: installation.state,
          }]
    )),
    // On an entry of Active.
    remove: (vm: LabVm) => update(items => items.filter(item => item.key !== vm.id)),
  };
};

export default useInstalledLabVms;
