import { act, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';

import { LAB_VMS } from '../../../../../admin/components/assets/vms/labVmCatalog';
import useInstalledLabVms from '../../../../../admin/components/assets/vms/useInstalledLabVms';

const JUICE_SHOP = LAB_VMS.find(vm => vm.id === 'owasp-juice-shop')!;

describe('useInstalledLabVms', () => {
  beforeEach(() => {
    localStorage.setItem('openaev:lab-vms:installed', '[]');
  });

  afterEach(() => {
    localStorage.clear();
  });

  it('given_aVmInstalledTwice_should_keepItInAvailableAndListBothInstallsInActive', () => {
    // Arrange
    const { result } = renderHook(() => useInstalledLabVms());

    // Act
    act(() => result.current.install(JUICE_SHOP, {
      provider: 'Lima',
      vmName: 'lab-juice-aaaa',
    }));
    act(() => result.current.install(JUICE_SHOP, {
      provider: 'Lima',
      vmName: 'lab-juice-bbbb',
    }));

    // Assert
    expect(result.current.available).toContainEqual(JUICE_SHOP);
    expect(result.current.active.map(vm => vm.id)).toEqual(['lab-juice-aaaa', 'lab-juice-bbbb']);
    expect(result.current.used).toBe(2);
  });

  it('given_twoInstallsOfAVm_should_removeOnlyTheOneRemoved', () => {
    // Arrange
    const { result } = renderHook(() => useInstalledLabVms());
    act(() => result.current.install(JUICE_SHOP, {
      provider: 'Lima',
      vmName: 'lab-juice-aaaa',
    }));
    act(() => result.current.install(JUICE_SHOP, {
      provider: 'Lima',
      vmName: 'lab-juice-bbbb',
    }));

    // Act
    act(() => result.current.remove(result.current.active[0]));

    // Assert
    expect(result.current.active.map(vm => vm.id)).toEqual(['lab-juice-bbbb']);
    expect(result.current.vmNameOf(result.current.active[0])).toBe('lab-juice-bbbb');
  });
});
