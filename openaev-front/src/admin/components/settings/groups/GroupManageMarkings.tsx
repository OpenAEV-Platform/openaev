import { Button, Dialog, DialogContent, DialogDescription, DialogFooter, DialogTitle, Switch } from '@filigran/design-system';
import { LensOutlined } from '@mui/icons-material';
import { Box } from '@mui/material';
import { type FunctionComponent, useEffect, useMemo, useState } from 'react';

import { type MarkingDefinitionHelper } from '../../../../actions/marking_definitions/marking-definition-helper';
import SelectListPicker, { type SelectListPickerElements } from '../../../../components/common/SelectListPicker';
import { useFormatter } from '../../../../components/i18n';
import { useHelper } from '../../../../store';
import { type MarkingDefinitionOutput } from '../../../../utils/api-types';
import { sortMarkings } from '../../../../utils/markings';
import { useAbility } from '../../../../utils/permissions/permissionsContext';
import { ACTIONS, SUBJECTS } from '../../../../utils/permissions/types';
import { isFeatureEnabled } from '../../../../utils/utils';

interface Props {
  initialState: string[];
  initialAutoNewMarking?: boolean;
  open: boolean;
  onClose: () => void;
  onSubmit: (markingIds: string[], autoNewMarking: boolean) => void;
  groupName?: string;
  title?: string;
}

// Markings are a small set held in the store, so unlike GroupManageRoles this picker has no
// server-side pagination.
//
// Checkboxes are independent, as in OpenCTI: the lower levels of a type are granted server-side
// (MarkingScopeResolver).
const GroupManageMarkings: FunctionComponent<Props> = ({
  initialState,
  initialAutoNewMarking = false,
  open,
  onClose,
  onSubmit,
  groupName = '',
  title,
}) => {
  const { t } = useFormatter();
  const { markingDefinitions } = useHelper((helper: MarkingDefinitionHelper) => ({ markingDefinitions: helper.getMarkingDefinitionsMap() }));
  const markingValues = useMemo(() => sortMarkings(Object.values(markingDefinitions)), [markingDefinitions]);

  const [selectedIds, setSelectedIds] = useState<string[]>([]);
  const [autoNewMarking, setAutoNewMarking] = useState(false);
  // A marking the group already has, unticked and waiting for confirmation.
  const [markingToRemove, setMarkingToRemove] = useState<MarkingDefinitionOutput | null>(null);
  const ability = useAbility();
  const canAssignMarking = ability.can(ACTIONS.MANAGE, SUBJECTS.MARKING_ASSIGNMENT);
  const isMarkingEnabled = isFeatureEnabled('MARKING');

  useEffect(() => {
    if (open) {
      setSelectedIds(initialState);
      setAutoNewMarking(initialAutoNewMarking);
    }
  }, [open, initialState, initialAutoNewMarking]);

  const toggleMarking = (markingId: string, marking: MarkingDefinitionOutput) => {
    // Removing a marking the group has takes its members' access away, so it is confirmed first.
    // Ticking, or unticking a marking ticked in this same session, is applied right away.
    if (isMarkingEnabled && selectedIds.includes(markingId) && initialState.includes(markingId)) {
      setMarkingToRemove(marking);
      return;
    }
    setSelectedIds(prev => (prev.includes(markingId) ? prev.filter(id => id !== markingId) : [...prev, markingId]));
  };

  const confirmRemoval = () => {
    if (markingToRemove) {
      setSelectedIds(prev => prev.filter(id => id !== markingToRemove.marking_definition_id));
    }
    setMarkingToRemove(null);
  };

  const elements: SelectListPickerElements<MarkingDefinitionOutput> = useMemo(() => ({
    icon: {
      value: (marking: MarkingDefinitionOutput) => (
        <LensOutlined sx={{
          color: marking.marking_definition_color,
          fontSize: 16,
        }}
        />
      ),
    },
    headers: [
      {
        field: 'marking_definition_type',
        label: 'Type',
        value: (marking: MarkingDefinitionOutput) => marking.marking_definition_type.toUpperCase(),
        width: 40,
      },
      {
        field: 'marking_definition_definition',
        label: 'Definition',
        value: (marking: MarkingDefinitionOutput) => (
          <Box sx={{
            display: 'flex',
            alignItems: 'center',
            gap: 0.5,
          }}
          >
            <span>{marking.marking_definition_definition.toUpperCase()}</span>
          </Box>
        ),
        width: 60,
      },
    ],
    // Deliberately not sortable: the fixed most-restrictive-first order is what makes the
    // cumulative cutoff readable. A column sort (e.g. alphabetical) would scramble it.
  }), []);

  const handleClose = () => {
    setSelectedIds([]);
    setMarkingToRemove(null);
    onClose();
  };

  const handleSubmit = () => {
    onSubmit(selectedIds, autoNewMarking);
    handleClose();
  };

  return (
    <>
      <SelectListPicker<MarkingDefinitionOutput>
        open={open}
        onClose={handleClose}
        onSubmit={handleSubmit}
        title={title ?? t('Manage markings for group: {groupName}', { groupName })}
        headerComponent={canAssignMarking ? (
          <Switch
            checked={autoNewMarking}
            onCheckedChange={checked => setAutoNewMarking(checked === true)}
            label={t('Auto assign new markings')}
          />
        ) : undefined}
        values={markingValues}
        elements={elements}
        selectedIds={selectedIds}
        onToggle={toggleMarking}
        getId={element => element.marking_definition_id}
        // The confirmation renders outside the drawer: the drawer must not pull the focus back.
        disableEnforceFocus={markingToRemove !== null}
      />
      <Dialog
        open={markingToRemove !== null}
        onOpenChange={(next) => {
          if (!next) setMarkingToRemove(null);
        }}
      >
        <DialogContent>
          <DialogTitle>
            {t('Remove {markingName}?', { markingName: markingToRemove?.marking_definition_definition ?? '' })}
          </DialogTitle>
          <DialogDescription>
            {t('Members of {groupName} will lose access to the assets with this marking.', { groupName })}
          </DialogDescription>
          <DialogFooter>
            <Button type="button" priority="secondary" onClick={() => setMarkingToRemove(null)}>{t('Cancel')}</Button>
            <Button type="button" variant="destructive" onClick={confirmRemoval}>{t('Remove')}</Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </>
  );
};

export default GroupManageMarkings;
