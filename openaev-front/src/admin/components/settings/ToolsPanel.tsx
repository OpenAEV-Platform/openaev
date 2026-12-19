import { Paper } from '@filigran/design-system';
import { List, ListItem, ListItemText } from '@mui/material';

import { useFormatter } from '../../../components/i18n';
import ItemBoolean from '../../../components/ItemBoolean';
import type { PlatformSettings } from '../../../utils/api-types';

interface ToolsPanelProps { settings: PlatformSettings }

interface MailServiceItemProps {
  label: string;
  available?: string;
  error?: string;
  divider?: boolean;
}

const MailServiceItem = ({ label, available, error, divider }: MailServiceItemProps) => {
  const { t } = useFormatter();
  const renderStatus = () => {
    if (available === 'true') return <ItemBoolean status={true} variant="large" label={t('Enable')} />;
    if (error) return <ItemBoolean status={false} variant="large" label={t('Error')} />;
    return <ItemBoolean status={null} variant="large" neutralLabel={t('Disabled')} />;
  };
  return (
    <ListItem divider={divider}>
      <ListItemText primary={label} secondary={error ? t(error) : undefined} />
      {renderStatus()}
    </ListItem>
  );
};

const ToolsPanel = ({ settings }: ToolsPanelProps) => {
  const { t } = useFormatter();

  return (
    <Paper padding={8}>
      <List sx={{ padding: 0 }}>
        <ListItem divider>
          <ListItemText primary={t('JAVA Virtual Machine')} />
          <ItemBoolean status={null} variant="large" neutralLabel={settings?.java_version} />
        </ListItem>
        <ListItem divider>
          <ListItemText primary={t('PostgreSQL')} />
          <ItemBoolean status={null} variant="large" neutralLabel={settings?.postgre_version} />
        </ListItem>
        <ListItem divider>
          <ListItemText primary={t('RabbitMQ')} />
          <ItemBoolean status={null} variant="large" neutralLabel={settings?.rabbitmq_version} />
        </ListItem>
        {settings.analytics_engine_type && (
          <ListItem divider>
            <ListItemText primary={t(settings.analytics_engine_type)} />
            <ItemBoolean status={null} variant="large" neutralLabel={settings?.analytics_engine_version} />
          </ListItem>
        )}
        <ListItem divider>
          <ListItemText primary={t('Telemetry manager')} />
          <ItemBoolean status={settings?.telemetry_manager_enable} variant="large" label={settings?.telemetry_manager_enable ? t('Enable') : t('Disabled')} />
        </ListItem>
        <MailServiceItem label={t('SMTP')} available={settings?.smtp_service_available} error={settings?.smtp_service_error} divider />
        <MailServiceItem label={t('IMAP')} available={settings?.imap_service_available} error={settings?.imap_service_error} />
      </List>
    </Paper>
  );
};

export default ToolsPanel;
