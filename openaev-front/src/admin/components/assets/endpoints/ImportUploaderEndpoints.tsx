import { Chip } from '@filigran/design-system';
import { useTheme } from '@mui/material';
import { useState } from 'react';
import { useNavigate } from 'react-router';

import { importEndpoints } from '../../../../actions/assets/endpoint-actions';
import { ImportFileError, type ImportRowReason } from '../../../../components/common/import/import-report-types';
import ImportReportDialog from '../../../../components/common/import/ImportReportDialog';
import ImportUploader from '../../../../components/common/ImportUploader';
import { useFormatter } from '../../../../components/i18n';
import { type EndpointImportReport } from '../../../../utils/api-types';
import { markingLabel } from '../../../../utils/markings';
import { type MarkingDefinitionImportReason } from '../../settings/marking_definitions/marking-definition-import-reasons';
import endpointImportReasons from './endpoint-import-reasons';

const ImportUploaderEndpoints = () => {
  const navigate = useNavigate();
  const { t } = useFormatter();
  const theme = useTheme();
  const [loading, setLoading] = useState(false);
  const [open, setOpen] = useState(false);
  const [result, setResult] = useState<EndpointImportReport | null>(null);
  const [fileError, setFileError] = useState<string | null>(null);

  const reasons = endpointImportReasons(t);
  const reasonEntries = Object.entries(reasons) as [ImportRowReason, MarkingDefinitionImportReason][];
  const reasonLabels = Object.fromEntries(reasonEntries.map(([reason, { label }]) => [reason, label]));
  const reasonSeverities = Object.fromEntries(reasonEntries.flatMap(([reason, { severity }]) => severity ? [[reason, severity]] : []));

  const handleUpload = (formData: FormData) => {
    setLoading(true);
    setResult(null);
    setFileError(null);
    return importEndpoints(formData)
      .then((report) => {
        // Without the marking feature the import returns no report: reload the list straight away.
        if (!report) {
          navigate(0);
          return;
        }
        setResult(report);
        setOpen(true);
      })
      .catch((error: unknown) => {
        // A file-level failure imports nothing: show it in the report dialog. Any other failure was
        // already notified by the API layer.
        if (error instanceof ImportFileError) {
          setFileError(error.message);
          setOpen(true);
        }
      })
      .finally(() => setLoading(false));
  };

  // The list is reloaded once the report is closed, so the report stays readable meanwhile.
  const handleClose = () => {
    setOpen(false);
    if ((result?.endpoint_import_report.import_created ?? 0) > 0) {
      navigate(0);
    }
  };

  const createdMarkings = result?.endpoint_import_created_markings ?? [];

  return (
    <>
      <ImportUploader
        title={t('Import endpoints')}
        handleUpload={handleUpload}
        fileAccepted=".csv"
        disabled={loading}
      />
      <ImportReportDialog
        open={open}
        onClose={handleClose}
        title={t('Import endpoints')}
        report={result?.endpoint_import_report ?? null}
        fileError={fileError}
        columnLabels={{
          asset_name: t('Name'),
          asset_description: t('Description'),
          asset_hostname: t('Hostname'),
          asset_ips: t('IP Addresses'),
          endpoint_platform: t('Platform'),
          endpoint_arch: t('Architecture'),
          asset_mac_addresses: t('MAC Addresses'),
          asset_tags: t('Tags'),
          endpoint_is_eol: t('End of Life'),
          asset_category: t('Category'),
          asset_subcategory: t('Subcategory'),
          asset_url: t('URL'),
          asset_internet_facing: t('Internet-facing'),
          asset_marking_definitions: t('Markings'),
        }}
        reasonLabels={reasonLabels}
        reasonSeverities={reasonSeverities}
        rowMessage={row => (row.import_row_reason ? reasons[row.import_row_reason]?.message(row.import_row_params) ?? null : null)}
        downloadFileName="EndpointsSkipped.csv"
        summary={createdMarkings.length > 0 && (
          <div style={{
            display: 'flex',
            flexWrap: 'wrap',
            alignItems: 'center',
            gap: theme.spacing(1),
          }}
          >
            <span>{`${t('Markings created')}:`}</span>
            {createdMarkings.map(marking => (
              <Chip key={`${marking.marking_definition_type}-${marking.marking_definition_definition}`} label={markingLabel(marking)} color={marking.marking_definition_color} style={{ maxWidth: '100%' }} />
            ))}
          </div>
        )}
      />
    </>
  );
};

export default ImportUploaderEndpoints;
