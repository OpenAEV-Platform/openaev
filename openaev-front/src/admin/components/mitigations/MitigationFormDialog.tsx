import { Button } from '@filigran/design-system';
import { zodResolver } from '@hookform/resolvers/zod';
import { useTheme } from '@mui/material/styles';
import { type SyntheticEvent, useMemo } from 'react';
import { FormProvider, useForm } from 'react-hook-form';
import { z } from 'zod';

import Dialog from '../../../components/common/dialog/Dialog';
import SelectFieldController from '../../../components/fields/SelectFieldController';
import TextFieldController from '../../../components/fields/TextFieldController';
import { useFormatter } from '../../../components/i18n';
import { type MitigationInput, type MitigationOutput } from '../../../utils/api-types';
import { ARCH_OPTIONS } from '../assets/asset-categories';
import { CONTROL_TYPE_LABEL, type ControlType } from './mitigationUtils';

interface Props {
  open: boolean;
  vendorId: string;
  // The mitigation edited; absent to add one.
  mitigation?: MitigationOutput;
  onClose: () => void;
  onSubmit: (input: MitigationInput) => Promise<unknown>;
}

const PLATFORMS = ['Windows', 'Linux', 'MacOS', 'Container', 'Service', 'Generic'] as const;
const PRIVILEGES = ['admin', 'standard'] as const;
// An empty option stands for "any": the mitigation then applies to every environment.
const ANY = '';
const NAME_MAX_LENGTH = 255;
const CONTROL_TYPES = ['DETECTION', 'PREVENTION', 'HARDENING'] as const;

interface FormValues {
  mitigation_name: string;
  mitigation_control_type: ControlType;
  mitigation_description: string;
  mitigation_platform: string;
  mitigation_architecture: string;
  mitigation_privilege: string;
  rule_language: string;
  rule_content: string;
  guidance_summary: string;
  guidance_impact: string;
  guidance_rollback: string;
}

const toFormValues = (mitigation?: MitigationOutput): FormValues => {
  const content = mitigation?.mitigation_content;
  const rule = content?.guidance_rules?.[0];
  return {
    mitigation_name: mitigation?.mitigation_name ?? '',
    mitigation_control_type: mitigation?.mitigation_control_type ?? 'DETECTION',
    mitigation_description: mitigation?.mitigation_description ?? '',
    mitigation_platform: mitigation?.mitigation_platform ?? ANY,
    mitigation_architecture: mitigation?.mitigation_architecture ?? ANY,
    mitigation_privilege: mitigation?.mitigation_privilege ?? ANY,
    rule_language: rule?.rule_language ?? '',
    rule_content: rule?.rule_content ?? '',
    guidance_summary: content?.guidance_summary ?? '',
    guidance_impact: content?.guidance_impact ?? '',
    guidance_rollback: content?.guidance_rollback ?? '',
  };
};

const orUndefined = <T extends string>(value: string) => (value === ANY ? undefined : value as T);

// The update replaces the whole mitigation: what the form does not show (asset, details, OS version, steps,
// prerequisites, references, other rules) is sent back as it is.
const toInput = (values: FormValues, vendorId: string, mitigation?: MitigationOutput): MitigationInput => {
  const content = mitigation?.mitigation_content;
  const otherRules = (content?.guidance_rules ?? []).slice(1);
  const rule = values.rule_content
    ? [{
        rule_language: values.rule_language || undefined,
        rule_content: values.rule_content,
      }]
    : [];
  return {
    mitigation_name: values.mitigation_name,
    mitigation_control_type: values.mitigation_control_type,
    mitigation_security_platform: vendorId,
    mitigation_description: values.mitigation_description || undefined,
    mitigation_platform: orUndefined<NonNullable<MitigationInput['mitigation_platform']>>(values.mitigation_platform),
    mitigation_architecture: orUndefined<NonNullable<MitigationInput['mitigation_architecture']>>(values.mitigation_architecture),
    mitigation_privilege: orUndefined<NonNullable<MitigationInput['mitigation_privilege']>>(values.mitigation_privilege),
    mitigation_os_version: mitigation?.mitigation_os_version,
    mitigation_asset_id: mitigation?.mitigation_asset_id,
    mitigation_details: mitigation?.mitigation_details,
    mitigation_content: {
      ...content,
      guidance_rules: [...rule, ...otherRules],
      guidance_summary: values.guidance_summary || undefined,
      guidance_impact: values.guidance_impact || undefined,
      guidance_rollback: values.guidance_rollback || undefined,
    },
  };
};

const MitigationFormDialog = ({ open, vendorId, mitigation, onClose, onSubmit }: Props) => {
  const { t } = useFormatter();
  const theme = useTheme();

  const schema = useMemo(() => z.object({
    mitigation_name: z.string().trim()
      .min(1, { error: t('Should not be empty') })
      .max(NAME_MAX_LENGTH, { error: t('Should not exceed {max_length} characters', { max_length: NAME_MAX_LENGTH.toString() }) }),
    mitigation_control_type: z.enum(CONTROL_TYPES),
    mitigation_description: z.string(),
    mitigation_platform: z.string(),
    mitigation_architecture: z.string(),
    mitigation_privilege: z.string(),
    rule_language: z.string(),
    rule_content: z.string(),
    guidance_summary: z.string(),
    guidance_impact: z.string(),
    guidance_rollback: z.string(),
  }), [t]);

  const methods = useForm<FormValues>({
    mode: 'onTouched',
    resolver: zodResolver(schema),
    values: toFormValues(mitigation),
  });
  const { handleSubmit, formState: { isSubmitting } } = methods;

  // The dialog opens over the action form: its submit must not reach that form.
  const handleSubmitWithoutPropagation = (event: SyntheticEvent) => {
    event.preventDefault();
    event.stopPropagation();
    handleSubmit(values => onSubmit(toInput(values, vendorId, mitigation)).then(onClose))(event);
  };

  // Hardening is not written by hand: it is only offered to a mitigation that already has it.
  const controlTypeItems = CONTROL_TYPES
    .filter(type => type !== 'HARDENING' || mitigation?.mitigation_control_type === type)
    .map(type => ({
      value: type,
      label: t(CONTROL_TYPE_LABEL[type]),
    }));
  const anyItem = {
    value: ANY,
    label: t('Any'),
  };
  const row = {
    display: 'grid',
    gridTemplateColumns: 'repeat(3, minmax(0, 1fr))',
    gap: theme.spacing(2),
  };

  return (
    <Dialog
      open={open}
      handleClose={onClose}
      title={mitigation ? t('Update the mitigation') : t('Add a mitigation')}
    >
      <FormProvider {...methods}>
        <form
          noValidate
          onSubmit={handleSubmitWithoutPropagation}
          style={{
            display: 'flex',
            flexDirection: 'column',
            gap: theme.spacing(2),
          }}
        >
          <div style={{
            display: 'grid',
            gridTemplateColumns: '2fr 1fr',
            gap: theme.spacing(2),
          }}
          >
            <TextFieldController name="mitigation_name" label={t('Title')} required />
            <SelectFieldController
              name="mitigation_control_type"
              label={t('Control type')}
              items={controlTypeItems}
              required
            />
          </div>
          <TextFieldController name="mitigation_description" label={t('Description')} multiline rows={2} />
          <div style={row}>
            <SelectFieldController
              name="mitigation_platform"
              label={t('Platform')}
              items={[anyItem, ...PLATFORMS.map(platform => ({
                value: platform,
                label: platform,
              }))]}
            />
            <SelectFieldController
              name="mitigation_architecture"
              label={t('Architecture')}
              items={[anyItem, ...ARCH_OPTIONS.map(architecture => ({
                value: architecture,
                label: architecture,
              }))]}
            />
            <SelectFieldController
              name="mitigation_privilege"
              label={t('Privilege')}
              items={[anyItem, ...PRIVILEGES.map(privilege => ({
                value: privilege,
                label: t(privilege === 'admin' ? 'Admin' : 'Standard'),
              }))]}
            />
          </div>
          <TextFieldController name="rule_content" label={t('Rule')} multiline rows={6} />
          <TextFieldController name="rule_language" label={t('Rule language')} />
          <TextFieldController name="guidance_summary" label={t('Summary')} multiline rows={3} />
          <TextFieldController name="guidance_impact" label={t('Impact')} multiline rows={2} />
          <TextFieldController name="guidance_rollback" label={t('Rollback')} multiline rows={2} />
          <div style={{
            display: 'flex',
            justifyContent: 'flex-end',
            gap: theme.spacing(1),
          }}
          >
            <Button priority="secondary" onClick={onClose}>{t('Cancel')}</Button>
            <Button type="submit" disabled={isSubmitting}>{mitigation ? t('Update') : t('Create')}</Button>
          </div>
        </form>
      </FormProvider>
    </Dialog>
  );
};

export default MitigationFormDialog;
