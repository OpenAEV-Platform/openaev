import { simpleDelCall, simplePostCall, simplePutCall } from '../../../../utils/Action';
import { type Endpoint } from '../../../../utils/api-types';
import { type LabVm } from './labVmCatalog';
import { buildLabVmRegisterInput, buildLabVmUpdateInput, type LabVmInstallValues, newLabVmIdentity } from './labVmEndpoint';

// Hackathon mockup (disposable lab): no VM is provisioned, the install only registers the endpoint and its
// agent through the existing endpoint API, after a fixed wait that stands for the provisioning.
export const LAB_VM_INSTALL_DELAY = 2000;

const ENDPOINT_URI = '/api/endpoints';

const wait = (ms: number) => new Promise<void>((resolve) => {
  setTimeout(resolve, ms);
});

const deleteEndpoint = (endpointId: string) => simpleDelCall(`${ENDPOINT_URI}/${endpointId}`, undefined, false, false);

const registerEndpoint = async (vm: LabVm, values: LabVmInstallValues, agentVersion: string): Promise<string> => {
  const identity = newLabVmIdentity(vm);
  const { data: registered } = await simplePostCall(`${ENDPOINT_URI}/register`, buildLabVmRegisterInput(vm, values, identity, agentVersion)) as { data: Endpoint };
  const endpointId = registered.asset_id;
  try {
    await simplePutCall(
      `${ENDPOINT_URI}/${endpointId}`,
      buildLabVmUpdateInput(vm, values, identity, agentVersion, registered.asset_tags ?? []),
      undefined,
      true,
      false,
    );
  } catch (error) {
    // No half-installed VM: the endpoint of a failed install is removed, the person can retry.
    await deleteEndpoint(endpointId).catch(() => undefined);
    throw error;
  }
  return endpointId;
};

// Resolves with the id of the endpoint created, no sooner than LAB_VM_INSTALL_DELAY.
export const installLabVmEndpoint = async (vm: LabVm, values: LabVmInstallValues, agentVersion: string): Promise<string> => {
  const [endpointId] = await Promise.all([registerEndpoint(vm, values, agentVersion), wait(LAB_VM_INSTALL_DELAY)]);
  return endpointId;
};

export const removeLabVmEndpoint = async (endpointId: string) => {
  await simpleDelCall(`${ENDPOINT_URI}/${endpointId}`);
};
