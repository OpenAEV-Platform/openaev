import { z } from 'zod';

import { CRITICALITY_OPTIONS } from '../../assets/asset-categories';

/** The remediation of an action, as the Remediation tab edits it. */
const remediationSchema = (t: (key: string) => string) => z.object({
  threat_arsenal_remediation_patch_status: z.enum(['PATCH', 'NO_PATCH']),
  threat_arsenal_remediation_base_criticality: z.enum(CRITICALITY_OPTIONS),
  threat_arsenal_remediation_title: z.string().min(1, { error: t('Should not be empty') }),
  threat_arsenal_remediation_no_patch_reason: z.string().optional(),
  threat_arsenal_remediation_content: z.object({
    guidance_summary: z.string().optional(),
    // Steps come from XTM One, which leaves their details null.
    guidance_steps: z.array(z.object({
      step_title: z.string().min(1, { error: t('Should not be empty') }),
      step_description: z.string().nullish(),
      step_command: z.string().nullish(),
      step_change_risk: z.enum(['LOW', 'MEDIUM', 'HIGH']).nullish(),
      step_change_risk_reason: z.string().nullish(),
    })).optional(),
    guidance_prerequisites: z.string().min(1, { error: t('Should not be empty') }).array().optional(),
    guidance_impact: z.string().optional(),
    guidance_rollback: z.string().optional(),
    guidance_references: z.array(z.object({
      reference_label: z.string().nullish(),
      reference_url: z.url({
        protocol: /^https?$/,
        error: t('Invalid URL'),
      }),
    })).optional(),
  }).optional(),
});

export default remediationSchema;
