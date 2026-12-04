import { Button, Paper } from '@filigran/design-system';
import { zodResolver } from '@hookform/resolvers/zod';
import { useMemo, useState } from 'react';
import { FormProvider, useForm } from 'react-hook-form';
import { z } from 'zod';

import { askReset, resetPassword, validateResetToken } from '../../../actions/Application';
import TextFieldController from '../../../components/fields/TextFieldController';
import { useFormatter } from '../../../components/i18n';
import { isReferentialError } from '../../../utils/Action';
import { type ChangePasswordInput, type ResetUserInput } from '../../../utils/api-types';
import { useAppDispatch } from '../../../utils/hooks';
import { zodImplement } from '../../../utils/Zod';

type AskResetValues = Pick<ResetUserInput, 'login'>;

interface ValidateTokenValues { code: string }

const STEP_ASK_RESET = 'ask';
const STEP_VALIDATE_TOKEN = 'validate';
const STEP_RESET_PASSWORD = 'reset';

interface Props { onCancel: () => void }

const Reset = ({ onCancel }: Props) => {
  const { t, locale } = useFormatter();
  const dispatch = useAppDispatch();
  const [step, setStep] = useState(STEP_ASK_RESET);
  const [token, setToken] = useState<string>();

  const { askSchema, tokenSchema, passwordSchema } = useMemo(() => {
    const required = z.string().min(1, { message: t('This field is required.') });
    return {
      askSchema: zodImplement<AskResetValues>().with({ login: required }),
      tokenSchema: zodImplement<ValidateTokenValues>().with({ code: required }),
      passwordSchema: zodImplement<ChangePasswordInput>().with({
        password: required,
        password_validation: required,
      }),
    };
  }, [t]);

  const askForm = useForm<AskResetValues>({
    mode: 'onTouched',
    resolver: zodResolver(askSchema),
    defaultValues: { login: '' },
  });
  const tokenForm = useForm<ValidateTokenValues>({
    mode: 'onTouched',
    resolver: zodResolver(tokenSchema),
    defaultValues: { code: '' },
  });
  const passwordForm = useForm<ChangePasswordInput>({
    mode: 'onTouched',
    resolver: zodResolver(passwordSchema),
    defaultValues: {
      password: '',
      password_validation: '',
    },
  });

  const onSubmitAskToken = (data: AskResetValues) => dispatch(askReset(data.login, locale)).then(() => {
    setStep(STEP_VALIDATE_TOKEN);
  });
  const onSubmitValidateToken = (data: ValidateTokenValues) => dispatch(validateResetToken(data.code)).then((response: unknown) => {
    if (response) {
      setToken(data.code);
      setStep(STEP_RESET_PASSWORD);
    }
  });
  // A refused reset resolves with the API error bag, whose field errors go under their field
  const onSubmitValidatePassword = (data: ChangePasswordInput) => dispatch(resetPassword(token ?? '', data)).then((result: unknown) => {
    if (!isReferentialError(result)) {
      return;
    }
    const errors = result as Record<string, unknown>;
    (['password', 'password_validation'] as const).forEach((field) => {
      const message = errors[field];
      if (typeof message === 'string') {
        passwordForm.setError(field, { message: t(message) });
      }
    });
  });
  const onGoToValidateToken = () => setStep(STEP_VALIDATE_TOKEN);

  return (
    <div style={{
      textAlign: 'center',
      margin: '0 auto',
      width: 400,
    }}
    >
      <Paper padding={0}>
        <div style={{ padding: 15 }}>
          {step === STEP_ASK_RESET && (
            <FormProvider {...askForm}>
              <form noValidate onSubmit={askForm.handleSubmit(onSubmitAskToken)}>
                <TextFieldController
                  required
                  name="login"
                  type="text"
                  label={t('Email address')}
                  style={{ marginTop: 5 }}
                />
                <div style={{
                  marginTop: 30,
                  display: 'flex',
                  gap: 10,
                  justifyContent: 'center',
                }}
                >
                  <Button type="submit" disabled={!askForm.formState.isDirty || askForm.formState.isSubmitting}>
                    {t('Send reset code')}
                  </Button>
                  <Button priority="secondary" type="button" onClick={onGoToValidateToken}>
                    {t('I already have a code')}
                  </Button>
                </div>
              </form>
            </FormProvider>
          )}
          {step === STEP_VALIDATE_TOKEN && (
            <FormProvider {...tokenForm}>
              <form noValidate onSubmit={tokenForm.handleSubmit(onSubmitValidateToken)}>
                <TextFieldController
                  required
                  name="code"
                  type="text"
                  label={t('Enter code')}
                  style={{ marginTop: 5 }}
                />
                <Button type="submit" disabled={!tokenForm.formState.isDirty || tokenForm.formState.isSubmitting} style={{ marginTop: 30 }}>
                  {t('Continue')}
                </Button>
              </form>
            </FormProvider>
          )}
          {step === STEP_RESET_PASSWORD && (
            <FormProvider {...passwordForm}>
              <form noValidate onSubmit={passwordForm.handleSubmit(onSubmitValidatePassword)}>
                <TextFieldController
                  required
                  name="password"
                  type="password"
                  label={t('Password')}
                  style={{ marginTop: 5 }}
                />
                <TextFieldController
                  required
                  name="password_validation"
                  type="password"
                  label={t('Password validation')}
                  style={{ marginTop: 5 }}
                />
                <Button type="submit" disabled={!passwordForm.formState.isDirty || passwordForm.formState.isSubmitting} style={{ marginTop: 30 }}>
                  {t('Change your password')}
                </Button>
              </form>
            </FormProvider>
          )}
          <div style={{
            marginTop: 10,
            cursor: 'pointer',
          }}
          >
            <a onClick={() => onCancel()}>{t('Back to login')}</a>
          </div>
        </div>
      </Paper>
    </div>
  );
};

export default Reset;
