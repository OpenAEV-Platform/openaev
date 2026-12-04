import { Button } from '@filigran/design-system';
import { zodResolver } from '@hookform/resolvers/zod';
import { type FunctionComponent, type SyntheticEvent, useMemo } from 'react';
import { FormProvider, useForm } from 'react-hook-form';
import { z } from 'zod';

import ColorPickerFieldController from '../../../../components/fields/ColorPickerFieldController';
import TextFieldController from '../../../../components/fields/TextFieldController';
import { useFormatter } from '../../../../components/i18n';
import { type TagCreateInput } from '../../../../utils/api-types';
import { validHexColor } from '../../../../utils/Colors';
import { applyServerFieldErrors } from '../../../../utils/ServerErrors';
import { zodImplement } from '../../../../utils/Zod';

interface Props {
  /** May return a promise; an error bag it resolves with is shown under the fields it names. */
  onSubmit: (data: TagCreateInput) => unknown;
  handleClose: () => void;
  editing?: boolean;
  initialValues?: Partial<TagCreateInput>;
}

const TagForm: FunctionComponent<Props> = ({
  onSubmit,
  handleClose,
  editing = false,
  initialValues,
}) => {
  const { t } = useFormatter();

  const schema = useMemo(() => zodImplement<TagCreateInput>().with({
    tag_name: z.string().min(1, { message: t('This field is required.') }),
    // The picker also accepts typed text: an invalid color would be stored and then rendered wrong.
    tag_color: z
      .string()
      .min(1, { message: t('This field is required.') })
      .refine(color => !!validHexColor(color), { message: t('Color must be a valid hex value, e.g. #4CAF50') }),
  }), [t]);

  const methods = useForm<TagCreateInput>({
    mode: 'onTouched',
    resolver: zodResolver(schema),
    defaultValues: {
      tag_name: initialValues?.tag_name ?? '',
      tag_color: initialValues?.tag_color ?? '',
    },
  });

  const {
    handleSubmit,
    setError,
    formState: { isDirty, isSubmitting },
  } = methods;

  const submit = async (data: TagCreateInput) => {
    const result = await onSubmit(data);
    applyServerFieldErrors(result, setError, ['tag_name', 'tag_color'], t);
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
      <form id="tagForm" onSubmit={handleSubmitWithoutPropagation}>
        <TextFieldController
          name="tag_name"
          label={t('Value')}
          style={{ marginTop: 10 }}
        />
        <ColorPickerFieldController
          name="tag_color"
          label={t('Color')}
          className="w-full mt-5"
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

export default TagForm;
