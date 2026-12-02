import { type AxiosResponse } from 'axios';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { LAB_VMS } from '../../../../../admin/components/assets/vms/labVmCatalog';
import { installLabVmEndpoint, LAB_VM_INSTALL_DELAY } from '../../../../../admin/components/assets/vms/labVmInstall';
import { simpleDelCall, simplePostCall, simplePutCall } from '../../../../../utils/Action';

vi.mock('../../../../../utils/Action', () => ({
  simplePostCall: vi.fn(),
  simplePutCall: vi.fn(),
  simpleDelCall: vi.fn(),
}));

const response = (data: unknown) => ({ data }) as AxiosResponse;

const vm = LAB_VMS.find(item => item.id === 'dvwa')!;
const values = {
  name: 'DVWA',
  provider: 'Filigran' as const,
  asset_tags: ['picked'],
};

describe('installLabVmEndpoint', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.mocked(simplePostCall).mockResolvedValue(response({
      asset_id: 'endpoint-1',
      asset_tags: ['source'],
    }));
    vi.mocked(simplePutCall).mockResolvedValue(response({}));
    vi.mocked(simpleDelCall).mockResolvedValue(response({}));
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.resetAllMocks();
  });

  it('registers the endpoint, completes it, and resolves with its id no sooner than the delay', async () => {
    // Arrange
    let resolved = false;

    // Act
    const install = installLabVmEndpoint(vm, values, '2.4.0').then((id) => {
      resolved = true;
      return id;
    });
    await vi.advanceTimersByTimeAsync(LAB_VM_INSTALL_DELAY - 1);

    // Assert
    expect(resolved).toBe(false);
    await vi.advanceTimersByTimeAsync(1);
    expect(await install).toBe('endpoint-1');
    expect(simplePostCall).toHaveBeenCalledWith('/api/endpoints/register', expect.objectContaining({ asset_name: values.name }));
    expect(simplePutCall).toHaveBeenCalledWith(
      '/api/endpoints/endpoint-1',
      expect.objectContaining({ asset_tags: ['source', 'picked'] }),
      undefined,
      true,
      false,
    );
  });

  it('removes the endpoint when its completion fails, so no half-installed VM stays', async () => {
    // Arrange
    vi.mocked(simplePutCall).mockRejectedValue(new Error('refused'));

    // Act
    const failure = installLabVmEndpoint(vm, values, '2.4.0').then(() => undefined, (error: unknown) => error);
    await vi.advanceTimersByTimeAsync(LAB_VM_INSTALL_DELAY);

    // Assert
    expect(await failure).toEqual(new Error('refused'));
    expect(simpleDelCall).toHaveBeenCalledWith('/api/endpoints/endpoint-1', undefined, false, false);
  });
});
