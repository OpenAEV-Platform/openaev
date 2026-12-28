import { Alert, Button } from '@filigran/design-system';
import { type FunctionComponent } from 'react';

import { useFormatter } from '../../i18n';

interface Props {
  title: string;
  onRetry: () => void;
}

/** Shown in place of the rows of a list whose search failed. */
const ListSearchError: FunctionComponent<Props> = ({ title, onRetry }) => {
  const { t } = useFormatter();
  return (
    <Alert
      severity="error"
      title={title}
      action={<Button type="button" priority="secondary" size="sm" onClick={onRetry}>{t('Retry')}</Button>}
    />
  );
};

export default ListSearchError;
