import { Chip } from '@filigran/design-system';
import {
  List,
  ListItem,
  ListItemIcon,
  ListItemText,
  Typography,
} from '@mui/material';
import { type FunctionComponent, useContext, useEffect, useMemo, useState } from 'react';
import { makeStyles } from 'tss-react/mui';

import { useFormatter } from '../../../../../components/i18n';
import ItemSecurityPlatformType from '../../../../../components/ItemSecurityPlatformType';
import { useAbility } from '../../../../../utils/permissions/permissionsContext';
import { ACTIONS, INHERITED_CONTEXT, SUBJECTS } from '../../../../../utils/permissions/types';
import { truncate } from '../../../../../utils/String';
import { PermissionsContext } from '../../Context';
import { type ExpectationInput, isPhishingStep } from './Expectation';
import ExpectationPopover from './ExpectationPopover';
import { hasSeveralDefinitions, isAutomatic, isSameDefinition, isTechnicalExpectation, typeIcon } from './ExpectationUtils';
import useInjectTeams from './field/useInjectTeams';
import InjectAddExpectation from './InjectAddExpectation';

const useStyles = makeStyles()(theme => ({
  column: {
    display: 'grid',
    gridTemplateColumns: '2fr 1fr 1fr 1fr 1.5fr',
    alignItems: 'center',
    gap: theme.spacing(1),
  },
  bodyItem: { fontSize: theme.typography.h3.fontSize },
}));

interface InjectExpectationsProps {
  expectationDatas: ExpectationInput[];
  handleExpectations: (expectations: ExpectationInput[]) => void;
  readOnly?: boolean;
  injectId?: string;
  availableExpectations?: ExpectationInput[];
  inline?: boolean;
}

const InjectExpectations: FunctionComponent<InjectExpectationsProps> = ({
  expectationDatas,
  handleExpectations,
  readOnly = false,
  injectId,
  availableExpectations = [],
  inline = false,
}) => {
  // Standard hooks
  const { classes } = useStyles();
  const { t } = useFormatter();
  const { permissions, inherited_context } = useContext(PermissionsContext);
  const ability = useAbility();
  const userCanAddExpectations = permissions.canManage || ability.can(ACTIONS.MANAGE, SUBJECTS.ASSESSMENT)
    || (inherited_context === INHERITED_CONTEXT.NONE && ability.can(ACTIONS.MANAGE, SUBJECTS.RESOURCE, injectId));

  const injectTeams = useInjectTeams();
  const teamName = (teamId: string) => injectTeams.find(team => team.team_id === teamId)?.team_name ?? teamId;
  const phishingStepNames = availableExpectations.filter(isPhishingStep).map(step => step.expectation_name);

  const [sortedExpectations, setSortedExpectations] = useState<ExpectationInput[]>([]);
  const [sortBy] = useState<keyof ExpectationInput>('expectation_name');
  const [sortAsc] = useState(true);

  // Filter contract available expectations already included into current inject expectations.
  // expectation_is_multi_selectable=true means the type can be selected multiple times.
  // A type the contract declares several times (e.g. the phishing steps) is filtered per definition.
  const addableAvailableExpectations = useMemo(() => {
    const selectedTypes = new Set(sortedExpectations.map(e => e.expectation_type));
    return availableExpectations.filter((expectation) => {
      const isMultiSelectable = expectation.expectation_is_multi_selectable ?? false;
      const isIncluded = hasSeveralDefinitions(availableExpectations, expectation.expectation_type)
        ? sortedExpectations.some(e => isSameDefinition(e, expectation))
        : selectedTypes.has(expectation.expectation_type);
      return isMultiSelectable || !isIncluded;
    });
  }, [sortedExpectations, availableExpectations]);

  const sortExpectations = (expectations: ExpectationInput[]): ExpectationInput[] =>
    [...expectations].sort((a, b) => {
      const valA = a[sortBy] ?? '';
      const valB = b[sortBy] ?? '';
      return sortAsc
        ? String(valA).localeCompare(String(valB))
        : String(valB).localeCompare(String(valA));
    });

  useEffect(() => {
    if (expectationDatas) {
      setSortedExpectations(sortExpectations(expectationDatas));
    }
  }, [expectationDatas]);

  // -- ACTIONS --

  // The 3 phishing steps always share one team selection: a change on one applies to all of them,
  // and a step added back takes the selection of the others.
  const alignPhishingSteps = (expectations: ExpectationInput[], changed: ExpectationInput): ExpectationInput[] => {
    if (!isPhishingStep(changed)) {
      return expectations;
    }
    return expectations.map(item => (isPhishingStep(item)
      ? {
          ...item,
          expectation_team_ids: changed.expectation_team_ids ?? [],
        }
      : item));
  };

  const handleAddExpectation = (expectation: ExpectationInput) => {
    const sibling = sortedExpectations.find(isPhishingStep);
    const added = isPhishingStep(expectation) && sibling
      ? {
          ...expectation,
          expectation_team_ids: sibling.expectation_team_ids ?? [],
        }
      : expectation;
    const values = [...sortedExpectations, added];
    setSortedExpectations(sortExpectations(values));
    handleExpectations(values);
  };

  const handleUpdateExpectation = (expectation: ExpectationInput, idx: number) => {
    const values = alignPhishingSteps(sortedExpectations.map((item, i) => (i === idx ? expectation : item)), expectation);
    setSortedExpectations(sortExpectations(values));
    handleExpectations(values);
  };

  const handleRemoveExpectation = (idx: number) => {
    const values = sortedExpectations.filter((_, i) => i !== idx);
    setSortedExpectations(values);
    handleExpectations(values);
  };

  const canAddExpectation = !readOnly && userCanAddExpectations && addableAvailableExpectations.length !== 0;

  // -- UTILS --

  const typeLabel = (type: ExpectationInput['expectation_type']) => {
    if (isAutomatic(type)) {
      return t('Automatic');
    }
    return t('Manual');
  };

  return (
    <>
      {inline && (
        <div style={{
          display: 'flex',
          justifyContent: 'space-between',
          alignItems: 'center',
        }}
        >
          <Typography
            variant="subtitle2"
            sx={{ fontWeight: 600 }}
          >
            {t('Expectations')}
          </Typography>
          {canAddExpectation && (
            <InjectAddExpectation
              disabled={readOnly}
              handleAddExpectation={handleAddExpectation}
              availableExpectations={addableAvailableExpectations}
              contractExpectations={availableExpectations}
              inline
            />
          )}
        </div>
      )}
      <List>
        {sortedExpectations.map((expectation, idx) => (
          <ListItem
            key={expectation.expectation_name}
            divider
            secondaryAction={(readOnly
              ? undefined
              : (
                  <ExpectationPopover
                    index={idx}
                    expectation={expectation}
                    injectId={injectId}
                    phishingStepNames={phishingStepNames}
                    handleUpdate={handleUpdateExpectation}
                    handleDelete={handleRemoveExpectation}
                  />
                ))}
          >
            <ListItemIcon>
              {typeIcon(expectation.expectation_type)}
            </ListItemIcon>
            <ListItemText
              primary={(
                <div className={classes.column}>
                  <div className={classes.bodyItem}>
                    {truncate(expectation.expectation_name || '', 40)}
                  </div>
                  <div className={classes.bodyItem}>
                    {truncate(expectation.expectation_description || '', 15)}
                  </div>
                  <div className={classes.bodyItem}>
                    {expectation.expectation_score}
                  </div>
                  <div className={classes.bodyItem}>
                    {typeLabel(expectation.expectation_type)}
                  </div>
                  <div style={{
                    display: 'flex',
                    flexWrap: 'wrap',
                    gap: 4,
                  }}
                  >
                    {(() => {
                      const expectedTypes = expectation.expectation_expected_security_platform_types ?? [];
                      if (!isTechnicalExpectation(expectation.expectation_type)) {
                        const teamIds = expectation.expectation_team_ids ?? [];
                        if (teamIds.length === 0) {
                          return (
                            <Typography variant="caption" sx={{ color: 'text.secondary' }}>
                              {t('All teams of the inject')}
                            </Typography>
                          );
                        }
                        return teamIds.map(teamId => <Chip key={teamId} size="sm" severity="info" label={teamName(teamId)} />);
                      }
                      if (expectedTypes.length === 0) {
                        return (
                          <Typography variant="caption" sx={{ color: 'text.secondary' }}>
                            {t('Any security platform')}
                          </Typography>
                        );
                      }
                      return expectedTypes.map(type => (
                        <ItemSecurityPlatformType key={type} type={type} />
                      ));
                    })()}
                  </div>
                </div>
              )}
            />
          </ListItem>
        ))}
      </List>
      {!inline && canAddExpectation && (
        <InjectAddExpectation
          disabled={readOnly}
          handleAddExpectation={handleAddExpectation}
          availableExpectations={addableAvailableExpectations}
          contractExpectations={availableExpectations}
        />
      )}
    </>
  );
};

export default InjectExpectations;
