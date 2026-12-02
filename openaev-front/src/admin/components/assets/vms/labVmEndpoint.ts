import { type LabVm, type LabVmProvider } from './labVmCatalog';

// Hackathon mockup (disposable lab): installing a VM creates a real VM with Lima, whatever the provider the
// person picked, and installs the platform's agent in it. The provider stays a label of the endpoint.

export interface LabVmInstallValues {
  name: string;
  provider: LabVmProvider;
  asset_tags: string[];
}

// What Lima runs: every lab VM is an Ubuntu cloud image, whatever the image of the marketplace.
export const LAB_VM_OS = 'Ubuntu 24.04';

// The backend names the VM lab-<name as a slug>-<4 random characters>, and the agent registers it under
// that hostname: the same slug, cut at the same length.
const HOSTNAME_PREFIX = 'lab-';
const SLUG_MAX_LENGTH = 12;

export const labVmHostnamePreview = (name: string): string => {
  const slug = name.trim().toLowerCase().replace(/[^a-z0-9]+/g, '-').slice(0, SLUG_MAX_LENGTH).replace(/^-+|-+$/g, '');
  return `${HOSTNAME_PREFIX}${slug || 'vm'}-xxxx`;
};

// The body of POST /api/lab-vm-installs.
export interface LabVmInstallInput {
  lab_vm_name: string;
  lab_vm_description: string;
  lab_vm_provider: LabVmProvider;
  lab_vm_template: string;
  lab_vm_tag_ids: string[];
}

export const buildLabVmInstallInput = (vm: LabVm, values: LabVmInstallValues): LabVmInstallInput => ({
  lab_vm_name: values.name.trim(),
  lab_vm_description: vm.description,
  lab_vm_provider: values.provider,
  lab_vm_template: vm.id,
  lab_vm_tag_ids: [...new Set(values.asset_tags)],
});
