import { beforeEach, describe, expect, it, vi } from 'vitest';

const {
  mockSimplePostCall,
  mockNotifyErrorHandler,
} = vi.hoisted(() => ({
  mockSimplePostCall: vi.fn(),
  mockNotifyErrorHandler: vi.fn(),
}));

vi.mock('../../../utils/Action', () => ({ simplePostCall: mockSimplePostCall }));
vi.mock('../../../utils/error/errorHandlerUtil', () => ({ notifyErrorHandler: mockNotifyErrorHandler }));

import postImportFile from '../../../actions/import/import-actions';
import { ImportFileError } from '../../../components/common/import/import-report-types';

describe('postImportFile', () => {
  beforeEach(() => {
    mockSimplePostCall.mockReset();
    mockNotifyErrorHandler.mockReset();
  });

  it('returns null when the call returns no report', async () => {
    // Arrange
    mockSimplePostCall.mockResolvedValue({ data: '' });

    // Act
    const result = await postImportFile('/api/import', new FormData());

    // Assert
    expect(result).toBeNull();
  });

  it('turns a 400 into an ImportFileError carrying the server message, with no generic notification', async () => {
    // Arrange
    mockSimplePostCall.mockRejectedValue({
      status: 400,
      message: 'The file is empty',
    });

    // Act / Assert
    await expect(postImportFile('/api/import', new FormData())).rejects.toThrow(new ImportFileError('The file is empty'));
    expect(mockNotifyErrorHandler).not.toHaveBeenCalled();
  });

  it('notifies and rethrows any other failure', async () => {
    // Arrange
    const error = {
      status: 403,
      message: 'Forbidden',
    };
    mockSimplePostCall.mockRejectedValue(error);

    // Act / Assert
    await expect(postImportFile('/api/import', new FormData())).rejects.toBe(error);
    expect(mockNotifyErrorHandler).toHaveBeenCalledWith(error);
  });
});
