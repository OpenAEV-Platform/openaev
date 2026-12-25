import { Button, Menu, MenuContent, MenuItem, MenuTrigger } from '@filigran/design-system';
import { FileDownloadOutlined, KeyboardArrowDown } from '@mui/icons-material';
import { type FunctionComponent, useState } from 'react';

import { exportAttackPathResults } from '../../../../../actions/attack-path/attack-path-actions';
import { useFormatter } from '../../../../../components/i18n';
import useEnterpriseEdition from '../../../../../utils/hooks/useEnterpriseEdition';
import { download } from '../../../../../utils/utils';
import { exportChokepointsCsv } from './attack-path-chokepoints-csv';
import { type AttackPathEndpointRow } from './AttackPathTableView';

interface Props {
  // The run shown; without one there are no results to export.
  simulationId?: string;
  hasExecutions: boolean;
  chokepointRows: AttackPathEndpointRow[];
  chokepointTypeColumns: string[];
  view: 'graph' | 'table';
  // Omitted while the graph has nothing to draw.
  onExportPng?: () => void;
  exportingPng: boolean;
}

interface ItemTextProps {
  label: string;
  hint: string;
}

const FALLBACK_FILE_NAME = 'attack-path-results.csv';

// A row's label over one line saying what the file holds, or why the row is disabled: a disabled
// row ignores the pointer, so a tooltip on it would never show.
const ItemText = ({ label, hint }: ItemTextProps) => (
  <span style={{
    display: 'flex',
    flexDirection: 'column',
  }}
  >
    <span>{label}</span>
    <span className="content-caption text-default-secondary">{hint}</span>
  </span>
);

// Every export of the attack path behind one header button, so the button keeps its place when the
// view changes. The results file is Enterprise Edition only: without a validated licence, picking it
// opens the Enterprise Edition dialog instead.
const AttackPathExportMenu: FunctionComponent<Props> = ({
  simulationId,
  hasExecutions,
  chokepointRows,
  chokepointTypeColumns,
  view,
  onExportPng,
  exportingPng,
}) => {
  const { t } = useFormatter();
  const { isValidated, openDialog, setEEFeatureDetectedInfo } = useEnterpriseEdition();
  const [exportingResults, setExportingResults] = useState(false);

  const exportResults = (id: string) => {
    if (!isValidated) {
      setEEFeatureDetectedInfo(t('Export results as CSV'));
      openDialog();
      return;
    }
    setExportingResults(true);
    exportAttackPathResults(id)
      .then((result) => {
        const contentDisposition = result.headers['content-disposition']?.toString() ?? '';
        const fileName = contentDisposition.match(/filename\s*=\s*"?([^";]+)"?/i)?.[1] ?? FALLBACK_FILE_NAME;
        download(result.data, fileName, result.headers['content-type']?.toString());
      })
      .catch(() => {})
      .finally(() => setExportingResults(false));
  };

  let pngHint = t('The whole graph');
  if (view !== 'graph') {
    pngHint = t('Graph view only');
  } else if (!onExportPng) {
    pngHint = t('Nothing to export yet');
  }

  return (
    <Menu>
      <MenuTrigger asChild>
        <Button
          type="button"
          priority="secondary"
          startIcon={<FileDownloadOutlined fontSize="small" />}
          endIcon={<KeyboardArrowDown fontSize="small" />}
          loading={exportingResults || exportingPng}
          style={{ flexShrink: 0 }}
        >
          {t('Export')}
        </Button>
      </MenuTrigger>
      <MenuContent align="end">
        {simulationId && (
          <MenuItem disabled={!hasExecutions} onSelect={() => exportResults(simulationId)}>
            <ItemText
              label={t('Results (CSV)')}
              hint={hasExecutions ? t('One row per execution') : t('Available once the simulation has executions')}
            />
          </MenuItem>
        )}
        <MenuItem
          disabled={chokepointRows.length === 0}
          onSelect={() => exportChokepointsCsv(chokepointRows, chokepointTypeColumns, t)}
        >
          <ItemText
            label={t('Chokepoints (CSV)')}
            hint={chokepointRows.length > 0 ? t('One row per exposed endpoint') : t('No exposed endpoints')}
          />
        </MenuItem>
        <MenuItem disabled={view !== 'graph' || !onExportPng} onSelect={onExportPng}>
          <ItemText label={t('Graph image (PNG)')} hint={pngHint} />
        </MenuItem>
      </MenuContent>
    </Menu>
  );
};

export default AttackPathExportMenu;
