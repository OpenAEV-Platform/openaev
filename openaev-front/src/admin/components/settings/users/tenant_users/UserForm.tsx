import { Text } from '@filigran/design-system';
import { zodResolver } from '@hookform/resolvers/zod';
import { ManageAccounts, PersonOutlined } from '@mui/icons-material';
// fds:keep-mui the text-labelled ToggleButtonGroup stays on MUI: the library ButtonGroup items are icon-only (LIBRARY-FEEDBACK #57)
import { ToggleButton, ToggleButtonGroup } from '@mui/material';
import { useTheme } from '@mui/material/styles';
import { type FunctionComponent, type SyntheticEvent, useEffect } from 'react';
import { FormProvider, type Resolver, useForm, useWatch } from 'react-hook-form';
import { z } from 'zod';

import { type UserScope } from '../../../../../actions/users/users-helper';
import ActionButtons from '../../../../../components/common/ActionButtons';
import OrganizationFieldController from '../../../../../components/fields/OrganizationFieldController';
import PhoneFieldController from '../../../../../components/fields/PhoneFieldController';
import SwitchFieldController from '../../../../../components/fields/SwitchFieldController';
import TagFieldController from '../../../../../components/fields/TagFieldController';
import TenantFieldController from '../../../../../components/fields/TenantFieldController';
import TextFieldController from '../../../../../components/fields/TextFieldController';
import { useFormatter } from '../../../../../components/i18n';
import { type UserInput } from '../../../../../utils/api-types';
import useAuth from '../../../../../utils/hooks/useAuth';
import { PHONE_REGEX, zodImplement } from '../../../../../utils/Zod';

interface UserFormValues extends UserInput {
  // Only live in the form, never sent to the API.
  with_initial_password?: boolean;
  password_confirmation?: string;
}

interface UserFormProps {
  onSubmit: (data: UserInput) => Promise<unknown> | void;
  initialValues?: Partial<UserInput>;
  editing: boolean;
  handleClose: () => void;
  scope: UserScope;
  errorMessage?: string | null;
}

const UserForm: FunctionComponent<UserFormProps> = ({
  onSubmit,
  initialValues = {
    user_email: '',
    user_plain_password: '',
    user_firstname: '',
    user_lastname: '',
    user_organization: '',
    user_tags: [],
    user_tenants: [],
    user_phone: '',
    user_phone2: '',
    user_pgp_key: '',
    user_admin: false,
    user_type: 'STANDARD',
  },
  editing,
  handleClose,
  scope,
  errorMessage,
}) => {
  const { t } = useFormatter();
  const theme = useTheme();
  const { me } = useAuth();

  const phoneValidation = z
    .string()
    .refine(
      val => !val || PHONE_REGEX.test(val),
      t('Pick a dial code and use digits only'),
    )
    .optional();

  const schema = zodImplement<UserFormValues>().with({
    user_email: z.email(t('Should be a valid email address')),
    user_plain_password: z.string().optional(),
    user_password_change_required: z.boolean().optional(),
    with_initial_password: z.boolean().optional(),
    password_confirmation: z.string().optional(),
    user_firstname: z.string().optional(),
    user_lastname: z.string().optional(),
    user_organization: z.string().optional(),
    user_tags: z.array(z.string()).optional(),
    user_tenants: z.array(z.string()).optional(),
    user_phone: phoneValidation,
    user_phone2: phoneValidation,
    user_pgp_key: z.string().optional(),
    user_admin: z.boolean().optional(),
    user_type: z.enum(['STANDARD', 'SERVICE']).optional(),
  })
    .refine(data => !data.with_initial_password || !!data.user_plain_password, {
      path: ['user_plain_password'],
      message: t('Should not be empty'),
    })
    .refine(data => !data.with_initial_password || data.user_plain_password === data.password_confirmation, {
      path: ['password_confirmation'],
      message: t('Passwords do no match'),
    });

  const methods = useForm<UserFormValues>({
    mode: 'onTouched',
    resolver: zodResolver(schema) as Resolver<UserFormValues>,
    defaultValues: {
      user_password_change_required: true,
      ...initialValues,
    },
  });

  const { formState: { isSubmitting, isDirty }, setError } = methods;

  // A refusal of the API is shown as any other error of the e-mail field.
  useEffect(() => {
    if (errorMessage) setError('user_email', { message: errorMessage }, { shouldFocus: true });
  }, [errorMessage, setError]);
  const isServiceAccount = useWatch({
    control: methods.control,
    name: 'user_type',
  }) === 'SERVICE';
  const withInitialPassword = useWatch({
    control: methods.control,
    name: 'with_initial_password',
  }) === true;
  const canSetInitialPassword = !editing && !isServiceAccount && me.user_is_platform_administrator === true;

  const selectUserType = (userType: UserInput['user_type']) => {
    methods.setValue('user_type', userType, { shouldDirty: true });
    // A refusal about the account type no longer holds.
    methods.clearErrors('user_email');
    if (userType === 'SERVICE') {
      // These fields are hidden for a service account: nothing typed before must be sent.
      (['user_organization', 'user_phone', 'user_phone2', 'user_pgp_key'] as const)
        .forEach(name => methods.setValue(name, '', { shouldValidate: true }));
      methods.setValue('with_initial_password', false);
    }
  };

  const submit = ({ with_initial_password, password_confirmation: _confirmation, ...data }: UserFormValues) => {
    const { user_plain_password, user_password_change_required, ...profile } = data;
    return onSubmit(with_initial_password
      ? {
          ...profile,
          user_plain_password,
          user_password_change_required,
        }
      : profile);
  };

  const handleSubmitWithoutPropagation = (e: SyntheticEvent) => {
    e.preventDefault();
    e.stopPropagation();
    methods.handleSubmit(submit)(e);
  };

  return (
    <FormProvider {...methods}>
      <form
        noValidate
        id="userForm"
        onSubmit={handleSubmitWithoutPropagation}
        style={{
          display: 'flex',
          flexDirection: 'column',
          gap: theme.spacing(2),
        }}
      >
        <ToggleButtonGroup
          exclusive
          fullWidth
          size="small"
          aria-label={t('Account type')}
          value={isServiceAccount ? 'SERVICE' : 'STANDARD'}
          onChange={(_event, userType: UserInput['user_type'] | null) => userType && selectUserType(userType)}
          disabled={editing}
          // MUI upper-cases button labels by default.
          sx={{
            '& .MuiToggleButton-root': {
              textTransform: 'none',
              gap: 1,
            },
          }}
        >
          <ToggleButton value="STANDARD">
            <PersonOutlined fontSize="small" />
            {t('Standard user')}
          </ToggleButton>
          <ToggleButton value="SERVICE">
            <ManageAccounts fontSize="small" />
            {t('Service account')}
          </ToggleButton>
        </ToggleButtonGroup>
        <TextFieldController
          required
          name="user_email"
          label={t('Email address')}
          disabled={editing}
        />
        <TextFieldController name="user_firstname" label={t('Firstname')} />
        <TextFieldController name="user_lastname" label={t('Lastname')} />
        {scope === 'PLATFORM' && <TenantFieldController name="user_tenants" label={t('Tenants')} />}
        {scope !== 'PLATFORM' && !isServiceAccount && <OrganizationFieldController name="user_organization" label={t('Organization')} />}
        {scope !== 'PLATFORM' && <TagFieldController name="user_tags" label={t('Tags')} />}
        {!isServiceAccount && (
          <>
            <PhoneFieldController name="user_phone" label={t('Phone number (mobile)')} />
            <PhoneFieldController name="user_phone2" label={t('Phone number (landline)')} />
            <TextFieldController name="user_pgp_key" label={t('PGP public key')} multiline rows={5} />
          </>
        )}
        {canSetInitialPassword && (
          <>
            <SwitchFieldController name="with_initial_password" label={t('Set an initial password')} />
            {withInitialPassword
              ? (
                  <>
                    <TextFieldController required name="user_plain_password" type="password" label={t('Password')} />
                    <TextFieldController required name="password_confirmation" type="password" label={t('Confirmation')} />
                    <SwitchFieldController name="user_password_change_required" label={t('Require a password change at next login')} />
                  </>
                )
              : (
                  <Text variant="content-base" as="p" className="text-default-secondary">
                    {t('Without an initial password, the user receives a code by email to choose one.')}
                  </Text>
                )}
          </>
        )}
        <div style={{ alignSelf: 'flex-end' }}>
          <ActionButtons
            onCancel={handleClose}
            cancelLabel={t('Cancel')}
            submitLabel={editing ? t('Update') : t('Create')}
            disabled={!isDirty}
            submitting={isSubmitting}
          />
        </div>
      </form>
    </FormProvider>
  );
};

export default UserForm;
