import { Button } from '@filigran/design-system';
import { zodResolver } from '@hookform/resolvers/zod';
import { useTheme } from '@mui/material/styles';
import { type FunctionComponent, type SyntheticEvent, useMemo } from 'react';
import { FormProvider, useForm } from 'react-hook-form';
import { z } from 'zod';

import TextFieldController from '../../../components/fields/TextFieldController';
import { useFormatter } from '../../../components/i18n';
import type { UpdateMePasswordInput } from '../../../utils/api-types';
import { zodImplement } from '../../../utils/Zod';

// password_confirmation only lives in the form, it is never sent to the API
export type PasswordFormInput = UpdateMePasswordInput & { password_confirmation: string };

export type PasswordFormErrors = Partial<Record<keyof PasswordFormInput, string>>;

interface PasswordFormProps {
  /** Resolves to true when the password was updated, or to the untranslated reason of each refused field. */
  onSubmit: (data: PasswordFormInput) => Promise<boolean | PasswordFormErrors>;
}

const emptyValues: PasswordFormInput = {
  user_current_password: '',
  user_plain_password: '',
  password_confirmation: '',
};

const PasswordForm: FunctionComponent<PasswordFormProps> = ({ onSubmit }) => {
  const { t } = useFormatter();
  const theme = useTheme();

  const schema = useMemo(() => zodImplement<PasswordFormInput>()
    .with({
      user_current_password: z.string().min(1, { message: t('Should not be empty') }),
      user_plain_password: z.string().min(1, { message: t('Should not be empty') }),
      password_confirmation: z.string().min(1, { message: t('Should not be empty') }),
    })
    .refine(data => data.user_plain_password === data.password_confirmation, {
      path: ['password_confirmation'],
      message: t('Passwords do no match'),
    }), [t]);

  const methods = useForm<PasswordFormInput>({
    mode: 'onTouched',
    resolver: zodResolver(schema),
    defaultValues: emptyValues,
  });

  const {
    handleSubmit,
    reset,
    setError,
    formState: {
      isSubmitting,
      isDirty,
    },
  } = methods;

  // Clear the passwords once saved; keep them on error so the user can fix them.
  const submit = async (data: PasswordFormInput) => {
    const result = await onSubmit(data);
    if (result === true) {
      reset(emptyValues);
    } else if (result) {
      (Object.keys(emptyValues) as (keyof PasswordFormInput)[]).forEach((name) => {
        const reason = result[name];
        if (reason) setError(name, { message: t(reason) });
      });
    }
  };

  const handleSubmitWithoutPropagation = (e: SyntheticEvent) => {
    e.preventDefault();
    e.stopPropagation();
    handleSubmit(submit)(e);
  };

  return (
    <FormProvider {...methods}>
      <form
        noValidate
        id="passwordForm"
        onSubmit={handleSubmitWithoutPropagation}
        style={{
          display: 'flex',
          flexDirection: 'column',
          gap: theme.spacing(2.5),
        }}
      >
        <TextFieldController required name="user_current_password" type="password" label={t('Current password')} />
        <TextFieldController required name="user_plain_password" type="password" label={t('New password')} />
        <TextFieldController required name="password_confirmation" type="password" label={t('Confirmation')} />
        <div style={{
          display: 'flex',
          justifyContent: 'flex-end',
        }}
        >
          <Button type="submit" size="sm" disabled={!isDirty || isSubmitting}>
            {t('Update')}
          </Button>
        </div>
      </form>
    </FormProvider>
  );
};

export default PasswordForm;
