import { Checkbox, Paper } from '@filigran/design-system';
import { Box, Stack, Typography } from '@mui/material';
import { useEffect, useState } from 'react';
import Markdown from 'react-markdown';
import { useNavigate, useSearchParams } from 'react-router';

import { askToken, checkKerberos } from '../../../actions/Application';
import { type LoggedHelper } from '../../../actions/helper';
import { useFormatter } from '../../../components/i18n';
import { useHelper } from '../../../store';
import { useAppDispatch } from '../../../utils/hooks';
import { isNotEmptyField } from '../../../utils/utils';
import LoginError from './LoginError';
import LoginForm from './LoginForm';
import LoginLayout from './LoginLayout';
import LoginSSOButton from './LoginSSOButton';
import Reset from './Reset';

/**
 * Login page aligned with OpenCTI: split-screen layout (form column +
 * themable aside), 500px content stack with consent / login message / form
 * card, and SSO buttons in a centered row below the card.
 */
const Login = () => {
  const { t } = useFormatter();
  const dispatch = useAppDispatch();
  const { settings } = useHelper((helper: LoggedHelper) => {
    return { settings: helper.getPlatformSettings() };
  });

  const {
    auth_openid_enable: isOpenId,
    auth_saml2_enable: isSaml2,
    auth_local_enable: isLocal,
  } = settings;
  const {
    platform_openid_providers: openidProviders,
    platform_saml2_providers: saml2Providers,
  } = settings;
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  // Emailed password setup links carry their code: open straight on the reset form
  const [reset, setReset] = useState(searchParams.has('code'));
  const closeReset = () => {
    setReset(false);
    navigate('/');
  };

  useEffect(() => {
    dispatch(checkKerberos());
  }, []);
  const onSubmit = (data: {
    username: string;
    password: string;
  }) => dispatch(askToken(data.username, data.password));

  // POLICIES
  const loginMessage = settings.platform_policies?.platform_login_message;
  const consentMessage = settings.platform_policies?.platform_consent_message;
  const consentConfirmText = settings.platform_policies?.platform_consent_confirm_text
    ? settings.platform_policies.platform_consent_confirm_text
    : t('I have read and comply with the above statement');
  const isLoginMessage = isNotEmptyField(loginMessage);
  const isConsentMessage = isNotEmptyField(consentMessage);
  const [checked, setChecked] = useState(false);
  const handleChange = () => {
    setChecked(!checked);
    // Auto scroll to bottom of unhidden/re-hidden login options.
    window.setTimeout(() => {
      const scrollingElement = document.scrollingElement ?? document.body;
      scrollingElement.scrollTop = scrollingElement.scrollHeight;
    }, 1);
  };

  const consentOk = !isConsentMessage || (isConsentMessage && checked);
  const ssoProviders = [...(openidProviders ?? []), ...(saml2Providers ?? [])];

  return (
    <LoginLayout>
      <Stack
        sx={{
          gap: 1,
          width: '100%',
          maxWidth: 500,
          paddingInline: 2,
        }}
      >
        {isConsentMessage && (
          <Paper padding={16} style={{ textAlign: 'center' }}>
            <Markdown>{consentMessage}</Markdown>
            <Box
              sx={{
                display: 'flex',
                justifyContent: 'center',
                alignItems: 'center',
              }}
            >
              <Markdown>{consentConfirmText}</Markdown>
              <Checkbox
                name="consent"
                checked={checked}
                onCheckedChange={handleChange}
                aria-label={typeof consentConfirmText === 'string' ? consentConfirmText : undefined}
              />
            </Box>
          </Paper>
        )}
        {isLoginMessage && (
          <Typography
            component="div"
            variant="body2"
            sx={{
              textAlign: 'center',
              maxHeight: '25vh',
              overflowY: 'auto',
              marginBottom: 1,
            }}
          >
            <Markdown>{loginMessage}</Markdown>
          </Typography>
        )}
        {consentOk && (
          <>
            {isLocal && !reset && (
              // The login panel is an elevation-1 surface, like every other
              // panel in the app: no `background` override, so it takes MUI's
              // `background.paper` and keeps following a customer's
              // `paper_color`.
              //
              // It therefore also draws the library Paper's border, which the
              // panel did not have before. That is WANTED, not a side effect:
              // the border is what every other elevation-1 panel in the product
              // draws, and moving this panel to layer 1 is what puts it in that
              // family. Arbitrated. Do not remove it to restore the borderless
              // look — that would put the panel back outside the system.
              <Paper
                padding={24}
                style={{
                  display: 'flex',
                  flexDirection: 'column',
                }}
              >
                <div style={{ minHeight: 170 }}>
                  <LoginForm onSubmit={onSubmit} onResetPassword={() => setReset(true)} />
                </div>
              </Paper>
            )}
            {isLocal && reset && <Reset onCancel={closeReset} />}
            {(isOpenId || isSaml2) && ssoProviders.length > 0 && (
              <Stack
                direction="row"
                sx={{
                  mt: 3,
                  justifyContent: 'center',
                  flexWrap: 'wrap',
                  gap: 1,
                }}
              >
                {ssoProviders.map(provider => (
                  <LoginSSOButton
                    key={provider.provider_name}
                    providerName={provider.provider_login ?? ''}
                    providerUri={provider.provider_uri ?? ''}
                  />
                ))}
              </Stack>
            )}
            <LoginError />
          </>
        )}
      </Stack>
    </LoginLayout>
  );
};

export default Login;
