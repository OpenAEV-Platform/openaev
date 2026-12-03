import { Button } from '@filigran/design-system';
import { zodResolver } from '@hookform/resolvers/zod';
import { useTheme } from '@mui/material/styles';
import { type FunctionComponent, type SyntheticEvent, useEffect, useMemo } from 'react';
import { FormProvider, useForm } from 'react-hook-form';
import { z } from 'zod';

import CountryFieldController from '../../../components/fields/CountryFieldController';
import OrganizationFieldController from '../../../components/fields/OrganizationFieldController';
import PhoneFieldController from '../../../components/fields/PhoneFieldController';
import TextFieldController from '../../../components/fields/TextFieldController';
import { useFormatter } from '../../../components/i18n';
import type { UpdateProfileInput, UpdateUserInfoInput, User } from '../../../utils/api-types';
import { optionalText, PHONE_REGEX, zodImplement } from '../../../utils/Zod';

export type ProfileFormInput = Pick<
  UpdateProfileInput,
  'user_firstname' | 'user_lastname' | 'user_organization' | 'user_country'
> & UpdateUserInfoInput;

interface ProfileFormProps {
  onSubmit: (data: ProfileFormInput) => void;
  initialValues: User;
}

const ProfileForm: FunctionComponent<ProfileFormProps> = ({
  onSubmit,
  initialValues,
}) => {
  const { t } = useFormatter();
  const theme = useTheme();

  const defaultValues: ProfileFormInput = useMemo(() => ({
    user_firstname: initialValues.user_firstname ?? '',
    user_lastname: initialValues.user_lastname ?? '',
    user_organization: initialValues.user_organization ?? '',
    user_country: initialValues.user_country ?? '',
    user_phone: initialValues.user_phone ?? '',
    user_phone2: initialValues.user_phone2 ?? '',
    user_pgp_key: initialValues.user_pgp_key ?? '',
  }), [initialValues]);

  // Only a number the user typed must carry a dial code: a number saved before the dial code
  // picker (e.g. "0612345678") stays valid, so it does not block a change of name or country.
  // An empty value is sent as absent, so the API stores null rather than ''.
  const schema = useMemo(() => {
    const phone = (savedNumber: string | undefined) => optionalText().refine(
      value => !value || value === savedNumber || PHONE_REGEX.test(value),
      { error: t('Pick a dial code and use digits only') },
    );
    return zodImplement<ProfileFormInput>().with({
      user_firstname: z.string().min(1, { message: t('Should not be empty') }),
      user_lastname: z.string().min(1, { message: t('Should not be empty') }),
      user_organization: z.string().optional(),
      user_country: z.string().optional(),
      user_phone: phone(defaultValues.user_phone),
      user_phone2: phone(defaultValues.user_phone2),
      user_pgp_key: optionalText(),
    });
  }, [t, defaultValues.user_phone, defaultValues.user_phone2]);

  const methods = useForm<ProfileFormInput>({
    mode: 'onTouched',
    resolver: zodResolver(schema),
    defaultValues,
  });

  const {
    handleSubmit,
    formState: {
      isSubmitting,
      isDirty,
    },
    reset,
  } = methods;

  const handleSubmitWithoutPropagation = (e: SyntheticEvent) => {
    e.preventDefault();
    e.stopPropagation();
    handleSubmit(onSubmit)(e);
  };

  // keepDirtyValues so that a refresh triggered by another form of the page does not discard
  // the values currently being edited here.
  useEffect(() => {
    reset(defaultValues, { keepDirtyValues: true });
  }, [defaultValues, reset]);

  return (
    <FormProvider {...methods}>
      <form
        noValidate
        id="profileForm"
        onSubmit={handleSubmitWithoutPropagation}
        style={{
          display: 'flex',
          flexDirection: 'column',
          minHeight: '100%',
          gap: theme.spacing(2.5),
        }}
      >
        <TextFieldController required name="user_firstname" label={t('Firstname')} />
        <TextFieldController required name="user_lastname" label={t('Lastname')} />
        <OrganizationFieldController name="user_organization" label={t('Organization')} />
        <CountryFieldController name="user_country" label={t('Country')} />
        <PhoneFieldController name="user_phone" label={t('Phone number (mobile)')} countryFieldName="user_country" />
        <PhoneFieldController name="user_phone2" label={t('Phone number (landline)')} countryFieldName="user_country" />
        <TextFieldController name="user_pgp_key" label={t('PGP public key')} multiline rows={5} />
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

export default ProfileForm;
