import { describe, expect, it } from 'vitest';

import { DEFAULT_LAB_VM_PROVIDER, LAB_VMS } from '../../../../../admin/components/assets/vms/labVmCatalog';
import {
  buildLabVmRegisterInput,
  buildLabVmUpdateInput,
  labVmHostname,
  type LabVmInstallValues,
  newLabVmIdentity,
} from '../../../../../admin/components/assets/vms/labVmEndpoint';

const linuxVm = LAB_VMS.find(vm => vm.id === 'dvwa')!;
const windowsVm = LAB_VMS.find(vm => vm.id === 'goad-light')!;
const identity = {
  externalReference: 'lab-dvwa-1',
  macAddress: '02:00:00:00:00:01',
  ip: '10.1.2.3',
};
const values = (overrides: Partial<LabVmInstallValues> = {}): LabVmInstallValues => ({
  name: linuxVm.name,
  provider: DEFAULT_LAB_VM_PROVIDER,
  asset_tags: [],
  ...overrides,
});

describe('newLabVmIdentity', () => {
  it('differs on each install, so a second install never merges into the first one', () => {
    // Act
    const first = newLabVmIdentity(linuxVm);
    const second = newLabVmIdentity(linuxVm);

    // Assert
    expect(first.externalReference).not.toBe(second.externalReference);
    expect(first.externalReference).toContain(linuxVm.id);
    expect(first.macAddress).toMatch(/^02(:[0-9a-f]{2}){5}$/);
  });
});

describe('labVmHostname', () => {
  it('turns the name into a hostname, and falls back when nothing usable is left', () => {
    // Assert
    expect(labVmHostname('  My DVWA (lab) #2 ', 'dvwa')).toBe('my-dvwa-lab-2');
    expect(labVmHostname('***', 'dvwa')).toBe('dvwa');
  });
});

describe('buildLabVmRegisterInput', () => {
  it('registers the VM under the name given, as an active agent of its platform at the platform version', () => {
    // Act
    const input = buildLabVmRegisterInput(linuxVm, values({ name: ' Training DVWA ' }), identity, '2.4.0');

    // Assert
    expect(input).toMatchObject({
      asset_name: 'Training DVWA',
      asset_hostname: 'training-dvwa',
      asset_external_reference: identity.externalReference,
      asset_mac_addresses: [identity.macAddress],
      endpoint_platform: 'Linux',
      endpoint_agent_version: '2.4.0',
      agent_executed_by_user: 'root',
    });
  });

  it('leaves the user of a Windows agent to the API default', () => {
    // Act
    const input = buildLabVmRegisterInput(windowsVm, values({ name: windowsVm.name }), identity, '2.4.0');

    // Assert
    expect(input.endpoint_platform).toBe('Windows');
    expect(input).not.toHaveProperty('agent_executed_by_user');
  });
});

describe('buildLabVmUpdateInput', () => {
  it('keeps the tags of the registration next to the ones picked, once each', () => {
    // Act
    const input = buildLabVmUpdateInput(linuxVm, values({ asset_tags: ['picked', 'source'] }), identity, '2.4.0', ['source']);

    // Assert
    expect(input.asset_tags).toEqual(['source', 'picked']);
  });

  it('maps a cloud provider and keeps the template in the metadata', () => {
    // Act
    const input = buildLabVmUpdateInput(linuxVm, values({ provider: 'Azure' }), identity, '2.4.0');

    // Assert
    expect(input.asset_cloud_provider).toBe('AZURE');
    expect(input.asset_metadata).toEqual({
      lab_provider: 'Azure',
      lab_vm_template: linuxVm.id,
    });
  });

  it('has no cloud provider for Filigran, the default', () => {
    // Act
    const input = buildLabVmUpdateInput(linuxVm, values(), identity, '2.4.0');

    // Assert
    expect(DEFAULT_LAB_VM_PROVIDER).toBe('Filigran');
    expect(input.asset_cloud_provider).toBeUndefined();
  });
});
