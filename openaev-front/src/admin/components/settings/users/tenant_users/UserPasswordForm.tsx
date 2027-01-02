import { Text } from '@filigran/design-system';
import { zodResolver } from '@hookform/resolvers/zod';
import { useTheme } from '@mui/material/styles';
import { type FunctionComponent, type SyntheticEvent, useMemo } from 'react';
import { FormProvider, useForm } from 'react-hook-form';
import { z } from 'zod';

import ActionButtons from '../../../../../components/common/ActionButtons';
import SwitchFieldController from '../../../../../components/fields/SwitchFieldController';
import TextFieldController from '../../../../../components/fields/TextFieldController';
import { useFormatter } from '../../../../../components/i18n';
import { type AdminPasswordInput } from '../../../../../utils/api-types';
import { zodImplement } from '../../../../../utils/Zod';

interface UserPasswordFormProps {
  /** The account whose password is set, shown so that the right one is changed. */
  email: string;
  onSubmit: (data: AdminPasswordInput) => Promise<unknown>;
  handleClose: () => void;
}

const UserPasswordForm: FunctionComponent<UserPasswordFormProps> = ({ email, onSubmit, handleClose }) => {
  const { t } = useFormatter();
  const theme = useTheme();

  const schema = useMemo(() => zodImplement<AdminPasswordInput>()
    .with({
      password: z.string().min(1, { message: t('Should not be empty') }),
      password_validation: z.string().min(1, { message: t('Should not be empty') }),
      password_change_required: z.boolean().optional(),
    })
    .refine(data => data.password === data.password_validation, {
      path: ['password_validation'],
      message: t('Passwords do no match'),
    }), [t]);

  const methods = useForm<AdminPasswordInput>({
    mode: 'onTouched',
    resolver: zodResolver(schema),
    defaultValues: {
      password: '',
      password_validation: '',
      password_change_required: true,
    },
  });
  const { isDirty, isSubmitting } = methods.formState;

  const handleSubmitWithoutPropagation = (e: SyntheticEvent) => {
    e.preventDefault();
    e.stopPropagation();
    methods.handleSubmit(onSubmit)(e);
  };

  return (
    <FormProvider {...methods}>
      <form
        noValidate
        id="userPasswordForm"
        onSubmit={handleSubmitWithoutPropagation}
        style={{
          display: 'flex',
          flexDirection: 'column',
          gap: theme.spacing(2),
        }}
      >
        <Text variant="content-base" as="p">{email}</Text>
        <TextFieldController required name="password" type="password" label={t('New password')} />
        <TextFieldController required name="password_validation" type="password" label={t('Confirmation')} />
        <SwitchFieldController name="password_change_required" label={t('Require a password change at next login')} />
        <Text variant="content-base" as="p" className="text-default-secondary">
          {t('The user is signed out of every open session.')}
        </Text>
        <div style={{ alignSelf: 'flex-end' }}>
          <ActionButtons
            onCancel={handleClose}
            cancelLabel={t('Cancel')}
            submitLabel={t('Update')}
            disabled={!isDirty}
            submitting={isSubmitting}
          />
        </div>
      </form>
    </FormProvider>
  );
};

export default UserPasswordForm;
