import type { LabRunOutput } from '../../utils/api-types';

export interface LabRunHelper { getLabRunOfInject: (injectId: string) => LabRunOutput | undefined }
