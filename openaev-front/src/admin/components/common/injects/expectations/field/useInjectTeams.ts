import { useContext, useEffect, useState } from 'react';
import { useFormContext } from 'react-hook-form';

import { findTeams } from '../../../../../../actions/teams/team-actions';
import { type TeamOutput } from '../../../../../../utils/api-types';
import { TeamContext } from '../../../Context';

// The teams a designer can pick: the teams of the inject, or every team of the scenario / simulation
// when the inject targets all teams. Read from the inject form the expectation form is opened from.
const useInjectTeams = (): TeamOutput[] => {
  const injectForm = useFormContext();
  const { searchTeams } = useContext(TeamContext);
  const [teams, setTeams] = useState<TeamOutput[]>([]);
  const allTeams = injectForm?.watch('inject_all_teams') as boolean | undefined;
  const injectTeamIds = (injectForm?.watch('inject_teams') ?? []) as string[];
  const key = `${allTeams}-${injectTeamIds.join(',')}`;

  useEffect(() => {
    if (allTeams) {
      searchTeams?.({
        page: 0,
        size: 500,
      }).then(result => setTeams(result.data.content ?? [])).catch(() => setTeams([]));
    } else if (injectTeamIds.length > 0) {
      findTeams(injectTeamIds).then(result => setTeams(result.data)).catch(() => setTeams([]));
    } else {
      setTeams([]);
    }
  }, [key]);

  return [...teams].sort((a, b) => a.team_name.localeCompare(b.team_name));
};

export default useInjectTeams;
