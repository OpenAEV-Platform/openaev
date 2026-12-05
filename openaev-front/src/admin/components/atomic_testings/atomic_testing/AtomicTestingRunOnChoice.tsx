import {
  Checkbox,
  Combobox,
  ComboboxContent,
  ComboboxControls,
  ComboboxField,
  ComboboxInput,
  ComboboxLabel,
  ComboboxTrigger,
  Radio,
  RadioGroup,
  Spinner,
  Text,
} from '@filigran/design-system';
import { Alert } from '@mui/material';
import { useTheme } from '@mui/material/styles';
import { type CSSProperties } from 'react';

import { useFormatter } from '../../../../components/i18n';
import PlatformIcon from '../../../../components/PlatformIcon';
import useCountLabel from '../../../../utils/hooks/useCountLabel';
import { type LabRunChoice, RUN_ON_VALUES } from './useLabRunChoice';

interface Props {
  choice: LabRunChoice;
  payloadPlatforms: string[];
}

// The "Run on" radio group of the launch and relaunch dialog (LAB preview feature).
const AtomicTestingRunOnChoice = ({ choice, payloadPlatforms }: Props) => {
  const { t } = useFormatter();
  const countLabel = useCountLabel();
  const theme = useTheme();

  const cell: CSSProperties = {
    padding: '8px 10px',
    borderTop: `1px solid ${theme.palette.divider}`,
    textAlign: 'left',
    verticalAlign: 'middle',
    whiteSpace: 'nowrap',
  };
  const head: CSSProperties = {
    padding: '8px 10px',
    textAlign: 'left',
    fontWeight: 'normal',
    whiteSpace: 'nowrap',
  };
  const details: CSSProperties = {
    display: 'flex',
    flexDirection: 'column',
    gap: theme.spacing(1),
    paddingLeft: 24,
  };
  const option: CSSProperties = {
    display: 'flex',
    flexDirection: 'column',
    gap: theme.spacing(1),
  };

  const labVms = choice.labVms?.lab_vms ?? [];

  const renderLabVms = () => {
    if (choice.loading) return <Spinner size="sm" />;
    if (choice.labVms === null) return null;
    if (labVms.length === 0) {
      return (
        <Text variant="content-compact" className="text-default-secondary">
          {t('No lab VM matches the platforms of this payload.')}
        </Text>
      );
    }
    return (
      <>
        {payloadPlatforms.length > 0 && (
          <Text variant="content-compact" className="text-default-secondary">
            {t('Lab VMs for the payload platforms: {platforms}', { platforms: payloadPlatforms.join(', ') })}
          </Text>
        )}
        <table style={{
          width: '100%',
          borderCollapse: 'collapse',
          border: `1px solid ${theme.palette.divider}`,
        }}
        >
          <thead>
            <tr>
              <th style={{
                ...head,
                width: 36,
              }}
              />
              <th style={head}><Text variant="content-compact" className="text-default-secondary">{t('Lab VM')}</Text></th>
              <th style={head}><Text variant="content-compact" className="text-default-secondary">{t('Platform')}</Text></th>
              <th style={head}><Text variant="content-compact" className="text-default-secondary">{t('Architecture')}</Text></th>
            </tr>
          </thead>
          <tbody>
            {labVms.map(vm => (
              <tr key={vm.lab_vm_asset_id}>
                <td style={cell}>
                  <Checkbox
                    aria-label={vm.lab_vm_name}
                    checked={choice.pickedVmIds.includes(vm.lab_vm_asset_id)}
                    disabled={vm.lab_vm_busy}
                    onCheckedChange={checked => choice.togglePickedVm(vm.lab_vm_asset_id, checked === true)}
                  />
                </td>
                <td style={cell}>
                  <Text variant="content-base">{vm.lab_vm_name}</Text>
                  {vm.lab_vm_busy && (
                    <Text variant="content-compact" className="text-default-secondary">
                      {t('Used by another run: one run at a time per lab VM')}
                    </Text>
                  )}
                </td>
                <td style={cell}>
                  <span style={{
                    display: 'flex',
                    alignItems: 'center',
                    gap: theme.spacing(1),
                  }}
                  >
                    <PlatformIcon platform={vm.lab_vm_platform} width={18} />
                    <Text variant="content-base">{vm.lab_vm_platform}</Text>
                  </span>
                </td>
                <td style={cell}><Text variant="content-base">{vm.lab_vm_arch}</Text></td>
              </tr>
            ))}
          </tbody>
        </table>
      </>
    );
  };

  const renderDisposable = () => {
    if (choice.loading) return <Spinner size="sm" />;
    if (choice.labVms === null) return null;
    if (choice.unavailableReason) {
      return <Alert severity="error">{choice.unavailableReason}</Alert>;
    }
    if (choice.disposablePlatforms.length === 0) {
      return (
        <Alert severity="error">
          {t('The lab provider runs none of the platforms of this payload.')}
        </Alert>
      );
    }
    const vms = countLabel(choice.disposablePlatforms.length, '1 VM ({platforms}).', '{count} VMs ({platforms}).', { platforms: choice.disposablePlatforms.join(', ') });
    const quota = t('{running} of {max} lab VMs running.', {
      running: String(choice.runningVms),
      max: String(choice.maxVms),
    });
    return (
      <>
        <Text variant="content-compact" className="text-default-secondary">{`${vms} ${quota}`}</Text>
        {choice.quotaExceeded && (
          <Alert severity="error">
            {t('Not enough lab VMs left in the quota: wait for a run in progress to end.')}
          </Alert>
        )}
      </>
    );
  };

  const renderCatalogVm = () => {
    if (choice.catalogVms.length === 0) {
      return (
        <Text variant="content-compact" className="text-default-secondary">
          {t('No available VM of the catalog matches the platforms of this payload.')}
        </Text>
      );
    }
    return (
      <Combobox
        options={choice.catalogVms}
        groupBy={vm => vm.category}
        value={choice.catalogVms.find(vm => vm.id === choice.catalogVmId) ?? null}
        onValueChange={value => choice.setCatalogVmId((value as { id: string } | null)?.id ?? null)}
        getOptionLabel={vm => vm.name}
        isOptionEqualToValue={(vm, value) => vm.id === value.id}
        required
      >
        <ComboboxLabel>{t('VM of the catalog')}</ComboboxLabel>
        <ComboboxField>
          <ComboboxInput />
          <ComboboxControls>
            <ComboboxTrigger />
          </ComboboxControls>
        </ComboboxField>
        <ComboboxContent />
      </Combobox>
    );
  };

  return (
    <RadioGroup
      aria-label={t('Run on')}
      value={choice.runOn}
      onValueChange={(value) => {
        const runOn = RUN_ON_VALUES.find(candidate => candidate === value);
        if (runOn) choice.selectRunOn(runOn);
      }}
      style={{ marginTop: 20 }}
    >
      <Radio value="REAL_ASSETS" label={t('Run on my real assets')} />
      <div style={option}>
        <Radio value="LAB_VMS" label={t('Run on lab VMs')} />
        {choice.runOn === 'LAB_VMS' && <div style={details}>{renderLabVms()}</div>}
      </div>
      <div style={option}>
        <Radio value="DISPOSABLE_VMS" label={t('Disposable dry-run VM')} />
        {choice.runOn === 'DISPOSABLE_VMS' && (
          <div style={details}>
            <Alert severity="warning">
              {t('This option creates the VMs on the spot and deletes them at the end of the run, keeping their endpoint traces.')}
            </Alert>
            {renderCatalogVm()}
            {renderDisposable()}
          </div>
        )}
      </div>
    </RadioGroup>
  );
};

export default AtomicTestingRunOnChoice;
