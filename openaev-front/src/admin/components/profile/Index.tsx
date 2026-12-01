import { Button, Paper, Text } from '@filigran/design-system';
import { useTheme } from '@mui/material/styles';
import { FORM_ERROR } from 'final-form';
import { useEffect, useMemo, useRef } from 'react';

import type { UserHelper } from '../../../actions/helper';
import { meTokens, renewToken, updateMeEmail, updateMeInformation, updateMePassword, updateMeProfile } from '../../../actions/users/User';
import { useFormatter } from '../../../components/i18n';
import { useHelper } from '../../../store';
import { type UpdateMeEmailInput, type UpdateProfileInput, type User } from '../../../utils/api-types';
import { useAppDispatch } from '../../../utils/hooks';
import useDataLoader from '../../../utils/hooks/useDataLoader';
import { countryOption } from '../../../utils/Option';
import EmailForm from './EmailForm';
import PasswordForm, { type PasswordFormInput } from './PasswordForm';
import ProfileForm, { type ProfileFormInput } from './ProfileForm';
import UserExperienceForm, { type UserExperienceFormInput } from './UserExperienceForm';
import XtmOneMcpAccess from './XtmOneMcpAccess';

const Index = () => {
  const { t } = useFormatter();
  const theme = useTheme();
  const dispatch = useAppDispatch();
  useDataLoader(() => {
    dispatch(meTokens());
  });
  const { user, tokens } = useHelper((helper: UserHelper) => ({
    user: helper.getMe(),
    tokens: helper.getMeTokens(),
  }));

  // Memoized so that saving one card does not re-create the initial values of the other one,
  // which would reset it and discard the values being edited.
  const userValues: User = useMemo(() => ({
    ...user,
    user_firstname: user.user_firstname ?? '',
    user_lastname: user.user_lastname ?? '',
    user_organization: user.user_organization ?? '',
    user_country: countryOption(user.user_country)?.id ?? '',
    user_phone: user.user_phone ?? '',
    user_phone2: user.user_phone2 ?? '',
    user_pgp_key: user.user_pgp_key ?? '',
  }), [user]);
  const experienceValues: UserExperienceFormInput = useMemo(() => ({
    user_lang: user.user_lang ?? '',
    user_theme: user.user_theme ?? '',
    user_home_dashboard: user.user_home_dashboard ?? '',
  }), [user.user_lang, user.user_theme, user.user_home_dashboard]);

  // putReferential resolves on error too, with the error bag keyed by FORM_ERROR.
  const succeeded = (result: unknown) => !(result && typeof result === 'object' && FORM_ERROR in result);

  // /api/me/profile overwrites every attribute it declares and requires the mandatory ones,
  // so each card completes its payload with the values it does not display. Both cards write it:
  // their saves are queued and completed with the last saved values, so a save sent before the
  // previous one returns cannot restore the values that one replaced.
  const storedProfile: UpdateProfileInput = useMemo(() => ({
    user_firstname: userValues.user_firstname ?? '',
    user_lastname: userValues.user_lastname ?? '',
    user_organization: userValues.user_organization,
    user_country: userValues.user_country,
    ...experienceValues,
  }), [userValues, experienceValues]);
  const savedProfile = useRef(storedProfile);
  useEffect(() => {
    savedProfile.current = storedProfile;
  }, [storedProfile]);
  const profileQueue = useRef<Promise<unknown>>(Promise.resolve());
  const saveProfile = (data: Partial<UpdateProfileInput>, notifySuccess = true) => {
    const save = profileQueue.current.then(async () => {
      const payload = {
        ...savedProfile.current,
        ...data,
      };
      const result = await dispatch(updateMeProfile(payload, notifySuccess));
      if (succeeded(result)) {
        savedProfile.current = payload;
      }
      return result;
    });
    profileQueue.current = save.catch(() => undefined);
    return save;
  };

  const onRenew = (tokenId: string) => dispatch(renewToken(tokenId));
  // The contact fields go to /me/information, only once the identity is saved.
  const onUpdateProfile = async ({
    user_phone,
    user_phone2,
    user_pgp_key,
    ...identity
  }: ProfileFormInput) => {
    const result = await saveProfile(identity, false);
    if (!succeeded(result)) {
      return result;
    }
    return dispatch(updateMeInformation({
      user_phone,
      user_phone2,
      user_pgp_key,
    }));
  };
  const onUpdateExperience = (data: UserExperienceFormInput) => saveProfile(data);
  const onUpdatePassword = (data: PasswordFormInput) => dispatch(
    updateMePassword(data.user_current_password, data.user_plain_password),
  ).then(succeeded);
  const onUpdateEmail = (data: UpdateMeEmailInput) => dispatch(
    updateMeEmail(data.user_current_password, data.user_email),
  ).then(succeeded);

  const userToken = tokens.length > 0 ? tokens[0] : undefined;

  return (
    <div style={{
      width: 900,
      margin: '0 auto',
      display: 'grid',
      // A titled library Paper stretches only in a minmax(0, 1fr) track.
      gridTemplateColumns: 'minmax(0, 1fr)',
      gap: theme.spacing(3),
    }}
    >
      <Paper title={t('Profile')} padding={16}>
        <ProfileForm
          onSubmit={onUpdateProfile}
          initialValues={userValues}
        />
      </Paper>
      <Paper title={t('User Experience')} padding={16}>
        <UserExperienceForm
          onSubmit={onUpdateExperience}
          initialValues={experienceValues}
        />
      </Paper>
      {!user.user_is_external && (
        <>
          <Paper title={t('Password')} padding={16}>
            <PasswordForm onSubmit={onUpdatePassword} />
          </Paper>
          <Paper title={t('Email')} padding={16}>
            <EmailForm onSubmit={onUpdateEmail} email={user.user_email} />
          </Paper>
        </>
      )}
      <Paper title={t('API access')} padding={16}>
        <Text variant="content-base" as="p">
          {t(
            'The OpenAEV API relies on the REST standard. The token must be passed into the HTTP header',
          )}
          {' '}
          <strong>{t('Authorization')}</strong>
          .
        </Text>
        <Text
          variant="content-compact-bold"
          as="h3"
          className="text-default-secondary"
          style={{ margin: `${theme.spacing(2.5)} 0 ${theme.spacing(1.5)}` }}
        >
          {t('Token key')}
        </Text>
        <pre>{userToken?.token_value}</pre>
        <div style={{
          display: 'flex',
          justifyContent: 'flex-end',
        }}
        >
          <Button size="sm" disabled={!userToken} onClick={() => userToken && onRenew(userToken.token_id)}>
            {t('RENEW')}
          </Button>
        </div>
        <Text
          variant="content-compact-bold"
          as="h3"
          className="text-default-secondary"
          style={{ margin: `${theme.spacing(2.5)} 0 ${theme.spacing(1.5)}` }}
        >
          {t('Example')}
        </Text>
        {/* eslint-disable-next-line i18next/no-literal-string */}
        <pre>
          GET /api/exercises
          {/* eslint-disable-next-line i18next/no-literal-string */}
          <br />
          Content-Type: application/json
          {/* eslint-disable-next-line i18next/no-literal-string */}
          <br />
          Authorization: Bearer
          {' '}
          {userToken?.token_value}
        </pre>

        <div style={{
          display: 'flex',
          justifyContent: 'flex-end',
        }}
        >
          <Button asChild size="sm">
            <a href="/swagger-ui/index.html">
              {t('API specifications')}
            </a>
          </Button>
        </div>
      </Paper>
      <XtmOneMcpAccess />
    </div>
  );
};

export default Index;
