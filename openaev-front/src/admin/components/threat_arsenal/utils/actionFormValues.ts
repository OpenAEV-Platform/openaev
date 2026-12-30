import {
  type DetectionRemediationInput,
  type GuidanceContent,
  type ThreatArsenalActionCreateInput,
  type ThreatArsenalActionFullOutput,
  type ThreatArsenalRemediationInput,
  type ThreatArsenalRemediationOutput,
} from '../../../../utils/api-types';
import { type ThreatArsenalActionCreateCustomInput } from '../../../../utils/api-types-custom';
import { type DetectionRemediationForm } from '../../payloads/utils/payloadFormToPayloadInput';

export type ActionFormValues = Partial<ThreatArsenalActionCreateCustomInput> & {
  action_id?: string;
  payload_id?: string;
};

type ActionInput = Omit<ThreatArsenalActionCreateInput, 'action_source' | 'action_status'>;

const EMPTY_CONTENT: GuidanceContent = {
  guidance_summary: '',
  guidance_steps: [],
  guidance_prerequisites: [],
  guidance_impact: '',
  guidance_rollback: '',
  guidance_references: [],
};

export const EMPTY_REMEDIATION: ThreatArsenalRemediationInput = {
  threat_arsenal_remediation_patch_status: 'PATCH',
  threat_arsenal_remediation_base_criticality: 'UNKNOWN',
  threat_arsenal_remediation_title: '',
  threat_arsenal_remediation_no_patch_reason: '',
  threat_arsenal_remediation_content: EMPTY_CONTENT,
};

// Empty strings and lists instead of absent values, so the form fields are controlled from the start.
const toContentFormValues = (content: GuidanceContent): GuidanceContent => ({
  guidance_summary: content.guidance_summary ?? '',
  guidance_steps: content.guidance_steps ?? [],
  guidance_prerequisites: content.guidance_prerequisites ?? [],
  guidance_impact: content.guidance_impact ?? '',
  guidance_rollback: content.guidance_rollback ?? '',
  guidance_references: content.guidance_references ?? [],
});

// The API sends null, not an absent key, for an action without a visible remediation.
export const toRemediationFormValues = (remediation?: ThreatArsenalRemediationOutput | null): ThreatArsenalRemediationInput | undefined => (
  remediation
    ? {
        threat_arsenal_remediation_patch_status: remediation.threat_arsenal_remediation_patch_status,
        threat_arsenal_remediation_base_criticality: remediation.threat_arsenal_remediation_base_criticality,
        threat_arsenal_remediation_title: remediation.threat_arsenal_remediation_title,
        threat_arsenal_remediation_no_patch_reason: remediation.threat_arsenal_remediation_no_patch_reason ?? '',
        threat_arsenal_remediation_content: toContentFormValues(remediation.threat_arsenal_remediation_content),
      }
    : undefined
);

export const buildInitialValues
  = (action: ThreatArsenalActionFullOutput, actionName: string): ActionFormValues => {
    const remediations: Record<string, DetectionRemediationForm> = {};
    action.action_detection_remediations?.forEach((remediation) => {
      remediations[remediation.detection_remediation_security_platform ?? ''] = {
        content: remediation.detection_remediation_values ?? '',
        remediationId: remediation.detection_remediation_id ?? '',
        author_rule: remediation.author_rule,
      };
    });

    return {
      action_id: action.action_id,
      action_name: actionName,
      action_description: action.action_description,
      action_type: action.action_type as ThreatArsenalActionCreateCustomInput['action_type'],
      command_executor: action.command_executor as string | undefined,
      command_content: action.command_content as string | undefined,
      dns_resolution_hostname: action.dns_resolution_hostname as string | undefined,
      action_arguments: action.action_arguments?.map(arg => ({
        ...arg,
        type: String(arg.type) === 'targeted_asset' ? 'targeted-asset' : arg.type,
        description: arg.description ?? undefined,
        separator: arg.separator ?? undefined,
      })),
      action_prerequisites: action.action_prerequisites,
      file_drop_file: action.file_drop_file as string | undefined,
      action_attack_patterns: action.action_attack_patterns,
      action_tags: action.action_tags as string[] | undefined,
      action_expectations: action.action_expectations ?? ['PREVENTION', 'DETECTION'],
      action_expected_security_platforms: action.action_expected_security_platforms ?? {},
      action_execution_arch: action.action_execution_arch,
      action_output_parsers: action.action_output_parsers as ThreatArsenalActionCreateCustomInput['action_output_parsers'],
      action_platforms: action.action_platforms,
      executable_file: action.executable_file as string | undefined,
      action_cleanup_executor: action.action_cleanup_executor ?? '',
      action_cleanup_command: action.action_cleanup_command ?? '',
      remediations: remediations as ThreatArsenalActionCreateCustomInput['remediations'],
      action_domains: action.action_domains,
      action_remediation: toRemediationFormValues(action.action_remediation),
    } as ActionFormValues;
  };

const handleCleanupCommandValue = (cleanupCommand: string | null | undefined): string | null => (
  cleanupCommand === '' ? null : (cleanupCommand ?? null)
);

const handleCleanupExecutorValue = (
  cleanupExecutor: string | null | undefined,
  cleanupCommand: string | null | undefined,
): string | null => {
  if (cleanupExecutor !== '' && handleCleanupCommandValue(cleanupCommand) !== null) {
    return cleanupExecutor ?? null;
  }
  return null;
};

export const remediationsInput = (remediations: ThreatArsenalActionCreateCustomInput['remediations']): DetectionRemediationInput[] => (
  Object.entries((remediations ?? {}) as unknown as Record<string, DetectionRemediationForm>)
    .filter(([, remediation]) => remediation)
    .map(([platform, remediation]) => ({
      detection_remediation_security_platform: platform,
      detection_remediation_values: remediation.content,
      detection_remediation_id: remediation.remediationId,
      author_rule: remediation.author_rule,
    }))
);

export const toActionInput = (data: ThreatArsenalActionCreateCustomInput): ActionInput => ({
  ...data,
  action_cleanup_executor: handleCleanupExecutorValue(data.action_cleanup_executor, data.action_cleanup_command),
  action_cleanup_command: handleCleanupCommandValue(data.action_cleanup_command),
  action_detection_remediations: remediationsInput(data.remediations),
} as ActionInput);

interface RemediationReview {
  enabled: boolean;
  outdated: boolean;
  opened: boolean;
}

// Saving an outdated remediation the user opened marks it as reviewed, even unchanged.
export const isRemediationReviewed = ({ enabled, outdated, opened }: RemediationReview) => enabled && outdated && opened;

interface RemediationChange {
  changed: boolean;
  reviewed: boolean;
  saved?: ThreatArsenalRemediationOutput;
}

const toRemediationInput = (saved: ThreatArsenalRemediationOutput): ThreatArsenalRemediationInput => ({
  threat_arsenal_remediation_patch_status: saved.threat_arsenal_remediation_patch_status,
  threat_arsenal_remediation_base_criticality: saved.threat_arsenal_remediation_base_criticality,
  threat_arsenal_remediation_title: saved.threat_arsenal_remediation_title,
  threat_arsenal_remediation_no_patch_reason: saved.threat_arsenal_remediation_no_patch_reason,
  threat_arsenal_remediation_content: saved.threat_arsenal_remediation_content,
});

// A write needs Enterprise Edition, and a change of content makes the remediation the user's:
// it is sent only when the user changed or reviewed it.
export const withRemediationIf = <T extends { action_remediation?: ThreatArsenalRemediationInput }>(
  data: T,
  { changed, reviewed, saved }: RemediationChange,
): T => {
  const { action_remediation: remediation, ...rest } = data;
  if (changed && remediation) {
    return {
      ...data,
      action_remediation: {
        ...remediation,
        // "No patch" is an answer of XTM One only: a remediation the user changes becomes a patch,
        // and the backend refuses a reason when a patch exists.
        threat_arsenal_remediation_patch_status: 'PATCH',
        threat_arsenal_remediation_no_patch_reason: undefined,
        threat_arsenal_remediation_content: {
          ...remediation.threat_arsenal_remediation_content,
          // The form holds empty strings for what XTM One leaves null: one representation is stored.
          guidance_summary: remediation.threat_arsenal_remediation_content?.guidance_summary || undefined,
          guidance_impact: remediation.threat_arsenal_remediation_content?.guidance_impact || undefined,
          guidance_rollback: remediation.threat_arsenal_remediation_content?.guidance_rollback || undefined,
        },
      },
    } as T;
  }
  if (reviewed && saved) {
    // Sent as saved, not as the form fills it (empty strings for nulls): the backend sees no change
    // and keeps the author.
    return {
      ...rest,
      action_remediation: toRemediationInput(saved),
    } as unknown as T;
  }
  return rest as unknown as T;
};
