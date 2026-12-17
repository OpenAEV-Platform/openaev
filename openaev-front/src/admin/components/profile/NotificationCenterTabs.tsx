import { Tabs, TabsList, TabsTrigger } from '@filigran/design-system';
import { AlarmOnOutlined, NotificationsOutlined } from '@mui/icons-material';
import { Link } from 'react-router';

import { useFormatter } from '../../../components/i18n';

interface Props { current: 'alerts' | 'triggers' }

/**
 * Notification center tabs: alerts and triggers are two views of the same
 * center. Navigation goes through router links so existing deep links to
 * /admin/profile/notifications and /admin/profile/triggers keep working.
 */
const NotificationCenterTabs = ({ current }: Props) => {
  const { t } = useFormatter();

  return (
    <Tabs value={current} panels="external" style={{ marginBottom: 16 }}>
      <TabsList aria-label={t('Notification center')}>
        <TabsTrigger value="alerts" asChild>
          <Link to="/admin/profile/notifications" aria-current={current === 'alerts' ? 'page' : undefined}>
            <NotificationsOutlined fontSize="small" />
            {t('Alerts')}
          </Link>
        </TabsTrigger>
        <TabsTrigger value="triggers" asChild>
          <Link to="/admin/profile/triggers" aria-current={current === 'triggers' ? 'page' : undefined}>
            <AlarmOnOutlined fontSize="small" />
            {t('Triggers')}
          </Link>
        </TabsTrigger>
      </TabsList>
    </Tabs>
  );
};

export default NotificationCenterTabs;
