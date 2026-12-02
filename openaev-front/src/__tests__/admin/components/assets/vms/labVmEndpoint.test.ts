import { describe, expect, it } from 'vitest';

import { LAB_VMS } from '../../../../../admin/components/assets/vms/labVmCatalog';
import {
  buildLabVmRegisterInput,
  buildLabVmUpdateInput,
  DEFAULT_LAB_VM_PROVIDER,
  newLabVmIdentity,
} from '../../../../../admin/components/assets/vms/labVmEndpoint';

const linuxVm = LAB_VMS.find(vm => vm.id === 'dvwa')!;
const windowsVm = LAB_VMS.find(vm => vm.id === 'goad-light')!;
const identity = {
  externalReference: 'lab-dvwa-1',
  macAddress: '02:00:00:00:00:01',
  ip: '10.1.2.3',
};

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

describe('buildLabVmRegisterInput', () => {
  it('registers the VM as an active agent of its platform, at the version of the platform', () => {
    // Act
    const input = buildLabVmRegisterInput(linuxVm, identity, '2.4.0');

    // Assert
    expect(input).toMatchObject({
      asset_name: linuxVm.name,
      asset_external_reference: identity.externalReference,
      asset_mac_addresses: [identity.macAddress],
      endpoint_platform: 'Linux',
      endpoint_agent_version: '2.4.0',
      agent_executed_by_user: 'root',
    });
  });

  it('leaves the user of a Windows agent to the API default', () => {
    // Act
    const input = buildLabVmRegisterInput(windowsVm, identity, '2.4.0');

    // Assert
    expect(input.endpoint_platform).toBe('Windows');
    expect(input).not.toHaveProperty('agent_executed_by_user');
  });
});

describe('buildLabVmUpdateInput', () => {
  it('keeps the tags of the registration next to the ones picked, once each', () => {
    // Act
    const input = buildLabVmUpdateInput(linuxVm, {
      provider: 'Filigran',
      asset_tags: ['picked', 'source'],
    }, identity, '2.4.0', ['source']);

    // Assert
    expect(input.asset_tags).toEqual(['source', 'picked']);
  });

  it('maps a cloud provider and keeps the template in the metadata', () => {
    // Act
    const input = buildLabVmUpdateInput(linuxVm, {
      provider: 'Azure',
      asset_tags: [],
    }, identity, '2.4.0');

    // Assert
    expect(input.asset_cloud_provider).toBe('AZURE');
    expect(input.asset_metadata).toEqual({
      lab_provider: 'Azure',
      lab_vm_template: linuxVm.id,
    });
  });

  it('has no cloud provider for Filigran, the default', () => {
    // Act
    const input = buildLabVmUpdateInput(linuxVm, {
      provider: DEFAULT_LAB_VM_PROVIDER,
      asset_tags: [],
    }, identity, '2.4.0');

    // Assert
    expect(DEFAULT_LAB_VM_PROVIDER).toBe('Filigran');
    expect(input.asset_cloud_provider).toBeUndefined();
  });
});
