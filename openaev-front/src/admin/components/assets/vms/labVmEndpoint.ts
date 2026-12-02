import { type EndpointRegisterInput, type MarkedEndpointInput } from '../../../../utils/api-types';
import { type LabVm, type LabVmProvider } from './labVmCatalog';

// Hackathon mockup (disposable lab): installing a VM registers an endpoint and its agent through the
// platform's own API. No VM exists behind it, so every network identity below is made up.

export interface LabVmInstallValues {
  name: string;
  provider: LabVmProvider;
  asset_tags: string[];
}

// Filigran is the platform's own lab and Lima runs the VM locally: neither has a cloud provider.
const CLOUD_PROVIDERS: Partial<Record<LabVmProvider, MarkedEndpointInput['asset_cloud_provider']>> = {
  Azure: 'AZURE',
  GCP: 'GCP',
  AWS: 'AWS',
};

export const LAB_VM_ARCH = 'x86_64';

// The platform the endpoint is registered with: the image's first one (a mixed lab registers its first host).
export const labVmPlatform = (vm: LabVm): 'Linux' | 'Windows' => (vm.platforms[0] === 'Windows' ? 'Windows' : 'Linux');

// What the endpoint is called on the network: the name the person gave, as a hostname.
export const labVmHostname = (name: string, fallback: string): string => {
  const hostname = name.trim().toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '');
  return hostname || fallback;
};

export interface LabVmIdentity {
  externalReference: string;
  macAddress: string;
  ip: string;
}

const randomByte = () => Math.floor(Math.random() * 256);
const hex = (byte: number) => byte.toString(16).padStart(2, '0');

// Unique on each install: the register API matches an existing agent on its external reference and an
// existing endpoint on its MAC address, and a second install must not merge into the first one.
export const newLabVmIdentity = (vm: LabVm): LabVmIdentity => ({
  externalReference: `lab-${vm.id}-${Date.now().toString(36)}${Math.random().toString(36).slice(2, 8)}`,
  // Locally administered, unicast address.
  macAddress: ['02', ...Array.from({ length: 5 }, () => hex(randomByte()))].join(':'),
  ip: `10.${randomByte()}.${randomByte()}.${1 + (randomByte() % 254)}`,
});

// Step 1, POST /api/endpoints/register: the endpoint and its active agent, the way the agent installer does.
// The API ignores tags, description, cloud provider and metadata: the second step sets them.
export const buildLabVmRegisterInput = (
  vm: LabVm,
  values: LabVmInstallValues,
  identity: LabVmIdentity,
  agentVersion: string,
): EndpointRegisterInput => ({
  asset_name: values.name.trim(),
  asset_hostname: labVmHostname(values.name, vm.id),
  asset_external_reference: identity.externalReference,
  asset_ips: [identity.ip],
  asset_mac_addresses: [identity.macAddress],
  endpoint_platform: labVmPlatform(vm),
  endpoint_arch: LAB_VM_ARCH,
  // The platform's own version: any other one makes the API queue an upgrade job for the agent.
  endpoint_agent_version: agentVersion,
  agent_is_service: true,
  agent_is_elevated: true,
  // Left to the API's default on Windows (the system account).
  ...(labVmPlatform(vm) === 'Linux' ? { agent_executed_by_user: 'root' } : {}),
});

// Step 2, PUT /api/endpoints/{id}: replaces the tags, so the ones the registration put on the endpoint
// (the source tag of the executor) are kept next to the ones the person picked.
export const buildLabVmUpdateInput = (
  vm: LabVm,
  values: LabVmInstallValues,
  identity: LabVmIdentity,
  agentVersion: string,
  registeredTagIds: string[] = [],
): MarkedEndpointInput => ({
  asset_name: values.name.trim(),
  asset_description: vm.description,
  asset_hostname: labVmHostname(values.name, vm.id),
  asset_ips: [identity.ip],
  asset_mac_addresses: [identity.macAddress],
  asset_category: 'HOST',
  asset_subcategory: 'VIRTUAL_MACHINE',
  asset_cloud_provider: CLOUD_PROVIDERS[values.provider],
  asset_metadata: {
    lab_provider: values.provider,
    lab_vm_template: vm.id,
  },
  asset_tags: [...new Set([...registeredTagIds, ...values.asset_tags])],
  endpoint_platform: labVmPlatform(vm),
  endpoint_arch: LAB_VM_ARCH,
  endpoint_agent_version: agentVersion,
});
