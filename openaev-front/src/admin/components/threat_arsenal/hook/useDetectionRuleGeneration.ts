import { useFormContext } from 'react-hook-form';

import { postDetectionRemediationAIRulesByPayload } from '../../../../actions/detection-remediation/detectionremediation-action';
import { payloadFormToPayloadInputForAI, trackedFields } from '../../payloads/utils/payloadFormToPayloadInput';
import { type SnapshotEditionRemediationType } from '../utils/SnapshotRemediationContext';
import { useSnapshotRemediation } from '../utils/useSnapshotRemediation';

// Asks XTM One for the detection rule of a security platform, from the action being edited. The snapshot keeps
// the action the rule was written for, so that a later change marks the rule as outdated.
const useDetectionRuleGeneration = () => {
  const { getValues } = useFormContext();
  const { setSnapshot } = useSnapshotRemediation();

  const updateSnapshot = (platformId: string, changes: SnapshotEditionRemediationType) => setSnapshot(
    prev => new Map(prev ?? []).set(platformId, {
      ...prev?.get(platformId),
      ...changes,
    }),
  );

  const setLoading = (platformId: string, isLoading: boolean) => updateSnapshot(platformId, {
    isLoading,
    AIRules: getValues(`remediations.${platformId}`)?.content,
  });

  const generate = (platformId: string, agentSlug?: string): Promise<string> => {
    updateSnapshot(platformId, {
      trackedFields: structuredClone(getValues(trackedFields)),
      isLoading: true,
    });
    return postDetectionRemediationAIRulesByPayload(platformId, payloadFormToPayloadInputForAI(getValues()), agentSlug)
      .then(({ data }: { data: { rules: string } }) => data.rules)
      .finally(() => setLoading(platformId, false));
  };

  return {
    generate,
    setLoading,
  };
};

export default useDetectionRuleGeneration;
