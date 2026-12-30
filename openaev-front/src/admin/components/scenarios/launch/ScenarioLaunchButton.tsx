import { Button, Tooltip, TooltipContent, TooltipTrigger } from '@filigran/design-system';
import { PlayArrowOutlined } from '@mui/icons-material';
import { type FunctionComponent } from 'react';

import { type LaunchTarget } from './launchTarget';
import useScenarioLaunch from './useScenarioLaunch';

interface Props {
  scenario: LaunchTarget;
  label: string;
  tooltip?: string;
  disabled?: boolean;
  onLaunched?: () => void;
}

// A launch button with its own launch check drawer.
const ScenarioLaunchButton: FunctionComponent<Props> = ({ scenario, label, tooltip, disabled, onLaunched }) => {
  const { launch, launchDrawer } = useScenarioLaunch(onLaunched);
  const button = (
    <span className="inline-flex">
      <Button type="button" startIcon={<PlayArrowOutlined fontSize="small" />} disabled={disabled} onClick={() => launch(scenario)}>
        {label}
      </Button>
    </span>
  );

  return (
    <>
      {tooltip
        ? (
            <Tooltip>
              <TooltipTrigger asChild>{button}</TooltipTrigger>
              <TooltipContent>{tooltip}</TooltipContent>
            </Tooltip>
          )
        : button}
      {/* Outside the tooltip: the drawer's events would bubble to its trigger. */}
      {launchDrawer}
    </>
  );
};

export default ScenarioLaunchButton;
