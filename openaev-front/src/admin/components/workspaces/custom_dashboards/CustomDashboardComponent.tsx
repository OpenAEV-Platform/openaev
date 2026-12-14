import { Typography } from '@mui/material';
import { useTheme } from '@mui/material/styles';
import { useContext, useRef } from 'react';

import { useFormatter } from '../../../../components/i18n';
import { CustomDashboardContext } from './CustomDashboardContext';
import CustomDashboardParameters from './CustomDashboardParameters';
import CustomDashboardReactLayout from './CustomDashboardReactLayout';
import ExportDashboardButtons from './ExportDashboardButtons';
import SelectDashboardButton from './SelectDashboardButton';

interface Props {
  readOnly?: boolean;
  noDashboardSlot?: React.ReactNode;
}

const CustomDashboardComponent = ({ noDashboardSlot, readOnly = true }: Props) => {
  const theme = useTheme();
  const { t } = useFormatter();

  const exportRef = useRef<HTMLDivElement>(null);
  const { customDashboard, contextId, handleSelectNewDashboard, canChooseDashboard } = useContext(CustomDashboardContext);

  if (!customDashboard && noDashboardSlot) {
    return noDashboardSlot;
  }
  if (!customDashboard) {
    return (
      <div style={{
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
      }}
      >
        <Typography variant="h4" color="textSecondary">{t('No custom dashboard selected.')}</Typography>
      </div>
    );
  }

  const filename = (customDashboard.custom_dashboard_name || 'dashboard').replace(/[^\w-]+/g, '_');

  return (
    <div style={{
      display: 'grid',
      gridTemplateColumns: '1fr auto',
      alignItems: 'center',
      gap: theme.spacing(2),
    }}
    >
      <CustomDashboardParameters />
      <div
        data-export-ignore
        style={{
          display: 'flex',
          alignItems: 'center',
          gap: theme.spacing(1),
        }}
      >
        <ExportDashboardButtons targetRef={exportRef} filename={filename} />
        {canChooseDashboard && handleSelectNewDashboard && (
          <SelectDashboardButton
            defaultDashboardId={customDashboard.custom_dashboard_id}
            handleApplyChange={handleSelectNewDashboard}
            scenarioOrSimulationId={contextId}
          />
        )}
      </div>
      <div ref={exportRef} style={{ gridColumn: 'span 2' }}>
        <CustomDashboardReactLayout readOnly={readOnly} />
      </div>
    </div>
  );
};

export default CustomDashboardComponent;
