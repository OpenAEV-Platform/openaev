import { ReceiptLongOutlined, ShieldOutlined, type SvgIconComponent, TrackChangesOutlined } from '@mui/icons-material';
import { Card, CardActionArea, CardContent, Typography } from '@mui/material';
import { useTheme } from '@mui/material/styles';
import { type FunctionComponent, useContext, useEffect, useState } from 'react';
import { makeStyles } from 'tss-react/mui';

import { SIMULATIONS } from '../../../../../../../components/common/queryable/filter/constants';
import SimulationField from '../../../../../../../components/fields/SimulationField';
import { useFormatter } from '../../../../../../../components/i18n';
import Loader from '../../../../../../../components/Loader';
import { type InjectExpectationOutput, type Series } from '../../../../../../../utils/api-types';
import type { GroupOption } from '../../../../../../../utils/Option';
import { useIsFeatureEnabled } from '../../../../../../../utils/utils';
import { CustomDashboardContext } from '../../../CustomDashboardContext';
import { extractGroupOptionsFromCustomDashboardParameters, getSeries, updateSimulationFilterOnSeries } from '../../WidgetUtils';

const useStyles = makeStyles()(theme => ({
  container: {
    display: 'grid',
    gap: theme.spacing(2),
  },
  content: {
    display: 'grid',
    gridTemplateColumns: '1fr',
    gap: theme.spacing(2),
    justifyItems: 'center',
  },
  allWidth: { gridColumn: '1 / -1' },
}));

const perspectives: {
  icon: () => SvgIconComponent;
  title: string;
  description: string;
  type: InjectExpectationOutput['inject_expectation_type'];
}[] = [{
  icon: () => TrackChangesOutlined,
  title: 'Detection',
  description: 'Focus your widget on injects detected by your security system',
  type: 'DETECTION',
}, {
  icon: () => ShieldOutlined,
  title: 'Prevention',
  description: 'Focus your widget on injects prevented by your security system',
  type: 'PREVENTION',
}, {
  icon: () => ReceiptLongOutlined,
  title: 'Logging',
  description: 'Focus your widget on injects logged by your security system',
  type: 'LOGGING',
}];

interface Props {
  value: Series[];
  onChange: (series: Series[]) => void;
  onSubmit: () => void;
  isSimulationFilterMandatory?: boolean;
}

const WidgetSecurityCoverageSeriesSelection: FunctionComponent<Props> = ({ value, onChange, onSubmit, isSimulationFilterMandatory = false }) => {
  // Standard hooks
  const { t } = useFormatter();
  const { classes } = useStyles();
  const theme = useTheme();
  const { customDashboard } = useContext(CustomDashboardContext);
  const isLoggingEnabled = useIsFeatureEnabled('LOGGING_EXPECTATION');
  // Logging is offered only while its preview feature is on.
  const visiblePerspectives = perspectives.filter(perspective => isLoggingEnabled || perspective.type !== 'LOGGING');

  const [simulationId, setSimulationId] = useState<string | undefined>();
  const [loader, setLoader] = useState<boolean>(true);
  const [defaultSimulationOptions, setDefaultSimulationOptions] = useState<Map<string, GroupOption[]>>(new Map());
  const [showSimulationError, setShowSimulationError] = useState<boolean>(false);

  useEffect(() => {
    setDefaultSimulationOptions(extractGroupOptionsFromCustomDashboardParameters(customDashboard?.custom_dashboard_parameters ?? []));
    if (value.length > 0 && value[0].filter?.filters) {
      const simulationId = value[0].filter.filters.find(f => f.key === 'base_simulation_side')?.values?.[0];
      setSimulationId(simulationId);
    }
    setLoader(false);
  }, []);

  const onChangeSeries = (series: Series[]) => {
    onChange(series);
    if (isSimulationFilterMandatory && !simulationId) {
      setShowSimulationError(true);
    } else {
      onSubmit();
    }
  };

  const onSimulationChange = (simulationId: string | undefined) => {
    setSimulationId(simulationId);
    setShowSimulationError(!simulationId);
    if (simulationId && value?.length > 0 && value[0].filter !== undefined) {
      updateSimulationFilterOnSeries(value, simulationId);
      onChange(value);
      onSubmit();
    }
  };

  if (loader) {
    return <Loader variant="inElement" />;
  }

  return (
    <div className={classes.container} style={{ gridTemplateColumns: `repeat(${visiblePerspectives.length}, 1fr)` }}>
      {visiblePerspectives.map((perspective) => {
        const isSelected = value.filter(v => v.filter?.filters?.find(f => f.values?.includes(perspective.type))).length > 0;
        const Icon = perspective.icon();
        const title = t(perspective.title);
        return (
          <Card
            key={perspective.title}
            variant="outlined"
            // A choice card in a dialog carries no outline: only the selected one does.
            style={{ borderColor: isSelected ? `${theme.palette.primary.main}` : 'transparent' }}
          >
            <CardActionArea
              onClick={() => onChangeSeries(getSeries(perspective.type, simulationId))}
              aria-label={title}
            >
              <CardContent className={classes.content}>
                <Icon color="primary" fontSize="large" />
                <Typography variant="h5">{title}</Typography>
                <Typography sx={{ textAlign: 'center' }}>{t(perspective.description)}</Typography>
              </CardContent>
            </CardActionArea>
          </Card>
        );
      })}
      <SimulationField
        label={t('Simulation')}
        required={isSimulationFilterMandatory}
        error={showSimulationError}
        value={simulationId ?? ''}
        className={classes.allWidth}
        onChange={onSimulationChange}
        searchOptionsConfig={{
          filterKey: SIMULATIONS,
          defaultValues: defaultSimulationOptions.get('base_simulation_side'),
        }}
      />
    </div>
  );
};

export default WidgetSecurityCoverageSeriesSelection;
