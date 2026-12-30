import { type FunctionComponent } from 'react';

import { XtmOneRowMark } from './XtmOnePivot';
import { OpenCrqRowMark } from './XtmOpenCrq';
import { OpenCtiRowMark } from './XtmPivot';

interface Props {
  hostname: string | null | undefined;
  sourceUrl?: string | null;
}

const AssetRowMarks: FunctionComponent<Props> = ({ hostname, sourceUrl }) => (
  <>
    <XtmOneRowMark kind="assets" objectKey={hostname} sourceUrl={sourceUrl} />
    <OpenCtiRowMark kind="assets" objectKey={hostname} sourceUrl={sourceUrl} />
    <OpenCrqRowMark kind="assets" objectKey={hostname} sourceUrl={sourceUrl} />
  </>
);

export default AssetRowMarks;
