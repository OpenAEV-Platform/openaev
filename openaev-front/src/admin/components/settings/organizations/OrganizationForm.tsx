import { Button } from '@filigran/design-system';
import { zodResolver } from '@hookform/resolvers/zod';
import { type FunctionComponent, type SyntheticEvent, useMemo } from 'react';
import { FormProvider, useForm } from 'react-hook-form';
import { z } from 'zod';

import TagFieldController from '../../../../components/fields/TagFieldController';
import TextFieldController from '../../../../components/fields/TextFieldController';
import { useFormatter } from '../../../../components/i18n';
import { type OrganizationCreateInput } from '../../../../utils/api-types';
import { applyServerFieldErrors } from '../../../../utils/ServerErrors';
import { zodImplement } from '../../../../utils/Zod';

export type OrganizationInputForm = OrganizationCreateInput;

interface Props {
  initialValues: Partial<OrganizationInputForm>;
  /** May return a promise; an error bag it resolves with is shown under the fields it names. */
  onSubmit: (data: OrganizationInputForm) => unknown;
  handleClose: () => void;
  editing?: boolean;
}

// Settings > Security > Organizations form. Deliberately separated from the
// business-side form (teams/organizations/OrganizationForm) so the admin
// experience can diverge (e.g. tenant-level fields) without coupling.
const OrganizationForm: FunctionComponent<Props> = ({
  initialValues,
  onSubmit,
  handleClose,
  editing = false,
}) => {
  const { t } = useFormatter();

  const schema = useMemo(() => zodImplement<OrganizationInputForm>().with({
    organization_name: z.string().min(1, t('This field is required.')),
    organization_description: z.string().optional(),
    organization_tags: z.string().array().optional(),
  }), [t]);

  const methods = useForm<OrganizationInputForm>({
    mode: 'onTouched',
    resolver: zodResolver(schema),
    defaultValues: {
      organization_name: initialValues.organization_name ?? '',
      // The API sends null for an organization without description
      organization_description: initialValues.organization_description ?? '',
      organization_tags: initialValues.organization_tags ?? [],
    },
  });

  const {
    handleSubmit,
    setError,
    formState: { isDirty, isSubmitting },
  } = methods;

  const submit = async (data: OrganizationInputForm) => {
    // final-form turned an empty text into `undefined`, which the payload then left out
    const result = await onSubmit({
      ...data,
      organization_description: data.organization_description || undefined,
    });
    applyServerFieldErrors(result, setError, ['organization_name', 'organization_description', 'organization_tags'], t);
  };

  // The form is rendered in drawers and dialogs opened from other forms: React bubbles its submit
  // event through the portal to the parent form.
  const handleSubmitWithoutPropagation = (e: SyntheticEvent) => {
    e.preventDefault();
    e.stopPropagation();
    handleSubmit(submit)(e);
  };

  return (
    <FormProvider {...methods}>
      <form noValidate id="organizationForm" onSubmit={handleSubmitWithoutPropagation}>
        <TextFieldController
          name="organization_name"
          label={t('Name')}
        />
        <TextFieldController
          name="organization_description"
          multiline
          rows={2}
          label={t('Description')}
          style={{ marginTop: 20 }}
        />
        <TagFieldController
          name="organization_tags"
          label={t('Tags')}
          style={{ marginTop: 20 }}
        />
        <div style={{
          display: 'flex',
          justifyContent: 'flex-end',
          gap: 10,
          marginTop: 20,
        }}
        >
          <Button type="button" priority="secondary" onClick={handleClose} disabled={isSubmitting}>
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

export default OrganizationForm;
