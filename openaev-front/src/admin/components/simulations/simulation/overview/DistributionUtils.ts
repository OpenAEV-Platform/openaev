import { type Theme } from '@mui/material';

import { type InjectExpectationOutput, type Organization, type Team } from '../../../../../utils/api-types';
import { colors } from '../../../../../utils/Charts';

export const computeTeamsColors = (teams: Team[], theme: Theme) => Object.fromEntries(teams.map((a: Team, index: number) => [
  a.team_id,
  colors(theme.palette.mode === 'dark' ? 400 : 600)[index],
]));

export const computeOrganizationsColors = (organizations: Organization[], theme: Theme) => Object.fromEntries(organizations.map((o: Organization, index: number) => [
  o.organization_id,
  colors(theme.palette.mode === 'dark' ? 400 : 600)[index],
]));

/** Team expectation, as opposed to the player expectations that roll up into it. */
export const isTeamExpectation = (e: InjectExpectationOutput) => !!e.inject_expectation_team && e.inject_expectation_user == null;

/**
 * Expected score of each team, summed over its team expectations (#10057). Player expectations roll up
 * into their team expectation, so they are left out, as in the reached score of the team charts.
 */
export const computeTeamsExpectedScores = (expectations: InjectExpectationOutput[]): Record<string, number> => {
  const expectedScores: Record<string, number> = {};
  expectations
    .filter(isTeamExpectation)
    .forEach((e) => {
      const teamId = e.inject_expectation_team as string;
      expectedScores[teamId] = (expectedScores[teamId] ?? 0) + e.inject_expectation_expected_score;
    });
  return expectedScores;
};
