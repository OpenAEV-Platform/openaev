import { Tooltip, TooltipContent, TooltipTrigger } from '@filigran/design-system';
import { GroupsOutlined } from '@mui/icons-material';
import { Alert, FormHelperText, List, ListItem, ListItemIcon, ListItemText, Typography } from '@mui/material';
import { type FunctionComponent, useContext, useEffect, useState } from 'react';
import { useFormContext, useWatch } from 'react-hook-form';
import { makeStyles } from 'tss-react/mui';

import { findTeams } from '../../../../../../actions/teams/team-actions';
import { useFormatter } from '../../../../../../components/i18n';
import ItemTags from '../../../../../../components/ItemTags';
import { type TeamOutput } from '../../../../../../utils/api-types';
import { Can } from '../../../../../../utils/permissions/permissionsContext';
import { ACTIONS, SUBJECTS } from '../../../../../../utils/permissions/types';
import TeamPopover from '../../../../components/teams/TeamPopover';
import { TeamContext } from '../../../Context';
import { type ExpectationInput } from '../../expectations/Expectation';
import InjectAddTeams from './InjectAddTeams';

const useStyles = makeStyles()(theme => ({
  column: {
    display: 'grid',
    gridTemplateColumns: '2fr 1fr 1fr 2fr',
  },
  bodyItem: { fontSize: theme.typography.h3.fontSize },
}));

interface Props {
  readOnly?: boolean;
  hideEnabledUsersNumber?: boolean;
  error?: string | null;
}

const InjectTeamsList: FunctionComponent<Props> = ({ readOnly = false, hideEnabledUsersNumber = false, error }) => {
  // Standard hooks
  const { classes } = useStyles();
  const { t } = useFormatter();
  const { control, setValue, getValues } = useFormContext();
  const [blockedRemoval, setBlockedRemoval] = useState<string | null>(null);
  const { computeTeamUsersEnabled, allUsersNumber, allUsersEnabledNumber } = useContext(TeamContext);

  // -- TEAMS VALUES --
  const allTeams = useWatch({
    control,
    name: 'inject_all_teams',
  });
  const injectTeamIds = useWatch({
    control,
    name: 'inject_teams',
  });
  const [teams, setTeams] = useState<TeamOutput[]>([]);

  useEffect(() => {
    if (injectTeamIds.length > 0) {
      findTeams(injectTeamIds).then(result =>
        setTeams(result.data.sort((a: TeamOutput, b: TeamOutput) => a.team_name.localeCompare(b.team_name))));
    } else {
      setTeams([]);
    }
  }, [injectTeamIds]);

  // -- ACTIONS --
  const onTeamsChange = (teamIds: string[]) => setValue('inject_teams', teamIds, { shouldValidate: true });

  const onRemoveTeam = (teamId: string) => {
    // A team that is the only one evaluated on an expectation cannot leave the inject: the expectation
    // would be left without team. Any other selection simply drops the team.
    const expectations = (getValues('inject_content.expectations') ?? []) as ExpectationInput[];
    const onlyTeamOf = expectations.filter(e => (e.expectation_team_ids ?? []).length === 1 && e.expectation_team_ids?.[0] === teamId);
    if (onlyTeamOf.length > 0) {
      const teamName = teams.find(team => team.team_id === teamId)?.team_name ?? teamId;
      setBlockedRemoval(t('{team} is the only team evaluated on: {expectations}. Choose another team or delete this expectation before you remove {team} from the inject', {
        team: teamName,
        expectations: onlyTeamOf.map(e => `"${e.expectation_name}"`).join(', '),
      }));
      return;
    }
    setBlockedRemoval(null);
    if (expectations.some(e => e.expectation_team_ids?.includes(teamId))) {
      setValue('inject_content.expectations', expectations.map(e => ({
        ...e,
        expectation_team_ids: e.expectation_team_ids?.filter(id => id !== teamId),
      })));
    }
    const updatedTeamIds = injectTeamIds.filter((id: string) => id !== teamId);
    setValue('inject_teams', updatedTeamIds, { shouldValidate: true });
  };

  const textColor = readOnly ? 'text.disabled' : 'text.primary';

  const teamListItem = (team: TeamOutput, userEnabled: number) => (
    <ListItem
      key={team.team_id}
      divider
      secondaryAction={!allTeams && (
        <TeamPopover
          inline
          team={team}
          onRemoveTeamFromInject={onRemoveTeam}
          disabled={readOnly}
        />
      )}
    >
      <ListItemIcon>
        <GroupsOutlined color={readOnly ? 'disabled' : 'inherit'} />
      </ListItemIcon>
      <ListItemText
        primary={(
          <div className={classes.column}>
            <Typography sx={{ color: textColor }} className={classes.bodyItem}>
              {team.team_name}
            </Typography>
            <Tooltip>
              <TooltipTrigger asChild>
                <Typography sx={{ color: textColor }} className={classes.bodyItem} data-testid="user-count">{team.team_users_number}</Typography>
              </TooltipTrigger>
              <TooltipContent>{t('Number of users')}</TooltipContent>
            </Tooltip>
            {!hideEnabledUsersNumber && (
              <Tooltip>
                <TooltipTrigger asChild>
                  <Typography sx={{ color: textColor }} className={classes.bodyItem}>{userEnabled}</Typography>
                </TooltipTrigger>
                <TooltipContent>{t('Number of enable user')}</TooltipContent>
              </Tooltip>
            )}
            <div className={classes.bodyItem}>
              <ItemTags variant="reduced-view" tags={team.team_tags} />
            </div>
          </div>
        )}
      />
    </ListItem>
  );

  return (
    <>
      <List>
        {!allTeams && teams.map((team) => {
          return teamListItem(team, computeTeamUsersEnabled?.(team.team_id) ?? 0);
        })}
        {allTeams && teamListItem({
          team_id: 'all',
          team_name: t('All teams'),
          team_users_number: allUsersNumber,
          team_tags: [],
          team_exercises: [],
          team_scenarios: [],
          team_updated_at: '',
        }, allUsersEnabledNumber ?? 0)}
      </List>
      {blockedRemoval && <Alert severity="warning" sx={{ mb: 1 }}>{blockedRemoval}</Alert>}
      {!allTeams
        && (
          <Can I={ACTIONS.MANAGE} a={SUBJECTS.TEAMS_AND_PLAYERS}>
            <InjectAddTeams disabled={readOnly} handleModifyTeams={onTeamsChange} injectTeamsIds={injectTeamIds} error={error} />
          </Can>
        )}
      {!allTeams && error && (
        <FormHelperText error>
          {error}
        </FormHelperText>
      )}
    </>
  );
};

export default InjectTeamsList;
