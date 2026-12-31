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
import TagFieldController from '../../../../../components/fields/TagFieldController';
import TenantFieldController from '../../../../../components/fields/TenantFieldController';
import TextFieldController from '../../../../../components/fields/TextFieldController';
import { useFormatter } from '../../../../../components/i18n';
import { type UserInput } from '../../../../../utils/api-types';
import { PHONE_REGEX, zodImplement } from '../../../../../utils/Zod';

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

  const phoneValidation = z
    .string()
    .refine(
      val => !val || PHONE_REGEX.test(val),
      t('Pick a dial code and use digits only'),
    )
    .optional();

  const schema = zodImplement<UserInput>().with({
    user_email: z.email(t('Should be a valid email address')),
    user_plain_password: z.string().optional(),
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
  });

  const methods = useForm<UserInput>({
    mode: 'onTouched',
    resolver: zodResolver(schema) as Resolver<UserInput>,
    defaultValues: initialValues,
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

  const selectUserType = (userType: UserInput['user_type']) => {
    methods.setValue('user_type', userType, { shouldDirty: true });
    // A refusal about the account type no longer holds.
    methods.clearErrors('user_email');
    if (userType === 'SERVICE') {
      // These fields are hidden for a service account: nothing typed before must be sent.
      (['user_organization', 'user_phone', 'user_phone2', 'user_pgp_key'] as const)
        .forEach(name => methods.setValue(name, '', { shouldValidate: true }));
    }
  };

  const handleSubmitWithoutPropagation = (e: SyntheticEvent) => {
    e.preventDefault();
    e.stopPropagation();
    methods.handleSubmit(onSubmit)(e);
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
