import { Button } from '@filigran/design-system';
import { zodResolver } from '@hookform/resolvers/zod';
import { Stack } from '@mui/material';
import { useMemo } from 'react';
import { FormProvider, useForm } from 'react-hook-form';
import { z } from 'zod';

import TextFieldController from '../../../components/fields/TextFieldController';
import { useFormatter } from '../../../components/i18n';
import { isReferentialError } from '../../../utils/Action';
import { type LoginUserInput } from '../../../utils/api-types';
import { zodImplement } from '../../../utils/Zod';

export type LoginFormValues = Omit<LoginUserInput, 'tenantId'>;

interface LoginFormProps {
  onSubmit: (values: LoginFormValues) => void | Promise<unknown>;
  onResetPassword: () => void;
}

// Login form aligned with OpenCTI's LoginForm: login + password fields, then
// a row with the "I forgot my password" text action on the left and the
// primary "Sign in" button on the right.
const LoginForm = ({ onSubmit, onResetPassword }: LoginFormProps) => {
  const { t } = useFormatter();

  const schema = useMemo(() => zodImplement<LoginFormValues>().with({
    login: z.string().min(1, { message: t('This field is required.') }),
    password: z.string().min(1, { message: t('This field is required.') }),
  }), [t]);

  const methods = useForm<LoginFormValues>({
    mode: 'onTouched',
    resolver: zodResolver(schema),
    defaultValues: {
      login: '',
      password: '',
    },
  });
  const { handleSubmit, setError, formState: { isDirty, isSubmitting } } = methods;

  // A refused login resolves with the API error bag, which names the login field `username`
  const submit = (values: LoginFormValues) => Promise.resolve(onSubmit(values)).then((result) => {
    if (!isReferentialError(result)) {
      return;
    }
    const message = (result as Record<string, unknown>).username;
    if (typeof message === 'string') {
      setError('login', { message: t(message) });
    }
  });

  return (
    <FormProvider {...methods}>
      <form noValidate onSubmit={handleSubmit(submit)}>
        <TextFieldController
          required
          name="login"
          type="text"
          label={t('Login')}
        />
        <TextFieldController
          required
          name="password"
          type="password"
          label={t('Password')}
          style={{ marginTop: 16 }}
        />
        <Stack
          direction="row"
          sx={{
            mt: 3,
            alignItems: 'center',
            justifyContent: 'space-between',
          }}
        >
          <Button type="button" priority="tertiary" onClick={onResetPassword} style={{ marginLeft: -1 }}>
            {t('I forgot my password')}
          </Button>
          <Button type="submit" disabled={!isDirty || isSubmitting}>
            {t('Sign in')}
          </Button>
        </Stack>
      </form>
    </FormProvider>
  );
};

export default LoginForm;
