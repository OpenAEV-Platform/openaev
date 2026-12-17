import { Button } from '@filigran/design-system';
import { zodResolver } from '@hookform/resolvers/zod';
import { useTheme } from '@mui/material/styles';
import { type FunctionComponent, type SyntheticEvent, useEffect, useMemo } from 'react';
import { FormProvider, useForm } from 'react-hook-form';
import { z } from 'zod';

import TextFieldController from '../../../components/fields/TextFieldController';
import { useFormatter } from '../../../components/i18n';
import type { UpdateMeEmailInput } from '../../../utils/api-types';
import { zodImplement } from '../../../utils/Zod';

interface EmailFormProps {
  /** Resolves to true when the email was updated. */
  onSubmit: (data: UpdateMeEmailInput) => Promise<boolean>;
  email: string;
}

const EmailForm: FunctionComponent<EmailFormProps> = ({
  onSubmit,
  email,
}) => {
  const { t } = useFormatter();
  const theme = useTheme();

  const schema = useMemo(() => zodImplement<UpdateMeEmailInput>().with({
    user_email: z.email(t('Should be a valid email address')).min(1, { message: t('Should not be empty') }),
    user_current_password: z.string().min(1, { message: t('Should not be empty') }),
  }), [t]);

  const methods = useForm<UpdateMeEmailInput>({
    mode: 'onTouched',
    resolver: zodResolver(schema),
    defaultValues: {
      user_email: email,
      user_current_password: '',
    },
  });
  const {
    handleSubmit,
    formState: { isValid, isSubmitting },
    reset,
  } = methods;

  useEffect(() => {
    reset({
      user_email: email,
      user_current_password: '',
    });
  }, [email, reset]);

  // Clear the password once saved; keep the values on error so the user can fix them.
  const submit = async (data: UpdateMeEmailInput) => {
    if (await onSubmit(data)) {
      reset({
        user_email: data.user_email,
        user_current_password: '',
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
        id="emailForm"
        onSubmit={handleSubmitWithoutPropagation}
        style={{
          display: 'flex',
          flexDirection: 'column',
          minHeight: '100%',
          gap: theme.spacing(2.5),
        }}
      >
        <TextFieldController required type="password" name="user_current_password" label={t('Current password')} />
        <TextFieldController required name="user_email" label={t('Email')} />
        <div style={{
          display: 'flex',
          justifyContent: 'flex-end',
        }}
        >
          <Button type="submit" size="sm" disabled={!isValid || isSubmitting}>
            {t('Update')}
          </Button>
        </div>
      </form>
    </FormProvider>
  );
};

export default EmailForm;
