import { Chip } from '@filigran/design-system';
import { useTheme } from '@mui/material';
import { useNavigate } from 'react-router';

import { importEndpoints } from '../../../../actions/assets/endpoint-actions';
import ImportReportDialog from '../../../../components/common/import/ImportReportDialog';
import useImportReport from '../../../../components/common/import/useImportReport';
import ImportUploader from '../../../../components/common/ImportUploader';
import { useFormatter } from '../../../../components/i18n';
import { markingLabel } from '../../../../utils/markings';
import endpointImportReasons from './endpoint-import-reasons';

const ImportUploaderEndpoints = () => {
  const navigate = useNavigate();
  const { t } = useFormatter();
  const theme = useTheme();
  const { loading, result, handleUpload, close, dialogProps } = useImportReport(
    importEndpoints,
    endpointImportReasons(t),
    (report) => {
      // Without the marking feature the import returns no report: reload the list straight away.
      if (!report) {
        navigate(0);
      }
    },
  );

  // The list is reloaded once the report is closed, so the report stays readable meanwhile.
  const handleClose = () => {
    close();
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
        {...dialogProps}
        onClose={handleClose}
        title={t('Import endpoints')}
        report={result?.endpoint_import_report ?? null}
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
