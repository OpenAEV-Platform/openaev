import { Button, Paper, Tabs, TabsList, TabsTrigger, Text } from '@filigran/design-system';
import { Add } from '@mui/icons-material';
import { useTheme } from '@mui/material/styles';
import { type ReactNode, useState } from 'react';

import Empty from '../../../components/Empty';
import { useFormatter } from '../../../components/i18n';
import ItemSecurityPlatformType from '../../../components/ItemSecurityPlatformType';
import { type MitigationOutput } from '../../../utils/api-types';
import useEnterpriseEdition from '../../../utils/hooks/useEnterpriseEdition';
import { buildTenantApiPath } from '../../../utils/url-helper';
import EEChip from '../common/entreprise_edition/EEChip';
import MitigationCard from './MitigationCard';
import { collectorMitigationsBySource, type Vendor, vendorMitigations } from './mitigationUtils';

export interface MitigationEdition {
  onAdd: (vendorId: string) => void;
  onEdit: (mitigation: MitigationOutput) => void;
  onDelete: (mitigation: MitigationOutput) => void;
  // From an inject result, a template of the action is replaced, never deleted.
  isDeletable: (mitigation: MitigationOutput) => boolean;
}

interface Props {
  mitigations: MitigationOutput[];
  vendors: Vendor[];
  // The detection rule of a vendor written before mitigations existed, shown until it moves to mitigations (#10575).
  renderDetectionRule?: (vendor: Vendor) => ReactNode;
  // Absent when the user cannot change the mitigations.
  edition?: MitigationEdition;
}

type Mode = 'vendor' | 'generic';

const MitigationPanel = ({ mitigations, vendors, renderDetectionRule, edition }: Props) => {
  const { t } = useFormatter();
  const theme = useTheme();
  const { isValidated, openDialog, setEEFeatureDetectedInfo } = useEnterpriseEdition();
  // Without a license only the generic mitigations are open: they come from collectors, nothing is generated.
  const [mode, setMode] = useState<Mode>(isValidated ? 'vendor' : 'generic');
  const [selectedVendorId, setSelectedVendorId] = useState<string>();

  const vendor = vendors.find(candidate => candidate.asset_id === selectedVendorId) ?? vendors[0];
  const sources = collectorMitigationsBySource(mitigations);

  const changeMode = (value: string) => {
    if (value === 'vendor' && !isValidated) {
      setEEFeatureDetectedInfo(t('Vendor-specific mitigations'));
      openDialog();
      return;
    }
    setMode(value as Mode);
  };

  const column = {
    display: 'flex',
    flexDirection: 'column',
    gap: theme.spacing(2),
    minWidth: 0,
  } as const;

  const renderVendorPane = () => {
    if (!vendor) {
      return (
        <Paper padding={24}>
          <Empty message={t('No collector of a security platform is deployed: vendor-specific mitigations need one.')} />
        </Paper>
      );
    }
    const cards = vendorMitigations(mitigations, vendor.asset_id);
    const detectionRule = renderDetectionRule?.(vendor);
    return (
      <div style={column}>
        <div style={{
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'space-between',
          gap: theme.spacing(1),
        }}
        >
          <div style={{
            display: 'flex',
            alignItems: 'center',
            gap: theme.spacing(1),
            minWidth: 0,
          }}
          >
            <Text variant="title-sm" as="h3" style={{ margin: 0 }}>{vendor.asset_name}</Text>
            {vendor.security_platform_type && <ItemSecurityPlatformType type={vendor.security_platform_type} />}
          </div>
          {edition && (
            <Button size="sm" priority="secondary" onClick={() => edition.onAdd(vendor.asset_id)}>
              <Add fontSize="small" />
              {t('Add a mitigation')}
            </Button>
          )}
        </div>
        {detectionRule}
        {cards.map(mitigation => (
          <MitigationCard
            key={mitigation.mitigation_id}
            mitigation={mitigation}
            onEdit={edition && (() => edition.onEdit(mitigation))}
            onDelete={edition?.isDeletable(mitigation) ? () => edition.onDelete(mitigation) : undefined}
          />
        ))}
        {!detectionRule && cards.length === 0 && (
          <Paper padding={24}>
            <Empty message={t('No mitigation for this vendor yet.')} />
          </Paper>
        )}
      </div>
    );
  };

  const renderVendorSpecific = () => (
    <div style={{
      display: 'grid',
      gridTemplateColumns: 'minmax(180px, 220px) minmax(0, 1fr)',
      gap: theme.spacing(2),
      alignItems: 'start',
    }}
    >
      {vendors.length > 0 && (
        <Tabs
          orientation="vertical"
          value={vendor?.asset_id}
          onValueChange={setSelectedVendorId}
          panels="external"
          style={{ display: 'grid' }}
        >
          <TabsList aria-label={t('Vendors')}>
            {vendors.map(candidate => (
              <TabsTrigger
                key={candidate.asset_id}
                value={candidate.asset_id}
                icon={(
                  <img
                    src={buildTenantApiPath(`/api/images/security_platforms/id/${candidate.asset_id}/${theme.palette.mode}`)}
                    alt=""
                    style={{ borderRadius: 'var(--radius-sm)' }}
                  />
                )}
              >
                {candidate.asset_name}
              </TabsTrigger>
            ))}
          </TabsList>
        </Tabs>
      )}
      {renderVendorPane()}
    </div>
  );

  const renderGeneric = () => {
    if (sources.length === 0) {
      return (
        <Paper padding={24}>
          <Empty message={t('No generic mitigation for this action yet. They come from the collectors of Sigma rules and MITRE ATT&CK mitigations.')} />
        </Paper>
      );
    }
    return (
      <div style={column}>
        {sources.map(([source, sourceMitigations]) => (
          <section key={source} style={column}>
            <Text variant="title-sm" as="h3" style={{ margin: 0 }}>{source || t('Collector')}</Text>
            {sourceMitigations.map(mitigation => <MitigationCard key={mitigation.mitigation_id} mitigation={mitigation} />)}
          </section>
        ))}
      </div>
    );
  };

  return (
    <div style={column}>
      <Tabs value={mode} onValueChange={changeMode} panels="external">
        <TabsList aria-label={t('Mitigation')}>
          <TabsTrigger value="vendor">
            {t('Vendor-specific')}
            {!isValidated && <EEChip />}
          </TabsTrigger>
          <TabsTrigger value="generic">{t('Generic')}</TabsTrigger>
        </TabsList>
      </Tabs>
      {mode === 'vendor' ? renderVendorSpecific() : renderGeneric()}
    </div>
  );
};

export default MitigationPanel;
