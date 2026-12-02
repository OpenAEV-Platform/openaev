import { useTheme } from '@mui/material/styles';
import { type FunctionComponent } from 'react';

import { type CommunicationHelper } from '../../../../../actions/communications/communication-helper';
import { fetchExerciseInjects } from '../../../../../actions/Inject';
import { type InjectHelper } from '../../../../../actions/injects/inject-helper';
import Chart from '../../../../../components/Chart';
import { useFormatter } from '../../../../../components/i18n';
import { useHelper } from '../../../../../store';
import { type Communication, type Exercise, type Inject } from '../../../../../utils/api-types';
import { horizontalBarsChartOptions } from '../../../../../utils/Charts';
import { useAppDispatch } from '../../../../../utils/hooks';
import useDataLoader from '../../../../../utils/hooks/useDataLoader';
import { descendBy } from '../../../../../utils/Sorting';
import SamplePreview from '../../../workspaces/custom_dashboards/widgets/viz/sample/SamplePreview';
import { sampleMailsByInject } from './mailsSampleData';

interface Props { exerciseId: Exercise['exercise_id'] }

const MailDistributionByInject: FunctionComponent<Props> = ({ exerciseId }) => {
  // Standard hooks
  const { t } = useFormatter();
  const dispatch = useAppDispatch();
  const theme = useTheme();

  // Fetching data
  const { injects, communications } = useHelper((helper: CommunicationHelper & InjectHelper) => ({
    injects: helper.getExerciseInjects(exerciseId),
    // Loaded by the sibling charts of the Mails view, not fetched again here
    communications: helper.getExerciseCommunications(exerciseId),
  }));
  useDataLoader(() => {
    dispatch(fetchExerciseInjects(exerciseId));
  });

  // Count the mails of each inject from the simulation mails (#10056): `inject_communications_number` is empty on the
  // injects loaded by the simple injects route, which can overwrite the full ones in the store.
  const communicationsNumberByInject: Record<string, number> = {};
  (communications || []).forEach((c: Communication) => {
    if (c.communication_inject) {
      communicationsNumberByInject[c.communication_inject] = (communicationsNumberByInject[c.communication_inject] ?? 0) + 1;
    }
  });
  const sortedInjectsByCommunicationNumber = (injects || []).map((i: Inject) => ({
    ...i,
    inject_communications_number: communicationsNumberByInject[i.inject_id] ?? 0,
  })).toSorted(descendBy('inject_communications_number')).slice(0, 10);
  const totalMailsByInjectData = [
    {
      name: t('Total mails'),
      data: sortedInjectsByCommunicationNumber.map((i: Inject) => ({
        x: i.inject_title,
        y: i.inject_communications_number,
      })),
    },
  ];

  // Injects may exist before any mail is sent: only render the real chart
  // once at least one inject has mail traffic, otherwise preview sample data.
  const hasData = sortedInjectsByCommunicationNumber.some(
    (inject: Inject) => (inject.inject_communications_number ?? 0) > 0,
  );

  return (
    <>
      {hasData ? (
        <Chart
          options={horizontalBarsChartOptions({ theme })}
          series={totalMailsByInjectData}
          type="bar"
          width="100%"
          height={50 + sortedInjectsByCommunicationNumber.length * 50}
        />
      ) : (
        // No mail traffic yet: preview the widget with greyed sample data
        // (like every widget of the platform) instead of an empty box.
        <SamplePreview active>
          <Chart
            options={horizontalBarsChartOptions({ theme })}
            series={sampleMailsByInject(t('Total mails'))}
            type="bar"
            width="100%"
            height={250}
          />
        </SamplePreview>
      )}
    </>
  );
};

export default MailDistributionByInject;
