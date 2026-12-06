import { describe, expect, it } from 'vitest';

import {
  LAB_VM_CATEGORY,
  LAB_VM_PLATFORMS,
  LAB_VM_PROVIDER,
  LAB_VMS,
  labVmFacetCounts,
  searchLabVms,
} from '../../../../../admin/components/assets/vms/labVmCatalog';
import { type SearchPaginationInput } from '../../../../../utils/api-types';

const input = (overrides: Partial<SearchPaginationInput> = {}): SearchPaginationInput => ({
  page: 0,
  size: 20,
  ...overrides,
});

const filter = (key: string, values: string[]) => ({
  filterGroup: {
    mode: 'and' as const,
    filters: [{
      id: `${key}-filter`,
      key,
      operator: 'eq' as const,
      values,
      mode: 'or' as const,
    }],
  },
});

describe('labVmCatalog', () => {
  describe('searchLabVms', () => {
    it('given a CVE as text search, should return the VMs carrying it', async () => {
      // Arrange
      const search = input({ textSearch: 'CVE-2021-44228' });

      // Act
      const { data } = await searchLabVms(LAB_VMS, search);

      // Assert
      expect(data.content.map(vm => vm.id)).toEqual(['vulhub-log4shell']);
      expect(data.totalElements).toBe(1);
    });

    it('given a platform filter, should keep only the VMs running on it', async () => {
      // Arrange
      const search = input(filter(LAB_VM_PLATFORMS, ['Windows']));

      // Act
      const { data } = await searchLabVms(LAB_VMS, search);

      // Assert
      expect(data.content.length).toBeGreaterThan(0);
      expect(data.content.every(vm => vm.platforms.includes('Windows'))).toBe(true);
    });

    it('given a provider filter, should keep only the installed VMs running there', async () => {
      // Arrange
      const installed = [
        {
          ...LAB_VMS[0],
          provider: 'Azure' as const,
        },
        {
          ...LAB_VMS[1],
          provider: 'AWS' as const,
        },
        LAB_VMS[2],
      ];
      const search = input(filter(LAB_VM_PROVIDER, ['Azure']));

      // Act
      const { data } = await searchLabVms(installed, search);

      // Assert
      expect(data.content.map(vm => vm.id)).toEqual([LAB_VMS[0].id]);
    });
  });

  describe('labVmFacetCounts', () => {
    it('given a category filter, should count the categories without it and the platforms with it', async () => {
      // Arrange
      const search = input(filter(LAB_VM_CATEGORY, ['CVE lab']));

      // Act
      const counts = await labVmFacetCounts(LAB_VMS, search);

      // Assert
      expect(counts[LAB_VM_CATEGORY]['Web application']).toBe(LAB_VMS.filter(vm => vm.category === 'Web application').length);
      expect(counts[LAB_VM_PLATFORMS].Windows).toBeUndefined();
      expect(counts[LAB_VM_PLATFORMS].Linux).toBe(LAB_VMS.filter(vm => vm.category === 'CVE lab').length);
    });

    it('given installed VMs, should count them by provider and leave out the ones without', async () => {
      // Arrange
      const installed = [
        {
          ...LAB_VMS[0],
          provider: 'Azure' as const,
        },
        {
          ...LAB_VMS[1],
          provider: 'Azure' as const,
        },
        LAB_VMS[2],
      ];

      // Act
      const counts = await labVmFacetCounts(installed, input());

      // Assert
      expect(counts[LAB_VM_PROVIDER]).toEqual({ Azure: 2 });
    });
  });
});
