import { Button, Header, HeaderGroup, Paper, Text } from '@filigran/design-system';
import { useTheme } from '@mui/material/styles';

import { logout } from '../actions/Application';
import { updateMeRequiredPassword } from '../actions/users/User';
import PasswordForm, { type PasswordFormErrors, type PasswordFormInput } from '../admin/components/profile/PasswordForm';
import { isReferentialError } from '../utils/Action';
import { useAppDispatch } from '../utils/hooks';
import { useFormatter } from './i18n';

/** The only screen of a user whose password was set by an administrator, until it is changed. */
const PasswordChangeRequired = () => {
  const { t } = useFormatter();
  const dispatch = useAppDispatch();
  const theme = useTheme();

  const handleLogout = async () => {
    await dispatch(logout());
    window.location.href = '/';
  };

  // The answer updates the current user in the store, which opens the application.
  const handleSubmit = (data: PasswordFormInput) => dispatch(
    updateMeRequiredPassword(data.user_current_password, data.user_plain_password),
  ).then((result: unknown) => !isReferentialError(result) || (result as PasswordFormErrors));

  return (
    <>
      <Header>
        <HeaderGroup>
          <img
            src={theme.logo}
            alt="logo"
            style={{ height: 25 }}
          />
        </HeaderGroup>
        <HeaderGroup>
          <Button type="button" priority="tertiary" onClick={handleLogout}>
            {t('Logout')}
          </Button>
        </HeaderGroup>
      </Header>
      <div style={{
        maxWidth: 480,
        margin: `${theme.spacing(8)} auto 0`,
        padding: theme.spacing(0, 2),
      }}
      >
        <Paper title={t('Change your password')} padding={16}>
          <Text variant="content-base" as="p" style={{ marginBottom: theme.spacing(2.5) }}>
            {t('An administrator set your password. Choose a new one to continue.')}
          </Text>
          <PasswordForm onSubmit={handleSubmit} />
        </Paper>
      </div>
    </>
  );
};

export default PasswordChangeRequired;
