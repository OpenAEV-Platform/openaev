import { Button } from '@filigran/design-system';
import { useTheme } from '@mui/material/styles';

import { useFormatter } from '../../../components/i18n';
import useAuth from '../../../utils/hooks/useAuth';
import buildHubServiceUrl from '../../../utils/hub-redirect-url';
import { isNotEmptyField } from '../../../utils/utils';

interface ImportFromHubButtonProps { serviceIdentifier: string }

const ImportFromHubButton = ({ serviceIdentifier }: ImportFromHubButtonProps) => {
  const { t } = useFormatter();
  const theme = useTheme();
  const { settings } = useAuth();
  if (!settings.xtm_hub_enable) {
    return null;
  }

  const importFromHubUrl = isNotEmptyField(settings?.xtm_hub_url)
    ? buildHubServiceUrl(serviceIdentifier, settings.xtm_hub_url, settings.platform_id)
    : '';

  return (
    <Button variant="highlight" asChild style={{ marginLeft: theme.spacing(0.5) }}>
      <a href={importFromHubUrl} target="_blank" rel="noreferrer" title={t('Import from Hub')}>
        <span className="text-gradient-focus">{t('Import from Hub')}</span>
      </a>
    </Button>
  );
};

export default ImportFromHubButton;
