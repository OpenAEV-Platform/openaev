import { Spinner, Text } from '@filigran/design-system';

import { useFormatter } from '../../../../components/i18n';
import type { LabRunOutput } from '../../../../utils/api-types';

interface Props {
  labRun: LabRunOutput;
  inProgress: boolean;
}

// Under the title of a lab run's copy, on every tab: what kind of run it is, and a spinner until
// the copy has executed.
const LabRunStatusLine = ({ labRun, inProgress }: Props) => {
  const { t } = useFormatter();
  return (
    <div style={{
      display: 'flex',
      alignItems: 'center',
      gap: 8,
    }}
    >
      {inProgress && <Spinner size="sm" label={t('In progress')} />}
      <Text variant="content-compact" className="text-default-secondary">
        {labRun.lab_run_mode === 'DISPOSABLE_VMS' ? t('Dry run') : t('Lab run')}
      </Text>
    </div>
  );
};

export default LabRunStatusLine;
