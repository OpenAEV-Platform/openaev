import { type Communication, type Inject, type Team } from '../../../../../utils/api-types';

/**
 * Mails of each team of the simulation (#10056): the mails of the injects that target the team, directly or
 * through "all teams". The simulation teams route no longer returns them (`team_communications`).
 */
export const computeTeamsCommunications = (teams: Team[], injects: Inject[], communications: Communication[]): Record<string, Communication[]> => {
  const injectsMap = Object.fromEntries(injects.map(i => [i.inject_id, i]));
  return Object.fromEntries(teams.map(team => [
    team.team_id,
    communications.filter((c) => {
      const inject = c.communication_inject ? injectsMap[c.communication_inject] : undefined;
      return !!inject && (!!inject.inject_all_teams || !!inject.inject_teams?.includes(team.team_id));
    }),
  ]));
};
