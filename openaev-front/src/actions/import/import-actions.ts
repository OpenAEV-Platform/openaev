import { ImportFileError } from '../../components/common/import/import-report-types';
import { simplePostCall } from '../../utils/Action';
import { type Error as ApiError, notifyErrorHandler } from '../../utils/error/errorHandlerUtil';

// Posts a file to import and returns its report, or null when the call returns none. A 400 is a
// file-level failure (unreadable or empty file, missing column, too many rows...): the generic error
// notification is turned off for it, and the message is shown in the report dialog as an
// ImportFileError. Any other failure keeps the generic notification.
const postImportFile = <R>(uri: string, formData: FormData): Promise<R | null> => {
  return simplePostCall(uri, formData, undefined, false)
    .then(response => (response.data as R) || null)
    .catch((error: ApiError) => {
      if (error.status === 400 && error.message) {
        throw new ImportFileError(error.message);
      }
      notifyErrorHandler(error);
      throw error;
    });
};

export default postImportFile;
