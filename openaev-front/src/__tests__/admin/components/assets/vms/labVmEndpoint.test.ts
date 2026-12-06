import { describe, expect, it } from 'vitest';

import { DEFAULT_LAB_VM_PROVIDER, LAB_VMS } from '../../../../../admin/components/assets/vms/labVmCatalog';
import { buildLabVmInstallInput, labVmHostnamePreview } from '../../../../../admin/components/assets/vms/labVmEndpoint';

const vm = LAB_VMS.find(item => item.id === 'dvwa')!;

describe('labVmHostnamePreview', () => {
  it('shows the hostname the backend gives: the name as a slug of 12 characters, then random ones', () => {
    // Assert
    expect(labVmHostnamePreview('  My DVWA (lab) #2 ')).toBe('lab-my-dvwa-lab-xxxx');
    expect(labVmHostnamePreview('***')).toBe('lab-vm-xxxx');
  });
});

describe('buildLabVmInstallInput', () => {
  it('asks for the VM under the name given, with the image as its template and each tag once', () => {
    // Act
    const input = buildLabVmInstallInput(vm, {
      name: ' Training DVWA ',
      provider: 'Azure',
      asset_tags: ['picked', 'lab', 'picked'],
    });

    // Assert
    expect(input).toEqual({
      lab_vm_name: 'Training DVWA',
      lab_vm_description: vm.description,
      lab_vm_provider: 'Azure',
      lab_vm_template: vm.id,
      lab_vm_tag_ids: ['picked', 'lab'],
    });
  });

  it('keeps Filigran, the default, as the provider label', () => {
    // Act
    const input = buildLabVmInstallInput(vm, {
      name: vm.name,
      provider: DEFAULT_LAB_VM_PROVIDER,
      asset_tags: [],
    });

    // Assert
    expect(input.lab_vm_provider).toBe('Filigran');
  });
});
