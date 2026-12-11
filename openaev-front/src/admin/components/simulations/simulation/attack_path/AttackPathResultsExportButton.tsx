import { IconButton, Spinner, Tooltip, TooltipContent, TooltipTrigger } from '@filigran/design-system';
import { FileDownloadOutlined } from '@mui/icons-material';
import { type FunctionComponent, useState } from 'react';

import { exportAttackPathResults } from '../../../../../actions/attack-path/attack-path-actions';
import { useFormatter } from '../../../../../components/i18n';
import useEnterpriseEdition from '../../../../../utils/hooks/useEnterpriseEdition';
import { download } from '../../../../../utils/utils';

interface Props {
  simulationId: string;
  disabled: boolean;
}

const FALLBACK_FILE_NAME = 'attack-path-results.csv';

// Downloads the results of the simulation, one row per execution. Enterprise Edition only: without a
// validated licence the click opens the Enterprise Edition dialog instead.
const AttackPathResultsExportButton: FunctionComponent<Props> = ({ simulationId, disabled }) => {
  const { t } = useFormatter();
  const { isValidated, openDialog, setEEFeatureDetectedInfo } = useEnterpriseEdition();
  const [exporting, setExporting] = useState(false);
  const label = t('Export results as CSV');

  const exportResults = () => {
    if (!isValidated) {
      setEEFeatureDetectedInfo(label);
      openDialog();
      return;
    }
    setExporting(true);
    exportAttackPathResults(simulationId)
      .then((result) => {
        const contentDisposition = result.headers['content-disposition']?.toString() ?? '';
        const fileName = contentDisposition.match(/filename\s*=\s*"?([^";]+)"?/i)?.[1] ?? FALLBACK_FILE_NAME;
        download(result.data, fileName, result.headers['content-type']?.toString());
      })
      .catch(() => {})
      .finally(() => setExporting(false));
  };

  return (
    <Tooltip>
      <TooltipTrigger asChild>
        <span>
          <IconButton
            priority="secondary"
            size="md"
            aria-label={label}
            icon={exporting ? <Spinner size="sm" /> : <FileDownloadOutlined fontSize="small" />}
            onClick={exportResults}
            disabled={disabled || exporting}
          />
        </span>
      </TooltipTrigger>
      <TooltipContent>{label}</TooltipContent>
    </Tooltip>
  );
};

export default AttackPathResultsExportButton;
