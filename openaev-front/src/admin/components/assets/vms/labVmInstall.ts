import { simpleCall, simpleDelCall, simplePostCall } from '../../../../utils/Action';
import { type LabVm } from './labVmCatalog';
import { buildLabVmInstallInput, type LabVmInstallValues } from './labVmEndpoint';

// Hackathon mockup (disposable lab): installing a VM asks the backend for a real Lima VM with the platform's
// agent, whatever the provider the person picked. It takes minutes: the install starts, then is followed.
export const LAB_VM_INSTALL_DELAY = 2000;
export const LAB_VM_INSTALL_POLL_INTERVAL = 5000;

const LAB_VM_INSTALLS_URI = '/api/lab-vm-installs';

// LabVmInstallOutput of the API: replace by the generated type once api-types is regenerated.
export type LabVmInstallStatus = 'CREATING' | 'PROVISIONING' | 'INSTALLING' | 'WAITING_AGENT' | 'READY' | 'FAILED';
export interface LabVmInstallOutput {
  lab_vm_install_name: string;
  lab_vm_install_status: LabVmInstallStatus;
  lab_vm_install_endpoint_id?: string;
  lab_vm_install_error?: string;
}

const wait = (ms: number) => new Promise<void>((resolve) => {
  setTimeout(resolve, ms);
});

// Resolves with the installation just started, no sooner than LAB_VM_INSTALL_DELAY.
export const startLabVmInstall = async (vm: LabVm, values: LabVmInstallValues): Promise<LabVmInstallOutput> => {
  const [response] = await Promise.all([
    simplePostCall(LAB_VM_INSTALLS_URI, buildLabVmInstallInput(vm, values)) as Promise<{ data: LabVmInstallOutput }>,
    wait(LAB_VM_INSTALL_DELAY),
  ]);
  return response.data;
};

// Where an installation stands. A poll that fails stays quiet: the next one tries again.
export const fetchLabVmInstall = async (name: string): Promise<LabVmInstallOutput> => {
  const { data } = await simpleCall(`${LAB_VM_INSTALLS_URI}/${name}`, undefined, false) as { data: LabVmInstallOutput };
  return data;
};

// Deletes the VM; its endpoint stays, tagged lab-destroyed.
export const removeLabVm = async (name: string) => {
  await simpleDelCall(`${LAB_VM_INSTALLS_URI}/${name}`, undefined, true, false);
};
