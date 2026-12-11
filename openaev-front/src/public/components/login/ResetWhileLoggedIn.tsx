import { Button } from '@filigran/design-system';
import { Alert, AlertTitle } from '@mui/material';
import { useTheme } from '@mui/material/styles';
import { Link, Navigate, useLocation } from 'react-router';

import { logout } from '../../../actions/Application';
import { useFormatter } from '../../../components/i18n';
import { APP_BASE_PATH } from '../../../utils/Environment';
import { useAppDispatch } from '../../../utils/hooks';

// A password setup link opened in a browser that already has a session. The link sets the
// password of the account it was sent to, which may not be the logged-in one: log out first,
// then open the public reset page with the same code.
const ResetWhileLoggedIn = () => {
  const { t } = useFormatter();
  const dispatch = useAppDispatch();
  const { search } = useLocation();
  const theme = useTheme();

  const handleLogout = async () => {
    await dispatch(logout());
    window.location.href = `${APP_BASE_PATH}/reset${search}`;
  };

  // No code left (spent by a reset, then logged in from this URL): nothing to set, go to the app
  if (!new URLSearchParams(search).has('code')) {
    return <Navigate to="/" replace />;
  }

  return (
    <div style={{
      maxWidth: 600,
      margin: theme.spacing(8, 'auto'),
      padding: theme.spacing(0, 2),
    }}
    >
      <Alert severity="info">
        <AlertTitle>{t('You are already logged in')}</AlertTitle>
        {t('This link sets the password of the account it was sent to. Log out to use it.')}
      </Alert>
      <div style={{
        display: 'flex',
        justifyContent: 'flex-end',
        gap: theme.spacing(1),
        marginTop: theme.spacing(2),
      }}
      >
        <Button asChild priority="secondary">
          <Link to="/">{t('Cancel')}</Link>
        </Button>
        <Button type="button" onClick={handleLogout}>{t('Log out and continue')}</Button>
      </div>
    </div>
  );
};

export default ResetWhileLoggedIn;
