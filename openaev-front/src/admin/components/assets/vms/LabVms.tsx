import { Button } from '@filigran/design-system';
import { ComputerOutlined } from '@mui/icons-material';
import { useEffect, useRef, useState } from 'react';
import { useLocation } from 'react-router';

import { type LoggedHelper } from '../../../../actions/helper';
import EmptyPlaceholder from '../../../../components/common/EmptyPlaceholder';
import { platformFacetIcon } from '../../../../components/common/facets/facetPlatforms';
import MarketplaceFacetSidebar, { type MarketplaceFacet } from '../../../../components/common/marketplace/filter/MarketplaceFacetSidebar';
import useMarketplaceSearch from '../../../../components/common/marketplace/filter/useMarketplaceSearch';
import MarketplaceBrowser from '../../../../components/common/marketplace/page/MarketplaceBrowser';
import MarketplaceHero from '../../../../components/common/marketplace/page/MarketplaceHero';
import MarketplaceTabs from '../../../../components/common/marketplace/page/MarketplaceTabs';
import MarketplaceSections from '../../../../components/common/marketplace/results/MarketplaceSections';
import PaginationComponentV2 from '../../../../components/common/queryable/pagination/PaginationComponentV2';
import { useFormatter } from '../../../../components/i18n';
import { VMS_BASE_URL } from '../../../../constants/BaseUrls';
import { useHelper } from '../../../../store';
import { type PlatformSettings, type SearchPaginationInput } from '../../../../utils/api-types';
import LabVmCard from './LabVmCard';
import {
  LAB_VM_CATEGORIES,
  LAB_VM_CATEGORY,
  LAB_VM_NAME,
  LAB_VM_PLATFORMS,
  LAB_VM_PROVIDER,
  LAB_VM_PROVIDERS,
  LAB_VM_QUOTA,
  type LabVm,
  labVmFacetCounts,
  searchLabVms,
} from './labVmCatalog';
import LabVmCategoryIcon from './LabVmCategoryIcon';
import { type LabVmInstallValues } from './labVmEndpoint';
import { installLabVmEndpoint, removeLabVmEndpoint } from './labVmInstall';
import LabVmInstallDialog from './LabVmInstallDialog';
import useInstalledLabVms from './useInstalledLabVms';

const FACETS: MarketplaceFacet[] = [
  {
    key: LAB_VM_CATEGORY,
    label: 'Category',
    values: LAB_VM_CATEGORIES,
    icon: category => <LabVmCategoryIcon category={category} />,
  },
  {
    key: LAB_VM_PLATFORMS,
    label: 'Platform',
    values: ['Windows', 'Linux'],
    icon: platformFacetIcon,
  },
];

// A VM that is not installed runs nowhere yet: only the installed ones have a provider to filter on.
const PROVIDER_FACET: MarketplaceFacet = {
  key: LAB_VM_PROVIDER,
  label: 'Provider',
  values: [...LAB_VM_PROVIDERS],
};

// Assets > VMs (hackathon mockup, disposable lab): the vulnerable VMs the tenant's lab runs (Active) and the
// catalog it can install from (Available), within its quota of lab VMs. The catalog is hard-coded and
// searched in the browser; installing registers an endpoint and its agent through the endpoint API (no VM is
// provisioned), then moves the entry to Active.
interface Props { tab: 'active' | 'available' }

const LabVmsTab = ({ tab }: Props) => {
  const { t } = useFormatter();
  const { settings }: { settings: PlatformSettings } = useHelper((helper: LoggedHelper) => ({ settings: helper.getPlatformSettings() }));
  const lab = useInstalledLabVms();
  const [vmToInstall, setVmToInstall] = useState<LabVm | null>(null);
  const [removingId, setRemovingId] = useState<string | null>(null);

  const install = async (vm: LabVm, values: LabVmInstallValues) => {
    const endpointId = await installLabVmEndpoint(vm, values, settings.platform_version ?? 'unknown');
    lab.install(vm, {
      endpointId,
      provider: values.provider,
      name: values.name,
    });
    setVmToInstall(null);
  };

  const remove = async (vm: LabVm) => {
    const endpointId = lab.endpointIdOf(vm);
    setRemovingId(vm.id);
    try {
      if (endpointId) await removeLabVmEndpoint(endpointId);
    } catch {
      // The error is already shown. The mockup's own list stays the reference: the VM leaves it anyway.
    } finally {
      lab.remove(vm);
      setRemovingId(null);
    }
  };

  const items = tab === 'active' ? lab.active : lab.available;
  // The search reads the list of the latest render: an install changes both tabs.
  const itemsRef = useRef<LabVm[]>(items);
  itemsRef.current = items;

  const catalog = useMarketplaceSearch<LabVm>({
    storageKey: `lab-vms-${tab}`,
    defaultSort: {
      property: LAB_VM_NAME,
      direction: 'ASC',
    },
    search: (input: SearchPaginationInput) => searchLabVms(itemsRef.current, input),
    fetchFacetCounts: (input: SearchPaginationInput) => labVmFacetCounts(itemsRef.current, input),
  });
  const { queryableHelpers, searchPaginationInput } = catalog;
  useEffect(() => {
    catalog.reload();
  }, [items]);

  const emptyState = catalog.filtered
    ? (
        <EmptyPlaceholder
          icon={<ComputerOutlined />}
          title={t('No VM matches these filters')}
          action={<Button type="button" priority="secondary" onClick={catalog.resetFilters}>{t('Reset filters')}</Button>}
        />
      )
    : <EmptyPlaceholder icon={<ComputerOutlined />} title={t('No VM installed yet')} />;

  return (
    <>
      <MarketplaceBrowser
        hero={(
          <MarketplaceHero
            title={t('VMs')}
            subtitle={t('Browse and install the vulnerable VMs your disposable lab runs.')}
            stats={[
              {
                id: 'in-use',
                label: t('Lab VMs in use, out of {quota}', { quota: String(LAB_VM_QUOTA) }),
                value: lab.used,
                icon: 'server',
                to: VMS_BASE_URL,
              },
              {
                id: 'not-installed',
                label: t('Not installed'),
                value: lab.available.length,
                icon: 'download',
                to: `${VMS_BASE_URL}/available`,
              },
            ]}
          />
        )}
        tabs={(
          <MarketplaceTabs
            active={tab}
            tabs={[
              {
                value: 'active',
                label: t('Active'),
                to: VMS_BASE_URL,
              },
              {
                value: 'available',
                label: t('Available'),
                to: `${VMS_BASE_URL}/available`,
              },
            ]}
          />
        )}
        sidebar={(
          <MarketplaceFacetSidebar
            facets={tab === 'active' ? [...FACETS, PROVIDER_FACET] : FACETS}
            facetCounts={catalog.facetCounts}
            searchPaginationInput={searchPaginationInput}
            filterHelpers={queryableHelpers.filterHelpers}
          />
        )}
        toolbar={<PaginationComponentV2 {...catalog.pagination} disableFilters />}
      >
        <MarketplaceSections
          items={catalog.items}
          loading={catalog.loadingFirstPage}
          emptyState={emptyState}
          sections={{
            sectionKey: vm => vm.category,
            sectionLabel: category => t(category ?? 'Other'),
            sectionIcon: category => <LabVmCategoryIcon category={category} />,
          }}
          renderItem={vm => (
            <LabVmCard
              key={vm.id}
              vm={vm}
              installed={tab === 'active'}
              left={lab.left}
              removing={removingId === vm.id}
              onInstall={() => setVmToInstall(vm)}
              onRemove={() => remove(vm)}
            />
          )}
        />
      </MarketplaceBrowser>
      {vmToInstall && (
        <LabVmInstallDialog
          vm={vmToInstall}
          onClose={() => setVmToInstall(null)}
          onInstall={values => install(vmToInstall, values)}
        />
      )}
    </>
  );
};

// One search per tab: switching tabs starts from that tab's own filters.
const LabVms = () => {
  const { pathname } = useLocation();
  const tab = pathname.endsWith('/available') ? 'available' : 'active';
  return <LabVmsTab key={tab} tab={tab} />;
};

export default LabVms;
