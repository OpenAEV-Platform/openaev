import { useTheme } from '@mui/material/styles';
import { type FunctionComponent } from 'react';

import { fetchExerciseTeams } from '../../../../actions/Exercise';
import { type InjectHelper } from '../../../../actions/injects/inject-helper';
import { type TeamsHelper } from '../../../../actions/teams/team-helper';
import Chart from '../../../../components/Chart';
import { useFormatter } from '../../../../components/i18n';
import { useHelper } from '../../../../store';
import { type Exercise, type Team } from '../../../../utils/api-types';
import { horizontalBarsChartOptions } from '../../../../utils/Charts';
import { useAppDispatch } from '../../../../utils/hooks';
import useDataLoader from '../../../../utils/hooks/useDataLoader';
import { sampleHorizontalBarHeight, sampleHorizontalBarSeries } from '../../../../utils/SampleCharts';
import { descendBy } from '../../../../utils/Sorting';
import { computeTeamsExpectedScores } from '../../simulations/simulation/overview/DistributionUtils';
import { getTeamsColors } from '../../teams/utils';
import SamplePreview from '../../workspaces/custom_dashboards/widgets/viz/sample/SamplePreview';

interface Props { exerciseId: Exercise['exercise_id'] }

const InjectDistributionByTeam: FunctionComponent<Props> = ({ exerciseId }) => {
  // Standard hooks
  const { t } = useFormatter();
  const dispatch = useAppDispatch();
  const theme = useTheme();

  // Fetching data
  const { teams, injectExpectations } = useHelper((helper: InjectHelper & TeamsHelper) => ({
    teams: helper.getExerciseTeams(exerciseId),
    // Loaded by the parent distribution view (ExerciseInjects), not fetched again here
    injectExpectations: helper.getExerciseInjectExpectations(exerciseId),
  }));
  useDataLoader(() => {
    dispatch(fetchExerciseTeams(exerciseId));
  });

  const teamsColors = getTeamsColors(teams, theme.palette.mode);
  const expectedScoresByTeam = computeTeamsExpectedScores(injectExpectations);
  const sortedTeamsByExpectedScore = (teams || [])
    .map((a: Team) => ({
      ...a,
      team_expected_score: expectedScoresByTeam[a.team_id] ?? 0,
    }))
    .toSorted(descendBy('team_expected_score'))
    .slice(0, 10);
  const expectedScoreByTeamData = [
    {
      name: t('Total expected score'),
      data: sortedTeamsByExpectedScore.map((a: Team & { team_expected_score: number }) => ({
        x: a.team_name,
        y: a.team_expected_score,
        fillColor: teamsColors[a.team_id],
      })),
    },
  ];

  // Dashboard convention: charts without real data render a greyed-out sample
  // (with a "Sample" chip) instead of a bare empty message.
  const isSample = sortedTeamsByExpectedScore.every((a: Team & { team_expected_score: number }) => a.team_expected_score === 0);
  const sampleLabels = ['Blue team', 'SOC', 'CERT'];

  return (
    <SamplePreview active={isSample}>
      <Chart
        options={horizontalBarsChartOptions({ theme })}
        series={isSample
          ? sampleHorizontalBarSeries(t('Total expected score'), sampleLabels, theme)
          : expectedScoreByTeamData}
        type="bar"
        width="100%"
        height={isSample ? sampleHorizontalBarHeight(sampleLabels) : 50 + sortedTeamsByExpectedScore.length * 50}
      />
    </SamplePreview>
  );
};

export default InjectDistributionByTeam;
