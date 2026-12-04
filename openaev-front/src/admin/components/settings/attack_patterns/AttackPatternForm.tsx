import { Button } from '@filigran/design-system';
import { zodResolver } from '@hookform/resolvers/zod';
import { type FunctionComponent, type SyntheticEvent, useMemo } from 'react';
import { FormProvider, useForm } from 'react-hook-form';
import { z } from 'zod';

import KillChainPhaseFieldController from '../../../../components/fields/KillChainPhaseFieldController';
import TextFieldController from '../../../../components/fields/TextFieldController';
import { useFormatter } from '../../../../components/i18n';
import { type AttackPatternCreateInput } from '../../../../utils/api-types';
import { applyServerFieldErrors } from '../../../../utils/ServerErrors';
import { optionalText, zodImplement } from '../../../../utils/Zod';

interface Props {
  /** May return a promise; an error bag it resolves with is shown under the fields it names. */
  onSubmit: (data: AttackPatternCreateInput) => unknown;
  handleClose: () => void;
  editing?: boolean;
  initialValues?: Partial<AttackPatternCreateInput>;
}

const AttackPatternForm: FunctionComponent<Props> = ({
  onSubmit,
  handleClose,
  editing = false,
  initialValues,
}) => {
  const { t } = useFormatter();

  const schema = useMemo(() => zodImplement<AttackPatternCreateInput>().with({
    attack_pattern_external_id: z.string().min(1, { message: t('This field is required.') }),
    attack_pattern_name: z.string().min(1, { message: t('This field is required.') }),
    attack_pattern_description: optionalText(),
    attack_pattern_kill_chain_phases: z.array(z.string()).optional(),
    // Not edited by this form: kept optional so the compiler still checks the whole input.
    attack_pattern_parent: z.string().optional(),
    attack_pattern_permissions_required: z.array(z.string()).optional(),
    attack_pattern_platforms: z.array(z.string()).optional(),
    attack_pattern_stix_id: z.string().optional(),
  }), [t]);

  const methods = useForm<AttackPatternCreateInput>({
    mode: 'onTouched',
    resolver: zodResolver(schema),
    defaultValues: {
      attack_pattern_external_id: initialValues?.attack_pattern_external_id ?? '',
      attack_pattern_name: initialValues?.attack_pattern_name ?? '',
      attack_pattern_description: initialValues?.attack_pattern_description ?? '',
      attack_pattern_kill_chain_phases: initialValues?.attack_pattern_kill_chain_phases ?? [],
    },
  });

  const {
    handleSubmit,
    setError,
    formState: { isDirty, isSubmitting },
  } = methods;

  const submit = async (data: AttackPatternCreateInput) => {
    const result = await onSubmit(data);
    applyServerFieldErrors(
      result,
      setError,
      ['attack_pattern_external_id', 'attack_pattern_name', 'attack_pattern_description', 'attack_pattern_kill_chain_phases'],
      t,
    );
  };

  // The form is rendered in dialogs and drawers opened from other forms: React bubbles its submit
  // event through the portal to the parent form.
  const handleSubmitWithoutPropagation = (e: SyntheticEvent) => {
    e.preventDefault();
    e.stopPropagation();
    handleSubmit(submit)(e);
  };

  return (
    <FormProvider {...methods}>
      <form id="attackPatternForm" onSubmit={handleSubmitWithoutPropagation}>
        <TextFieldController
          name="attack_pattern_external_id"
          label={t('External ID')}
          style={{ marginTop: 10 }}
        />
        <KillChainPhaseFieldController
          name="attack_pattern_kill_chain_phases"
          label={t('Kill chain phases')}
          style={{ marginTop: 20 }}
        />
        <TextFieldController
          name="attack_pattern_name"
          label={t('Name')}
          style={{ marginTop: 20 }}
        />
        <TextFieldController
          name="attack_pattern_description"
          multiline
          rows={3}
          label={t('Description')}
          style={{ marginTop: 20 }}
        />
        <div style={{
          float: 'right',
          marginTop: 20,
        }}
        >
          <Button type="button" priority="secondary" onClick={handleClose} disabled={isSubmitting} style={{ marginRight: 10 }}>
            {t('Cancel')}
          </Button>
          <Button type="submit" disabled={!isDirty || isSubmitting}>
            {editing ? t('Update') : t('Create')}
          </Button>
        </div>
      </form>
    </FormProvider>
  );
};

export default AttackPatternForm;
