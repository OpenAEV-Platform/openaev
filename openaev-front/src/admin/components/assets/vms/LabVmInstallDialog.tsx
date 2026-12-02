import { Button } from '@filigran/design-system';
import { zodResolver } from '@hookform/resolvers/zod';
import { Box } from '@mui/material';
import { type FunctionComponent } from 'react';
import { FormProvider, type Resolver, useForm } from 'react-hook-form';
import { z } from 'zod';

import Dialog from '../../../../components/common/dialog/Dialog';
import SelectFieldController, { createItems } from '../../../../components/fields/SelectFieldController';
import TagFieldController from '../../../../components/fields/TagFieldController';
import { useFormatter } from '../../../../components/i18n';
import { type LabVm } from './labVmCatalog';
import { DEFAULT_LAB_VM_PROVIDER, LAB_VM_PROVIDERS, type LabVmInstallValues } from './labVmEndpoint';

interface Props {
  vm: LabVm;
  onClose: () => void;
  // Rejects when the install fails: the dialog then stays open, the error is already shown.
  onInstall: (values: LabVmInstallValues) => Promise<void>;
}

const LabVmInstallDialog: FunctionComponent<Props> = ({ vm, onClose, onInstall }) => {
  const { t } = useFormatter();

  const schema = z.object({
    provider: z.enum(LAB_VM_PROVIDERS, { error: t('Select a provider') }),
    asset_tags: z.string().array(),
  });

  const methods = useForm<LabVmInstallValues>({
    mode: 'onTouched',
    resolver: zodResolver(schema) as Resolver<LabVmInstallValues>,
    defaultValues: {
      provider: DEFAULT_LAB_VM_PROVIDER,
      asset_tags: [],
    },
  });
  const { handleSubmit, formState: { isSubmitting } } = methods;

  const submit = handleSubmit(async (values) => {
    try {
      await onInstall(values);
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
          <Box sx={{
            display: 'flex',
            flexDirection: 'column',
            gap: 2,
            mt: 1,
          }}
          >
            <SelectFieldController
              name="provider"
              label={t('Provider')}
              items={createItems(LAB_VM_PROVIDERS)}
              fullWidth
              required
              disabled={isSubmitting}
            />
            <TagFieldController name="asset_tags" label={t('Tags')} disabled={isSubmitting} />
            <Box sx={{ textAlign: 'right' }}>
              <Button type="button" priority="secondary" onClick={handleClose} disabled={isSubmitting} style={{ marginRight: 16 }}>
                {t('Close')}
              </Button>
              <Button type="submit" loading={isSubmitting}>
                {t('Install')}
              </Button>
            </Box>
          </Box>
        </form>
      </FormProvider>
    </Dialog>
  );
};

export default LabVmInstallDialog;
