import { Button, Chip, Tooltip, TooltipContent, TooltipTrigger } from '@filigran/design-system';
import { type FunctionComponent } from 'react';

import MarketplaceCard from '../../../../components/common/marketplace/card/MarketplaceCard';
import MarketplaceCardMeta from '../../../../components/common/marketplace/card/MarketplaceCardMeta';
import { useFormatter } from '../../../../components/i18n';
import { type LabVm } from './labVmCatalog';
import LabVmCategoryIcon from './LabVmCategoryIcon';

interface Props {
  vm: LabVm;
  installed: boolean;
  // VMs left in the tenant's quota.
  left: number;
  // The VM is being removed: its endpoint is deleted first.
  removing?: boolean;
  onInstall: () => void;
  onRemove: () => void;
}

const LabVmCard: FunctionComponent<Props> = ({ vm, installed, left, removing = false, onInstall, onRemove }) => {
  const { t } = useFormatter();
  const fits = vm.vms <= left;
  const chips = [...vm.cves, ...(vm.tags ?? [])];

  // An installed VM is being created (its agent has not registered yet), has failed, or runs.
  const installedStatus = () => {
    if (vm.installStatus === 'installing') return <Chip label={t('Installing…')} severity="neutral" />;
    if (vm.installStatus === 'failed') {
      return (
        <Tooltip>
          <TooltipTrigger asChild>
            <span><Chip label={t('Failed')} severity="high" /></span>
          </TooltipTrigger>
          <TooltipContent>{vm.installError ?? t('Failed')}</TooltipContent>
        </Tooltip>
      );
    }
    return <Chip label={t('Installed')} severity="low" />;
  };

  const install = fits
    ? <Button size="sm" onClick={onInstall}>{t('Install')}</Button>
    : (
        <Tooltip>
          <TooltipTrigger asChild>
            <span>
              <Button size="sm" disabled>{t('Install')}</Button>
            </span>
          </TooltipTrigger>
          <TooltipContent>
            {t('Needs {needed} lab VMs, {left} left in your quota', {
              needed: String(vm.vms),
              left: String(left),
            })}
          </TooltipContent>
        </Tooltip>
      );

  return (
    <MarketplaceCard
      testId="lab-vm-card"
      icon={<LabVmCategoryIcon category={vm.category} />}
      overline={t(vm.category)}
      title={vm.name}
      subtitle={`${t('by')} ${vm.author}`}
      description={vm.description}
      chips={chips.length > 0 ? chips.map(chip => <Chip key={chip} label={chip} />) : undefined}
      info={[
        {
          label: t('VMs'),
          value: String(vm.vms),
        },
        {
          label: t('Source'),
          value: vm.source,
        },
        ...(vm.provider
          ? [{
              label: t('Provider'),
              value: vm.provider,
            }]
          : []),
      ]}
      footerStart={<MarketplaceCardMeta platforms={vm.platforms} status={installed ? installedStatus() : undefined} />}
      action={installed
        ? <Button size="sm" priority="secondary" loading={removing} disabled={vm.installStatus === 'installing'} onClick={onRemove}>{t('Remove')}</Button>
        : install}
    />
  );
};

export default LabVmCard;
