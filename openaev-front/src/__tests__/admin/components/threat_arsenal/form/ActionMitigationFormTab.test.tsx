import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { type AxiosResponse } from 'axios';
import { FormProvider, useForm } from 'react-hook-form';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { postDetectionRemediationAIRulesByPayload } from '../../../../../actions/detection-remediation/detectionremediation-action';
import SnapshotRemediationProvider from '../../../../../admin/components/threat_arsenal/utils/SnapshotRemediationProvider';

vi.mock('../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (s: string) => s }) }));
vi.mock('../../../../../utils/hooks', () => ({ useAppDispatch: () => vi.fn(() => Promise.resolve()) }));
vi.mock('../../../../../utils/hooks/useEnterpriseEdition', () => ({ default: () => ({ isValidated: true }) }));
vi.mock('../../../../../utils/hooks/useAI', () => ({
  default: () => ({
    enabled: true,
    configured: true,
  }),
}));
vi.mock('../../../../../utils/permissions/permissionsContext', () => ({ useAbility: () => ({ can: () => true }) }));
vi.mock('../../../../../store', () => ({
  useHelper: () => ({
    securityPlatforms: [],
    attackPatternsMap: {},
  }),
}));
vi.mock('../../../../../actions/assets/securityPlatform-actions', () => ({ fetchSecurityPlatforms: vi.fn() }));
vi.mock('../../../../../actions/threat_arsenals/threatArsenal-actions', () => ({ fetchSecurityPlatformsForActionRemediation: vi.fn() }));
vi.mock('../../../../../actions/detection-remediation/detectionremediation-action', () => ({ postDetectionRemediationAIRulesByPayload: vi.fn() }));
vi.mock('../../../../../actions/mitigations/mitigation-actions', () => ({
  fetchActionMitigations: () => Promise.resolve({ data: [] }),
  fetchMitigationVendors: () => Promise.resolve({
    data: [{
      asset_id: 'splunk',
      asset_name: 'Splunk ES',
      security_platform_type: 'SIEM',
    }],
  }),
}));

const { default: ActionMitigationFormTab } = await import('../../../../../admin/components/threat_arsenal/form/ActionMitigationFormTab');

const RULE = '<p>index=main whoami</p>\n';

interface FormProps {
  actionType: string;
  content?: string;
  isValidForm?: boolean;
}

const Form = ({ actionType, content, isValidForm = true }: FormProps) => {
  const methods = useForm({
    defaultValues: {
      action_type: actionType,
      action_name: 'whoami',
      remediations: content
        ? {
            splunk: {
              content,
              author_rule: 'HUMAN',
            },
          }
        : {},
    },
  });
  return (
    <FormProvider {...methods}>
      <ActionMitigationFormTab actionId="action-1" isValidForm={isValidForm} />
      <output aria-label="form">
        {JSON.stringify({
          remediations: methods.watch('remediations'),
          dirty: methods.formState.isDirty,
        })}
      </output>
    </FormProvider>
  );
};

const renderTab = (props: FormProps) => render(
  <ThemeProvider theme={createTheme()}>
    <TooltipProvider>
      <SnapshotRemediationProvider>
        <Form {...props} />
      </SnapshotRemediationProvider>
    </TooltipProvider>
  </ThemeProvider>,
);

const formState = () => JSON.parse(screen.getByLabelText('form').textContent ?? '');
const findGenerate = () => screen.findByRole<HTMLButtonElement>('button', { name: 'Use Ariane' });

describe('ActionMitigationFormTab', () => {
  beforeEach(() => vi.mocked(postDetectionRemediationAIRulesByPayload).mockReset());
  afterEach(cleanup);

  it('given a vendor without a rule should put the generated rule in the action to save', async () => {
    // Arrange
    vi.mocked(postDetectionRemediationAIRulesByPayload).mockResolvedValue({ data: { rules: RULE } } as AxiosResponse);
    renderTab({ actionType: 'Command' });
    const generate = await findGenerate();
    await waitFor(() => expect(generate.disabled).toBe(false));

    // Act
    fireEvent.click(generate);

    // Assert
    expect(await screen.findByText('index=main whoami')).toBeTruthy();
    expect(formState()).toEqual({
      remediations: {
        splunk: {
          content: RULE,
          author_rule: 'AI',
        },
      },
      dirty: true,
    });
    expect(vi.mocked(postDetectionRemediationAIRulesByPayload).mock.calls[0][0]).toBe('splunk');
    expect(vi.mocked(postDetectionRemediationAIRulesByPayload).mock.calls[0][1]).toMatchObject({ payload_type: 'Command' });
  });

  it.each<[string, FormProps]>([
    ['a rule already written', {
      actionType: 'Command',
      content: '<p>mine</p>',
    }],
    ['an action type the generator does not support', { actionType: 'Executable' }],
    ['an action with a missing field', {
      actionType: 'Command',
      isValidForm: false,
    }],
  ])('given %s should not let the user generate', async (_, props) => {
    // Act
    renderTab(props);

    // Assert
    const generate = await findGenerate();
    await waitFor(() => expect(generate.disabled).toBe(true));
  });
});
