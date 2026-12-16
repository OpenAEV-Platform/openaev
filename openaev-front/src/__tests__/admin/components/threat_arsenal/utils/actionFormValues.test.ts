import { describe, expect, it } from 'vitest';

import {
  buildInitialValues,
  remediationsInput,
  toActionInput,
  withRemediationIfChanged,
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
  threat_arsenal_remediation_updated_at: '2026-12-01T00:00:00Z',
  threat_arsenal_remediation_patch_status: 'PATCH',
  threat_arsenal_remediation_base_criticality: 'HIGH',
  threat_arsenal_remediation_title: 'Disable RC4 for Kerberos',
  threat_arsenal_remediation_steps: [{ step_title: 'Set AES only' }],
  threat_arsenal_remediation_prerequisites: ['Domain admin rights'],
  threat_arsenal_remediation_references: [],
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
        threat_arsenal_remediation_summary: '',
        threat_arsenal_remediation_steps: [{ step_title: 'Set AES only' }],
        threat_arsenal_remediation_prerequisites: ['Domain admin rights'],
        threat_arsenal_remediation_impact: '',
        threat_arsenal_remediation_rollback: '',
        threat_arsenal_remediation_references: [],
      });
    });

    it('given an action without remediation should leave the form empty', () => {
      // Act
      const values = buildInitialValues(anAction(), 'An action');

      // Assert
      expect(values.action_remediation).toBeUndefined();
    });

    it('given an unchanged remediation should not send it', () => {
      // Arrange
      const data = withRemediation({ threat_arsenal_remediation_title: 'Disable RC4 for Kerberos' });

      // Act
      const input = withRemediationIfChanged(data, false);

      // Assert
      expect('action_remediation' in input).toBe(false);
    });

    it('given a changed remediation with a patch should drop the no patch reason', () => {
      // Arrange
      const data = withRemediation({
        threat_arsenal_remediation_patch_status: 'PATCH',
        threat_arsenal_remediation_title: 'Disable RC4 for Kerberos',
        threat_arsenal_remediation_no_patch_reason: 'Typed before switching back to a patch',
      });

      // Act
      const input = withRemediationIfChanged(data, true);

      // Assert
      expect(input.action_remediation?.threat_arsenal_remediation_title).toBe('Disable RC4 for Kerberos');
      expect(input.action_remediation?.threat_arsenal_remediation_no_patch_reason).toBeUndefined();
    });

    it('given a changed remediation without patch should send the reason', () => {
      // Arrange
      const data = withRemediation({
        threat_arsenal_remediation_patch_status: 'NO_PATCH',
        threat_arsenal_remediation_title: 'Kerberoasting',
        threat_arsenal_remediation_no_patch_reason: 'Kerberos works this way by design',
      });

      // Act
      const input = withRemediationIfChanged(data, true);

      // Assert
      expect(input.action_remediation?.threat_arsenal_remediation_no_patch_reason).toBe('Kerberos works this way by design');
    });
  });
});
