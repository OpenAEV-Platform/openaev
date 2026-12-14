import { Button } from '@filigran/design-system';
import { ControlPointOutlined } from '@mui/icons-material';
import { ListItemButton, ListItemIcon, ListItemText } from '@mui/material';
import { type FunctionComponent, useState } from 'react';
import { makeStyles } from 'tss-react/mui';

import Dialog from '../../../../../components/common/dialog/Dialog';
import { useFormatter } from '../../../../../components/i18n';
import { type ExpectationInput, type ExpectationInputForm, isPhishingStep } from './Expectation';
import ExpectationFormCreate from './ExpectationFormCreate';
import { isSameDefinition } from './ExpectationUtils';

const useStyles = makeStyles()(theme => ({
  icon: { minWidth: 30 },
  text: {
    fontSize: 15,
    color: theme.palette.primary.main,
    fontWeight: 500,
  },
}));

interface InjectAddExpectationProps {
  availableExpectations: ExpectationInput[];
  contractExpectations: ExpectationInput[];
  handleAddExpectation: (data: ExpectationInput) => void;
  disabled?: boolean;
  inline?: boolean;
}

const InjectAddExpectation: FunctionComponent<InjectAddExpectationProps> = ({
  availableExpectations,
  contractExpectations,
  handleAddExpectation,
  disabled,
  inline = false,
}) => {
  // Standard hooks
  const { classes } = useStyles();
  const { t } = useFormatter();

  // Dialog
  const [openDialog, setOpenDialog] = useState(false);
  const handleOpen = () => setOpenDialog(true);
  const handleClose = () => setOpenDialog(false);

  // Form
  const onSubmit = (data: ExpectationInputForm) => {
    const values: ExpectationInput = {
      ...data,
      expectation_expiration_time: data.expiration_time_days * 3600 * 24
        + data.expiration_time_hours * 3600
        + data.expiration_time_minutes * 60,
    };
    // The contract-declared order is not part of the form: take it from the definition added (e.g. a phishing step).
    values.expectation_order = availableExpectations.find(definition => isSameDefinition(definition, values))?.expectation_order;
    handleAddExpectation(values);
    handleClose();
  };

  return (
    <>
      {inline
        ? (
            <Button type="button" priority="tertiary" size="sm" startIcon={<ControlPointOutlined fontSize="small" />} onClick={handleOpen} disabled={disabled}>
              {t('Add expectations')}
            </Button>
          )
        : (
            <ListItemButton
              divider={true}
              onClick={handleOpen}
              color="primary"
              disabled={disabled}
            >
              <ListItemIcon color="primary" classes={{ root: classes.icon }}>
                <ControlPointOutlined color="primary" fontSize="small" />
              </ListItemIcon>
              <ListItemText
                primary={t('Add expectations')}
                classes={{ primary: classes.text }}
              />
            </ListItemButton>
          )}
      <Dialog
        open={openDialog}
        handleClose={handleClose}
        title={t('Add expectation in this inject')}
      >
        <ExpectationFormCreate
          availableExpectations={availableExpectations}
          contractExpectations={contractExpectations}
          phishingStepNames={contractExpectations.filter(isPhishingStep).map(step => step.expectation_name)}
          onSubmit={onSubmit}
          handleClose={handleClose}
        />
      </Dialog>
    </>
  );
};

export default InjectAddExpectation;
