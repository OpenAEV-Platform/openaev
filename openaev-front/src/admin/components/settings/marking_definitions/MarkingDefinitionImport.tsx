import { type FunctionComponent } from 'react';

import { importMarkingDefinitions } from '../../../../actions/marking_definitions/marking-definition-actions';
import ImportReportDialog from '../../../../components/common/import/ImportReportDialog';
import useImportReport from '../../../../components/common/import/useImportReport';
import ImportUploader from '../../../../components/common/ImportUploader';
import { useFormatter } from '../../../../components/i18n';
import markingDefinitionImportReasons from './marking-definition-import-reasons';

interface Props { onImported: () => void }

const MarkingDefinitionImport: FunctionComponent<Props> = ({ onImported }) => {
  const { t } = useFormatter();
  const { loading, result, handleUpload, close, dialogProps } = useImportReport(
    (_formData, file) => importMarkingDefinitions(file),
    markingDefinitionImportReasons(t),
    (report) => {
      if ((report?.import_created ?? 0) > 0) {
        onImported();
      }
    },
  );

  return (
    <>
      <ImportUploader
        title={t('Import marking definitions')}
        handleUpload={handleUpload}
        fileAccepted=".csv"
        disabled={loading}
      />
      <ImportReportDialog
        {...dialogProps}
        onClose={close}
        title={t('Import marking definitions')}
        report={result}
        columnLabels={{
          type: t('Type'),
          definition: t('Definition'),
          color: t('Color'),
          order: t('Order'),
        }}
        downloadFileName="MarkingDefinitionsSkipped.csv"
      />
    </>
  );
};

export default MarkingDefinitionImport;
