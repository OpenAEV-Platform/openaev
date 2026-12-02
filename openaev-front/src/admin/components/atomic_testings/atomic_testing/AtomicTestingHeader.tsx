import { useTheme } from '@mui/material/styles';

import Breadcrumbs, { type BreadcrumbsElement } from '../../../../components/Breadcrumbs';
import { useFormatter } from '../../../../components/i18n';
import type { InjectResultOverviewOutput } from '../../../../utils/api-types';
import AtomicTestingHeaderActions from './AtomicTestingHeaderActions';
import AtomicTestingTabs from './AtomicTestingTabs';
import InjectHero from './InjectHero';
import LabRunStatusLine from './LabRunStatusLine';
import useLabRun, { isPreparing } from './useLabRun';

interface Props {
  injectResultOverview: InjectResultOverviewOutput;
  setInjectResultOverview: (injectResultOverviewOutput: InjectResultOverviewOutput) => void;
}

// The copy has not executed yet: draft while its lab is prepared, then queued, executing, pending.
const isInProgress = (injectResultOverview: InjectResultOverviewOutput) => {
  const status = injectResultOverview.inject_status?.status_name;
  return status === undefined || ['DRAFT', 'QUEUING', 'EXECUTING', 'PENDING'].includes(status);
};

const AtomicTestingHeader = ({ injectResultOverview, setInjectResultOverview }: Props) => {
  const { t } = useFormatter();
  const theme = useTheme();
  const labRun = useLabRun(injectResultOverview.inject_id);

  const breadcrumbs: BreadcrumbsElement[] = [
    {
      label: t('Atomic testings'),
      link: '/admin/atomic_testings',
    },
    {
      label: injectResultOverview.inject_title,
      current: true,
    },
  ];

  return (
    <header style={{
      display: 'flex',
      flexDirection: 'column',
      gap: theme.spacing(1),
      marginBottom: theme.spacing(2),
    }}
    >
      <Breadcrumbs
        variant="object"
        elements={breadcrumbs}
      />
      <InjectHero
        injectResultOverview={injectResultOverview}
        actions={(
          <AtomicTestingHeaderActions
            injectResultOverview={injectResultOverview}
            setInjectResultOverview={setInjectResultOverview}
            labPreparing={isPreparing(labRun)}
          />
        )}
      />
      {labRun && <LabRunStatusLine labRun={labRun} inProgress={isInProgress(injectResultOverview)} />}
      <AtomicTestingTabs injectResultOverview={injectResultOverview} />
    </header>
  );
};

export default AtomicTestingHeader;
