import { type EndpointRegisterInput, type MarkedEndpointInput } from '../../../../utils/api-types';
import { type LabVm } from './labVmCatalog';

// Hackathon mockup (disposable lab): installing a VM registers an endpoint and its agent through the
// platform's own API. No VM exists behind it, so every network identity below is made up.

export const LAB_VM_PROVIDERS = ['Filigran', 'Azure', 'GCP', 'AWS'] as const;
export type LabVmProvider = typeof LAB_VM_PROVIDERS[number];
export const DEFAULT_LAB_VM_PROVIDER: LabVmProvider = 'Filigran';

export interface LabVmInstallValues {
  provider: LabVmProvider;
  asset_tags: string[];
}

// Filigran is the platform's own lab: it has no cloud provider of its own.
const CLOUD_PROVIDERS: Partial<Record<LabVmProvider, MarkedEndpointInput['asset_cloud_provider']>> = {
  Azure: 'AZURE',
  GCP: 'GCP',
  AWS: 'AWS',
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

const platformOf = (vm: LabVm): 'Linux' | 'Windows' => (vm.platforms[0] === 'Windows' ? 'Windows' : 'Linux');

// Step 1, POST /api/endpoints/register: the endpoint and its active agent, the way the agent installer does.
// The API ignores tags, description, cloud provider and metadata: the second step sets them.
export const buildLabVmRegisterInput = (vm: LabVm, identity: LabVmIdentity, agentVersion: string): EndpointRegisterInput => ({
  asset_name: vm.name,
  asset_hostname: vm.id,
  asset_external_reference: identity.externalReference,
  asset_ips: [identity.ip],
  asset_mac_addresses: [identity.macAddress],
  endpoint_platform: platformOf(vm),
  endpoint_arch: 'x86_64',
  // The platform's own version: any other one makes the API queue an upgrade job for the agent.
  endpoint_agent_version: agentVersion,
  agent_is_service: true,
  agent_is_elevated: true,
  // Left to the API's default on Windows (the system account).
  ...(platformOf(vm) === 'Linux' ? { agent_executed_by_user: 'root' } : {}),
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
  asset_name: vm.name,
  asset_description: vm.description,
  asset_hostname: vm.id,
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
  endpoint_platform: platformOf(vm),
  endpoint_arch: 'x86_64',
  endpoint_agent_version: agentVersion,
});
