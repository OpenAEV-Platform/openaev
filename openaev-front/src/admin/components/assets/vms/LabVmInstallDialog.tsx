import { Button, Text } from '@filigran/design-system';
import { zodResolver } from '@hookform/resolvers/zod';
import { type FunctionComponent } from 'react';
import { Controller, FormProvider, type Resolver, useForm, useWatch } from 'react-hook-form';
import { z } from 'zod';

import Dialog from '../../../../components/common/dialog/Dialog';
import SelectFieldController, { createItems } from '../../../../components/fields/SelectFieldController';
import TagField from '../../../../components/fields/TagField';
import TextFieldController from '../../../../components/fields/TextFieldController';
import TextFieldFds from '../../../../components/fields/TextFieldFds';
import { useFormatter } from '../../../../components/i18n';
import { DEFAULT_LAB_VM_PROVIDER, LAB_VM_PROVIDERS, type LabVm } from './labVmCatalog';
import { LAB_VM_ARCH, labVmHostname, type LabVmInstallValues, labVmPlatform } from './labVmEndpoint';
import useLabTag from './useLabTag';

interface Props {
  vm: LabVm;
  onClose: () => void;
  // Rejects when the install fails: the dialog then stays open, the error is already shown.
  onInstall: (values: LabVmInstallValues) => Promise<void>;
}

// A value the install will register, taken from the VM image: shown, not editable.
const ReadOnlyField: FunctionComponent<{
  label: string;
  value: string;
  multiline?: boolean;
  disabled?: boolean;
}> = ({ label, value, multiline = false, disabled = false }) => (
  <TextFieldFds label={label} value={value} disabled={disabled} readOnly multiline={multiline} rows={multiline ? 3 : undefined} />
);

// The hostname follows the name the person types.
const HostnameField: FunctionComponent<{ fallback: string }> = ({ fallback }) => {
  const { t } = useFormatter();
  const name = useWatch<LabVmInstallValues, 'name'>({ name: 'name' });
  return <ReadOnlyField label={t('Hostname')} value={labVmHostname(name ?? '', fallback)} />;
};

const LabVmInstallDialog: FunctionComponent<Props> = ({ vm, onClose, onInstall }) => {
  const { t } = useFormatter();

  const schema = z.object({
    name: z.string().trim().min(1, t('Should not be empty')),
    provider: z.enum(LAB_VM_PROVIDERS, { error: t('Select a provider') }),
    asset_tags: z.string().array(),
  });

  // Every lab VM carries the lab tag: it is always in the field and cannot be removed.
  const labTagId = useLabTag();
  const withLabTag = (tagIds: string[]) => (labTagId ? [...new Set([labTagId, ...tagIds])] : tagIds);

  const methods = useForm<LabVmInstallValues>({
    mode: 'onTouched',
    resolver: zodResolver(schema) as Resolver<LabVmInstallValues>,
    defaultValues: {
      name: vm.name,
      provider: DEFAULT_LAB_VM_PROVIDER,
      asset_tags: [],
    },
  });
  const { handleSubmit, control, formState: { isSubmitting } } = methods;

  const submit = handleSubmit(async (values) => {
    try {
      await onInstall({
        ...values,
        asset_tags: withLabTag(values.asset_tags),
      });
    } catch {
      // Keep the values so the person can retry; the error is already shown.
    }
  });

  const handleClose = () => {
    if (isSubmitting) return;
    onClose();
  };

  return (
    <Dialog open handleClose={handleClose} title={t('Install {name}', { name: vm.name })} maxWidth="sm" showCloseIcon={!isSubmitting}>
      <FormProvider {...methods}>
        <form
          noValidate
          onSubmit={(e) => {
            e.preventDefault();
            e.stopPropagation();
            submit(e);
          }}
        >
          <div style={{
            display: 'flex',
            flexDirection: 'column',
            gap: 16,
            marginTop: 8,
          }}
          >
            <TextFieldController name="name" label={t('Name')} required disabled={isSubmitting} />
            <SelectFieldController
              name="provider"
              label={t('Provider')}
              items={createItems(LAB_VM_PROVIDERS)}
              fullWidth
              required
              disabled={isSubmitting}
            />
            <Controller
              name="asset_tags"
              control={control}
              render={({ field: { value, onChange } }) => (
                <TagField
                  label={t('Tags')}
                  fieldValue={withLabTag(value ?? [])}
                  fieldOnChange={tagIds => onChange(withLabTag(tagIds))}
                  helperText={t('The lab tag is always applied.')}
                  disabled={isSubmitting}
                />
              )}
            />
            <Text variant="content-base" className="text-default-secondary">
              {t('Registered with the VM, as the image defines it.')}
            </Text>
            <div style={{
              display: 'grid',
              gridTemplateColumns: 'repeat(2, minmax(0, 1fr))',
              gap: 16,
            }}
            >
              <ReadOnlyField label={t('Operating system')} value={labVmPlatform(vm)} disabled />
              <ReadOnlyField label={t('Architecture')} value={LAB_VM_ARCH} disabled />
              <ReadOnlyField label={t('Category')} value={t(vm.category)} disabled />
              <ReadOnlyField label={t('VMs')} value={String(vm.vms)} />
              <ReadOnlyField label={t('Source')} value={vm.source} disabled />
              <HostnameField fallback={vm.id} />
            </div>
            {vm.cves.length > 0 && <ReadOnlyField label={t('Vulnerabilities')} value={vm.cves.join(', ')} />}
            <ReadOnlyField label={t('Description')} value={vm.description} multiline />
            <div style={{
              display: 'flex',
              justifyContent: 'flex-end',
              gap: 16,
            }}
            >
              <Button type="button" priority="secondary" onClick={handleClose} disabled={isSubmitting}>
                {t('Close')}
              </Button>
              <Button type="submit" loading={isSubmitting} disabled={!labTagId}>
                {t('Install')}
              </Button>
            </div>
          </div>
        </form>
      </FormProvider>
    </Dialog>
  );
};

export default LabVmInstallDialog;
