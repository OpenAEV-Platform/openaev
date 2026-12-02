import { type AxiosResponse } from 'axios';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { LAB_VMS } from '../../../../../admin/components/assets/vms/labVmCatalog';
import { fetchLabVmInstall, LAB_VM_INSTALL_DELAY, removeLabVm, startLabVmInstall } from '../../../../../admin/components/assets/vms/labVmInstall';
import { simpleCall, simpleDelCall, simplePostCall } from '../../../../../utils/Action';

vi.mock('../../../../../utils/Action', () => ({
  simpleCall: vi.fn(),
  simplePostCall: vi.fn(),
  simpleDelCall: vi.fn(),
}));

const response = (data: unknown) => ({ data }) as AxiosResponse;

const vm = LAB_VMS.find(item => item.id === 'dvwa')!;
const values = {
  name: 'DVWA',
  provider: 'Azure' as const,
  asset_tags: ['picked'],
};
const started = {
  lab_vm_install_name: 'lab-dvwa-ab12',
  lab_vm_install_status: 'CREATING',
};

describe('lab VM install', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.mocked(simplePostCall).mockResolvedValue(response(started));
    vi.mocked(simpleCall).mockResolvedValue(response({
      ...started,
      lab_vm_install_status: 'READY',
    }));
    vi.mocked(simpleDelCall).mockResolvedValue(response({}));
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.resetAllMocks();
  });

  it('starts the install on the backend, and resolves with it no sooner than the delay', async () => {
    // Arrange
    let resolved = false;

    // Act
    const install = startLabVmInstall(vm, values).then((output) => {
      resolved = true;
      return output;
    });
    await vi.advanceTimersByTimeAsync(LAB_VM_INSTALL_DELAY - 1);

    // Assert
    expect(resolved).toBe(false);
    await vi.advanceTimersByTimeAsync(1);
    expect(await install).toEqual(started);
    expect(simplePostCall).toHaveBeenCalledWith('/api/lab-vm-installs', expect.objectContaining({
      lab_vm_name: values.name,
      lab_vm_provider: 'Azure',
      lab_vm_tag_ids: ['picked'],
    }));
  });

  it('follows an install quietly, and deletes the VM by its name', async () => {
    // Act
    const install = await fetchLabVmInstall('lab-dvwa-ab12');
    await removeLabVm('lab-dvwa-ab12');

    // Assert
    expect(install.lab_vm_install_status).toBe('READY');
    expect(simpleCall).toHaveBeenCalledWith('/api/lab-vm-installs/lab-dvwa-ab12', undefined, false);
    expect(simpleDelCall).toHaveBeenCalledWith('/api/lab-vm-installs/lab-dvwa-ab12', undefined, true, false);
  });
});
