import { IconButton, Text, Tooltip, TooltipContent, TooltipTrigger } from '@filigran/design-system';
import { OpenInNewOutlined } from '@mui/icons-material';
import { ListItemButton } from '@mui/material';
import { alpha, useTheme } from '@mui/material/styles';
import { Link } from 'react-router';

import { useFormatter } from '../../../../components/i18n';
import ItemMarkings from '../../../../components/ItemMarkings';
import { XtmOneRowMark } from '../../../../components/xtm/XtmOnePivot';
import { OpenCrqRowMark } from '../../../../components/xtm/XtmOpenCrq';
import { OpenCtiRowMark } from '../../../../components/xtm/XtmPivot';
import type { InjectTarget } from '../../../../utils/api-types';
import { getTargetOverviewLabel, getTargetOverviewUrl } from '../../../../utils/target/TargetUtils';
import { useIsFeatureEnabled } from '../../../../utils/utils';
import NewAtomicTestingResult from './NewAtomicTestingResult';
import TargetIcon from './TargetIcon';

interface Props {
  selected?: boolean;
  onClick: (target: InjectTarget) => void;
  target: InjectTarget;
}

const NewTargetListItem: React.FC<Props> = ({ onClick, target, selected }) => {
  const theme = useTheme();
  const { t } = useFormatter();
  const handleItemClick = () => {
    onClick(target);
  };

  const overviewUrl = getTargetOverviewUrl(target);
  const overviewLabel = t(getTargetOverviewLabel(target));
  const markingIds = useIsFeatureEnabled('MARKING') ? target.target_markings ?? [] : [];

  return (
    <ListItemButton
      onClick={handleItemClick}
      selected={selected}
      sx={{
        'paddingBlock': 1,
        'paddingInline': 1.5,
        'gap': 1.5,
        'borderLeft': `2px solid ${selected ? theme.palette.primary.main : 'transparent'}`,
        '&.Mui-selected': { backgroundColor: alpha(theme.palette.primary.main, 0.08) },
        '&.Mui-selected:hover': { backgroundColor: alpha(theme.palette.primary.main, 0.12) },
        // The pivot action stays discoverable without relying on hover alone
        // (hover does not exist on touch): it is revealed on hover, on keyboard
        // focus, and is always shown on the selected row.
        '& .target-open-overview': {
          opacity: 0,
          transition: 'opacity 0.15s',
        },
        '&:hover .target-open-overview, &:focus-within .target-open-overview': { opacity: 1 },
        '&.Mui-selected .target-open-overview': { opacity: 1 },
      }}
    >
      <TargetIcon target={target} />
      <div style={{
        flex: 1,
        minWidth: 0,
        display: 'flex',
        alignItems: 'center',
        gap: 8,
      }}
      >
        <Text
          variant="content-compact-bold"
          style={{
            minWidth: 0,
            whiteSpace: 'nowrap',
            overflow: 'hidden',
            textOverflow: 'ellipsis',
          }}
        >
          {target?.target_name}
        </Text>
        {target.target_type === 'ASSETS' && (
          <>
            <XtmOneRowMark kind="assets" objectKey={target.target_hostname} sourceUrl={target.target_external_reference} />
            <OpenCtiRowMark kind="assets" objectKey={target.target_hostname} sourceUrl={target.target_external_reference} />
            <OpenCrqRowMark kind="assets" objectKey={target.target_hostname} sourceUrl={target.target_external_reference} />
          </>
        )}
        {markingIds.length > 0 && <ItemMarkings markingIds={markingIds} limit={1} />}
      </div>
      {overviewUrl && (
        <Tooltip>
          <TooltipTrigger asChild>
            <IconButton
              asChild
              icon={<OpenInNewOutlined fontSize="small" />}
              className="target-open-overview"
              onClick={event => event.stopPropagation()}
              aria-label={overviewLabel}
              priority="tertiary"
              size="sm"
            >
              <Link to={overviewUrl} />
            </IconButton>
          </TooltipTrigger>
          {overviewLabel && <TooltipContent>{overviewLabel}</TooltipContent>}
        </Tooltip>
      )}
      <NewAtomicTestingResult target={target} />
    </ListItemButton>
  );
};

export default NewTargetListItem;
