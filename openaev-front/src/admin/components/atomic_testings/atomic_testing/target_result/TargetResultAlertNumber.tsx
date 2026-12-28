import { Button, Tooltip, TooltipContent, TooltipTrigger } from '@filigran/design-system';
import { Typography } from '@mui/material';
import { type FunctionComponent, type MouseEvent, useEffect, useState } from 'react';

import { getAlertLinksCount } from '../../../../../actions/atomic_testings/atomic-testing-actions';
import { type InjectExpectationResult, type InjectExpectationTraceCountOutput } from '../../../../../utils/api-types';
import { formatTraceCount } from './expectationTraceLabels';

interface Props {
  injectExpectationId: string;
  expectationResult: InjectExpectationResult;
  // Translated tooltip of the button opening the alerts dialog.
  showLabel: string;
  onShowAlerts?: () => void;
}

// Alert count for a security-platform result line. When alerts exist, renders
// a small primary button opening the alerts dialog; otherwise a plain "0".
const TargetResultAlertNumber: FunctionComponent<Props> = ({
  injectExpectationId,
  expectationResult,
  showLabel,
  onShowAlerts,
}) => {
  const [traceCount, setTraceCount] = useState<InjectExpectationTraceCountOutput>();

  useEffect(() => {
    getAlertLinksCount(
      injectExpectationId, expectationResult.sourceId,
      expectationResult.sourceType)
      .then((result: { data: InjectExpectationTraceCountOutput }) => setTraceCount(result.data));
  }, [injectExpectationId, expectationResult.sourceId, expectationResult.sourceType]);

  const handleClick = (event: MouseEvent<HTMLButtonElement>) => {
    event.stopPropagation();
    onShowAlerts?.();
  };

  const alertLinksNumber = traceCount?.expectation_trace_count ?? 0;
  const label = formatTraceCount(alertLinksNumber, traceCount?.expectation_trace_count_truncated);

  if (!alertLinksNumber || !onShowAlerts) {
    return (
      <Typography sx={{
        fontSize: 13,
        fontVariantNumeric: 'tabular-nums',
      }}
      >
        {label}
      </Typography>
    );
  }

  return (
    <Tooltip>
      <TooltipTrigger asChild>
        <Button type="button" size="sm" onClick={handleClick} style={{ minWidth: 32 }}>
          {label}
        </Button>
      </TooltipTrigger>
      <TooltipContent>{showLabel}</TooltipContent>
    </Tooltip>
  );
};

export default TargetResultAlertNumber;
