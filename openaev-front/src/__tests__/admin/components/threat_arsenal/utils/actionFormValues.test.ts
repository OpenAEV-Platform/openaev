import { describe, expect, it } from 'vitest';

import {
  buildInitialValues,
  isRemediationReviewed,
  remediationsInput,
  toActionInput,
  withRemediationIf,
} from '../../../../../admin/components/threat_arsenal/utils/actionFormValues';
import {
  type DetectionRemediation,
  type ThreatArsenalActionFullOutput,
  type ThreatArsenalRemediationInput,
  type ThreatArsenalRemediationOutput,
} from '../../../../../utils/api-types';
import { type ThreatArsenalActionCreateCustomInput } from '../../../../../utils/api-types-custom';

const aRemediation = (platform: string, values: string): DetectionRemediation => ({
  author_rule: 'HUMAN',
  detection_remediation_id: `remediation-${platform}`,
  detection_remediation_payload_id: 'payload-1',
  detection_remediation_security_platform: platform,
  detection_remediation_values: values,
});

const anAction = (overrides: Partial<ThreatArsenalActionFullOutput> = {}) => ({
  action_id: 'action-1',
  action_type: 'Command',
  command_executor: 'bash',
  command_content: 'whoami',
  ...overrides,
}) as ThreatArsenalActionFullOutput;

const aSavedRemediation = (overrides: Partial<ThreatArsenalRemediationOutput> = {}): ThreatArsenalRemediationOutput => ({
  threat_arsenal_remediation_id: 'remediation-1',
  threat_arsenal_remediation_author: 'AI',
  threat_arsenal_remediation_outdated: false,
  threat_arsenal_remediation_updated_at: '2026-12-01T00:00:00Z',
  threat_arsenal_remediation_patch_status: 'PATCH',
  threat_arsenal_remediation_base_criticality: 'HIGH',
  threat_arsenal_remediation_title: 'Disable RC4 for Kerberos',
  threat_arsenal_remediation_content: {
    guidance_steps: [{ step_title: 'Set AES only' }],
    guidance_prerequisites: ['Domain admin rights'],
  },
  ...overrides,
});

const withRemediation = (remediation: ThreatArsenalRemediationInput) => ({
  ...anAction(),
  action_name: 'An action',
  action_remediation: remediation,
}) as unknown as ThreatArsenalActionCreateCustomInput;

const roundTrip = (action: ThreatArsenalActionFullOutput) => toActionInput(
  buildInitialValues(action, 'An action') as ThreatArsenalActionCreateCustomInput,
);

describe('actionFormValues', () => {
  it('given an action with remediations should send them back unchanged', () => {
    // Arrange
    const remediations = [aRemediation('splunk', 'index=main'), aRemediation('sentinel', 'SecurityEvent')];

    // Act
    const input = roundTrip(anAction({ action_detection_remediations: remediations }));

    // Assert
    expect(input.action_detection_remediations).toEqual(remediations.map(remediation => ({
      detection_remediation_security_platform: remediation.detection_remediation_security_platform,
      detection_remediation_values: remediation.detection_remediation_values,
      detection_remediation_id: remediation.detection_remediation_id,
      author_rule: remediation.author_rule,
    })));
  });

  it('given a remediation left empty in the form should not send it', () => {
    // Arrange
    const remediations = {
      splunk: {
        content: 'index=main',
        remediationId: 'remediation-splunk',
        author_rule: 'AI',
      },
      sentinel: undefined,
    } as unknown as ThreatArsenalActionCreateCustomInput['remediations'];

    // Act
    const inputs = remediationsInput(remediations);

    // Assert
    expect(inputs.map(input => input.detection_remediation_security_platform)).toEqual(['splunk']);
  });

  describe.each([
    {
      cleanup: 'an executor and a command',
      executor: 'sh',
      command: 'rm /tmp/x',
      expectedExecutor: 'sh',
      expectedCommand: 'rm /tmp/x',
    },
    {
      cleanup: 'no executor and no command',
      executor: undefined,
      command: undefined,
      expectedExecutor: null,
      expectedCommand: null,
    },
    {
      cleanup: 'an executor without command',
      executor: 'sh',
      command: undefined,
      expectedExecutor: null,
      expectedCommand: null,
    },
  ])('given a cleanup with $cleanup', ({ executor, command, expectedExecutor, expectedCommand }) => {
    it('should send the cleanup the API expects', () => {
      // Arrange
      const action = anAction({
        action_cleanup_executor: executor,
        action_cleanup_command: command,
      });

      // Act
      const input = roundTrip(action);

      // Assert
      expect(input.action_cleanup_executor).toBe(expectedExecutor);
      expect(input.action_cleanup_command).toBe(expectedCommand);
    });
  });

  describe('remediation', () => {
    it('given a saved remediation should fill the form without what the server sets', () => {
      // Act
      const values = buildInitialValues(anAction({ action_remediation: aSavedRemediation() }), 'An action');

      // Assert
      expect(values.action_remediation).toEqual({
        threat_arsenal_remediation_patch_status: 'PATCH',
        threat_arsenal_remediation_base_criticality: 'HIGH',
        threat_arsenal_remediation_title: 'Disable RC4 for Kerberos',
        threat_arsenal_remediation_no_patch_reason: '',
        threat_arsenal_remediation_content: {
          guidance_summary: '',
          guidance_steps: [{ step_title: 'Set AES only' }],
          guidance_prerequisites: ['Domain admin rights'],
          guidance_impact: '',
          guidance_rollback: '',
          guidance_references: [],
        },
      });
    });

    it('given an action without remediation should leave the form empty', () => {
      // Act
      const values = buildInitialValues(anAction(), 'An action');

      // Assert
      expect(values.action_remediation).toBeUndefined();
    });

    // The API sends null, not an absent key, when no remediation is visible (none, no license, flag off).
    it('given an action whose remediation is null should leave the form empty', () => {
      // Act
      const values = buildInitialValues(anAction({ action_remediation: null as unknown as undefined }), 'An action');

      // Assert
      expect(values.action_remediation).toBeUndefined();
    });

    it('given a changed remediation with empty text should send them absent, as XTM One stores them', () => {
      // Arrange
      const saved = aSavedRemediation();
      const data = buildInitialValues(anAction({ action_remediation: saved }), 'An action') as ThreatArsenalActionCreateCustomInput;

      // Act
      const input = withRemediationIf(data, {
        changed: true,
        reviewed: false,
      });

      // Assert
      const content = input.action_remediation?.threat_arsenal_remediation_content;
      expect(content?.guidance_summary).toBeUndefined();
      expect(content?.guidance_impact).toBeUndefined();
      expect(content?.guidance_rollback).toBeUndefined();
      expect(content?.guidance_steps).toEqual([{ step_title: 'Set AES only' }]);
    });

    it('given a remediation not to send should drop it', () => {
      // Arrange
      const data = withRemediation({ threat_arsenal_remediation_title: 'Disable RC4 for Kerberos' });

      // Act
      const input = withRemediationIf(data, {
        changed: false,
        reviewed: false,
      });

      // Assert
      expect('action_remediation' in input).toBe(false);
    });

    // "No patch" is an answer of XTM One: a remediation the user changes becomes a patch.
    describe.each([false, true])('given a changed no patch remediation, reviewed %s', (reviewed) => {
      it('should send it as a patch without reason', () => {
        // Arrange
        const data = withRemediation({
          threat_arsenal_remediation_patch_status: 'NO_PATCH',
          threat_arsenal_remediation_title: 'Kerberoasting',
          threat_arsenal_remediation_no_patch_reason: 'Kerberos works this way by design',
        });

        // Act
        const input = withRemediationIf(data, {
          changed: true,
          reviewed,
        });

        // Assert
        expect(input.action_remediation?.threat_arsenal_remediation_patch_status).toBe('PATCH');
        expect(input.action_remediation?.threat_arsenal_remediation_no_patch_reason).toBeUndefined();
      });
    });

    it('given a remediation only reviewed should send it as saved, so it keeps its author', () => {
      // Arrange
      const saved = aSavedRemediation({
        threat_arsenal_remediation_patch_status: 'NO_PATCH',
        threat_arsenal_remediation_no_patch_reason: 'Kerberos works this way by design',
      });
      const data = buildInitialValues(anAction({ action_remediation: saved }), 'An action') as ThreatArsenalActionCreateCustomInput;

      // Act
      const input = withRemediationIf(data, {
        changed: false,
        reviewed: true,
        saved,
      });

      // Assert
      expect(input.action_remediation).toEqual({
        threat_arsenal_remediation_patch_status: 'NO_PATCH',
        threat_arsenal_remediation_base_criticality: 'HIGH',
        threat_arsenal_remediation_title: 'Disable RC4 for Kerberos',
        threat_arsenal_remediation_no_patch_reason: 'Kerberos works this way by design',
        threat_arsenal_remediation_content: saved.threat_arsenal_remediation_content,
      });
    });

    describe.each([
      [true, true, true, true],
      [true, true, false, false],
      [true, false, true, false],
      [false, true, true, false],
    ])('given enabled %s, outdated %s and opened %s', (enabled, outdated, opened, reviewed) => {
      it(`should count as reviewed: ${reviewed}`, () => {
        // Act & Assert
        expect(isRemediationReviewed({
          enabled,
          outdated,
          opened,
        })).toBe(reviewed);
      });
    });
  });
});
