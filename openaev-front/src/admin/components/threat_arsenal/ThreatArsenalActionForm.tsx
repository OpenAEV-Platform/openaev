import { Button } from '@filigran/design-system';
import { zodResolver } from '@hookform/resolvers/zod';
import { useTheme } from '@mui/material/styles';
import { type SyntheticEvent, useEffect } from 'react';
import { type FieldValues, FormProvider, type Resolver, type SubmitHandler, useForm, useWatch } from 'react-hook-form';
import { z, type ZodTypeAny } from 'zod';

import Tabs, { type TabsEntry } from '../../../components/common/tabs/Tabs';
import useTabs from '../../../components/common/tabs/useTabs';
import { useFormatter } from '../../../components/i18n';
import { type DetectionRemediationInput, type ThreatArsenalRemediationOutput } from '../../../utils/api-types';
import { type ThreatArsenalActionCreateCustomInput } from '../../../utils/api-types-custom';
import { useIsFeatureEnabled } from '../../../utils/utils';
import TabLabelWithEE from '../common/entreprise_edition/TabLabelWithEE';
import useEnterpriseTabGuard from '../common/entreprise_edition/useEnterpriseTabGuard';
import { DEFAULT_PAYLOAD_EXPECTATIONS } from '../common/injects/expectations/Expectation';
import { CONTRACT_OUTPUT_ELEMENT_TYPE_KEYS } from '../findings/ContractOutputElementType';
import { hasSpecificDirtyFieldAI, trackedFields } from '../payloads/utils/payloadFormToPayloadInput';
import FiligranValuesContext from './customization/FiligranValuesContext';
import LockedFields from './customization/LockedFields';
import ActionMitigationFormTab from './form/ActionMitigationFormTab';
import ActionRemediationFormTab from './form/ActionRemediationFormTab';
import CommandsFormTab from './form/CommandsFormTab';
import GeneralFormTab from './form/GeneralFormTab';
import OutputFormTab from './form/OutputFormTab';
import RemediationFormTabs from './form/RemediationFormTabs';
import useRemediationTab, { REMEDIATION_TAB } from './hook/useRemediationTab';
import { type ActionFormValues } from './utils/actionFormValues';
import remediationSchema from './utils/remediationSchema';
import { useSnapshotRemediation } from './utils/useSnapshotRemediation';

interface Props {
  onSubmit: SubmitHandler<ThreatArsenalActionCreateCustomInput>;
  handleClose: () => void;
  editing: boolean;
  // The tab to open on; the first one by default.
  initialTab?: string;
  initialValues?: ActionFormValues;
  // A customized copy: only what it may change stays editable.
  filigranValues?: ActionFormValues;
  // The remediation as saved, to show who wrote it.
  savedRemediation?: ThreatArsenalRemediationOutput;
}

const ThreatArsenalActionForm = ({
  onSubmit,
  handleClose,
  editing,
  initialTab,
  filigranValues,
  savedRemediation: initialSavedRemediation,
  initialValues = {
    action_id: '',
    // @ts-expect-error set payload type to null to get a controlled component from the start
    action_type: '',
    action_name: '',
    action_platforms: [],
    action_expected_security_platforms: {},
    action_description: '',
    command_executor: '',
    command_content: '',
    action_attack_patterns: [],
    action_cleanup_command: '',
    action_cleanup_executor: '',
    executable_file: '',
    file_drop_file: '',
    dns_resolution_hostname: '',
    action_tags: [],
    action_arguments: [],
    action_prerequisites: [],
    action_output_parsers: [],
    action_execution_arch: 'ALL_ARCHITECTURES',
    remediations: new Map<string, DetectionRemediationInput>(),
    action_domains: [],
  },
}: Props) => {
  const { t } = useFormatter();
  const theme = useTheme();
  const { snapshot } = useSnapshotRemediation();
  const isRemediationEnabled = useIsFeatureEnabled('MITIGATION_REMEDIATION');
  type ThreatArsenalActionCreateInput = z.infer<typeof schema>;

  const regexGroupObject = z.object({
    ...(editing && { regex_group_id: z.string().optional() }),
    regex_group_field: z.string().min(1, { error: t('Should not be empty') }),
    regex_group_index_values: z.string().min(1, { error: t('Should not be empty') }),
  });

  const contractOutputElementObject = z.object({
    ...(editing && { contract_output_element_id: z.string().optional() }),
    contract_output_element_is_finding: z.boolean(),
    contract_output_element_name: z.string().min(1, { error: t('Should not be empty') }),
    contract_output_element_key: z.string().min(1, { error: t('Should not be empty') }),
    contract_output_element_type: z.enum(CONTRACT_OUTPUT_ELEMENT_TYPE_KEYS, { error: t('Should not be empty') }),
    contract_output_element_tags: z.string().array().optional(),
    contract_output_element_rule: z.string().min(1, { error: t('Should not be empty') }),
    contract_output_element_regex_groups: z.array(regexGroupObject),
  });
  const outputParserObject = z.object({
    ...(editing && { output_parser_id: z.string().optional() }),
    output_parser_mode: z.enum(['STDOUT', 'STDERR', 'READ_FILE'], { error: t('Should not be empty') }),
    output_parser_type: z.enum(['REGEX'], { error: t('Should not be empty') }),
    output_parser_contract_output_elements: z.array(contractOutputElementObject),
  });

  const prerequisiteZodObject = z.object({
    executor: z.string().min(1, { error: t('Should not be empty') }),
    get_command: z.string().min(1, { error: t('Should not be empty') }),
    description: z.string().optional().nullable(),
    check_command: z.string().optional(),
  });

  const argumentZodObject = z.object({
    default_value: z.string().nonempty(t('Should not be empty')),
    key: z.string().nonempty(t('Should not be empty')),
    type: z.string().nonempty(t('Should not be empty')),
    description: z.string().optional(),
    separator: z.string().optional(),
  }).refine(
    data => data.type !== 'targeted-asset' || !!data.separator,
    {
      error: t('Should not be empty'),
      path: ['separator'],
    },
  );

  const remediationFields = remediationSchema(t);

  const baseSchema = {
    action_name: z.string().min(1, { error: t('Should not be empty') }).describe('General-tab'),
    action_description: z.string().optional().describe('General-tab'),
    action_attack_patterns: z.string().array().optional(),
    action_tags: z.string().array().optional(),
    // action_domains: z.array(domainZodObject).refine(arr => arr.length > 0, t('Should not be empty')).describe('General-tab'),
    action_domains: z.string().array().refine(arr => arr.length > 0, t('Should not be empty')).describe('General-tab'),
    action_expectations: z.enum(['PREVENTION', 'DETECTION', 'LOGGING', 'VULNERABILITY', 'MANUAL', 'TEXT', 'CHALLENGE', 'DOCUMENT', 'ARTICLE']).array(),
    // Bound per-expectation by ExpectationSecurityPlatformsField, whose Controllers
    // may leave freshly mounted entries as `undefined` before the user touches them.
    // Normalise (drop undefined/empty scopes) so an untouched form still validates.
    // An emptied map is submitted as {} - NOT collapsed to undefined - because the
    // backend treats an absent field as "keep the existing scopes" (partial update),
    // so {} is the only way to clear a previously scoped expectation back to "any
    // security platform".
    action_expected_security_platforms: z.preprocess(
      (value) => {
        if (!value || typeof value !== 'object') {
          return undefined;
        }
        const cleaned: Record<string, string[]> = {};
        Object.entries(value as Record<string, unknown>).forEach(([key, platforms]) => {
          if (Array.isArray(platforms) && platforms.length > 0) {
            cleaned[key] = platforms as string[];
          }
        });
        return cleaned;
      },
      z.record(
        z.string(),
        z.enum(['EDR', 'XDR', 'SIEM', 'SOAR', 'NDR', 'ISPM', 'LLM_FIREWALL', 'AI_GATEWAY', 'VULNERABILITY_SCANNER']).array(),
      ).optional(),
    ),
    action_platforms: z.enum(['Linux', 'Windows', 'MacOS', 'Container', 'Service', 'Generic', 'Internal', 'Unknown']).array().min(1, { error: t('Should not be empty') }).describe('Commands-tab'),
    action_execution_arch: z.enum(['x86_64', 'arm64', 'ALL_ARCHITECTURES'], { error: t('Should not be empty') }).describe('Commands-tab'),
    action_cleanup_command: z.string().optional().nullable().describe('Commands-tab'),
    action_cleanup_executor: z.string().optional().nullable().describe('Commands-tab'),
    action_arguments: z.array(argumentZodObject).optional().describe('Commands-tab'),
    action_prerequisites: z.array(prerequisiteZodObject).optional().describe('Commands-tab'),
    action_output_parsers: z.array(outputParserObject).optional().describe('Output-tab'),
    remediations: z.any().optional(),
    action_remediation: remediationFields.optional().describe('Remediation-tab'),
  };

  const commandSchema = z.object({
    ...baseSchema,
    action_type: z.literal('Command').describe('Commands-tab'),
    command_executor: z.string().min(1, { error: 'Should not be empty' }).describe('Commands-tab'),
    command_content: z.string().min(1, { error: 'Should not be empty' }).describe('Commands-tab'),
  });
  const executableSchema = z.object({
    ...baseSchema,
    action_type: z.literal('Executable').describe('Commands-tab'),
    executable_file: z.string().min(1, { error: t('Should not be empty') }).describe('Commands-tab'),
  });
  const fileDropSchema = z.object({
    ...baseSchema,
    action_type: z.literal('FileDrop').describe('Commands-tab'),
    file_drop_file: z.string().min(1, { error: t('Should not be empty') }).describe('Commands-tab'),
  });
  const dnsResolutionSchema = z.object({
    ...baseSchema,
    action_type: z.literal('DnsResolution').describe('Commands-tab'),
    dns_resolution_hostname: z.string().min(1, { error: t('Should not be empty') }).describe('Commands-tab'),
  });

  const schema = z.discriminatedUnion('action_type', [commandSchema, executableSchema, fileDropSchema, dnsResolutionSchema])
    .refine(data => !(data.action_cleanup_command && !data.action_cleanup_executor), {
      path: ['action_cleanup_executor'],
      error: 'Should not be empty',
    });

  const methods = useForm<ThreatArsenalActionCreateCustomInput>({
    mode: 'onTouched',
    resolver: zodResolver(schema) as Resolver<ThreatArsenalActionCreateCustomInput>,
    // A new payload gets its default expectations here, where the preview feature can be read.
    defaultValues: {
      ...initialValues,
      action_expectations: initialValues.action_expectations ?? DEFAULT_PAYLOAD_EXPECTATIONS,
    },
  });
  const {
    handleSubmit,
    control,
    // Read here and not in a tab: a tab opened later would see an untouched form as invalid.
    formState: { isDirty, isSubmitting, isValid: isFormValid, defaultValues, dirtyFields },
  } = methods;

  const getTabForField = (fieldName: string): string | undefined => {
    const commandShape = (commandSchema.shape as Record<string, ZodTypeAny>)[fieldName];
    const executableShape = (executableSchema.shape as Record<string, ZodTypeAny>)[fieldName];
    const fileDropShape = (fileDropSchema.shape as Record<string, ZodTypeAny>)[fieldName];
    const dnsResolutionShape = (dnsResolutionSchema.shape as Record<string, ZodTypeAny>)[fieldName];

    const fieldSchema: ZodTypeAny = commandShape || executableShape || fileDropShape || dnsResolutionShape;
    return fieldSchema?.description?.replace('-tab', '');
  };

  // Detection rules are mitigations once remediations exist.
  const detectionRulesLabel = isRemediationEnabled ? t('Mitigation') : t('Remediation');
  const enterpriseTabs: Record<string, string> = {
    DetectionRules: detectionRulesLabel,
    ...(isRemediationEnabled && { [REMEDIATION_TAB]: t('Remediation') }),
  };

  const tabEntries: TabsEntry[] = [{
    key: 'General',
    label: 'General',
  }, {
    key: 'Commands',
    label: 'Commands',
  }, {
    key: 'Output',
    label: 'Output',
  }, ...Object.entries(enterpriseTabs).map(([key, label]) => ({
    key,
    label: <TabLabelWithEE label={label} />,
  }))];
  const { currentTab, handleChangeTab } = useTabs(initialTab ?? tabEntries[0].key);
  const {
    saved: savedRemediation,
    setSaved: setSavedRemediation,
    reviews: reviewsRemediation,
    toInput: withRemediation,
  } = useRemediationTab({
    enabled: isRemediationEnabled,
    currentTab,
    dirty: !!dirtyFields.action_remediation,
    initialSaved: initialSavedRemediation,
  });

  const focusFirstErrorTab = () => {
    const fields = Object.keys(
      methods.getValues(),
    ) as (keyof ThreatArsenalActionCreateInput)[];

    const firstErrorField = fields.find(
      field => methods.getFieldState(field).error,
    );
    if (!firstErrorField) return;

    const rootField = String(firstErrorField).split('.')[0];
    const tabName = getTabForField(rootField);
    // A field of a tab that is not shown (the remediation with its flag off) has no tab to open.
    if (!tabName || !tabEntries.some(entry => entry.key === tabName)) return;

    handleChangeTab(tabName);
  };
  const handleSubmitWithoutDefault = async (e: SyntheticEvent) => {
    e.preventDefault();
    const isValid = await methods.trigger();
    if (!isValid) {
      focusFirstErrorTab();
      return;
    }
    const submitChanged: SubmitHandler<ThreatArsenalActionCreateCustomInput> = data => onSubmit(withRemediation(data));
    await handleSubmit(submitChanged as SubmitHandler<FieldValues>)(e);
  };

  const trackedUseWatch = useWatch({
    control,
    name: trackedFields as unknown as keyof ThreatArsenalActionCreateInput,
  });

  useEffect(() => {
    const remediations = (methods.getValues('remediations') ?? {}) as Record<string, DetectionRemediationInput>;
    Object.entries(remediations).forEach(([key, value]) => {
      const currentDetection = value;
      const fieldName = `remediations.${key}` as const;

      if (hasSpecificDirtyFieldAI(defaultValues, snapshot?.get(key)?.trackedFields, trackedUseWatch as FieldValues)) {
        currentDetection.author_rule = currentDetection.author_rule !== 'HUMAN' ? 'AI_OUTDATED' : currentDetection.author_rule;

        methods.setValue(fieldName, { ...currentDetection }, { shouldDirty: true });
      } else if (Object.keys(dirtyFields).length !== 0 && currentDetection.author_rule === 'AI_OUTDATED') {
        currentDetection.author_rule = 'AI';

        methods.setValue(fieldName, { ...currentDetection }, { shouldDirty: true });
      }
    });
  }, [trackedUseWatch]);

  useEnterpriseTabGuard(currentTab, enterpriseTabs, () => handleChangeTab('General'));

  return (
    <>
      <FiligranValuesContext.Provider value={filigranValues ?? null}>
        <FormProvider {...methods}>
          <form
            style={{
              display: 'flex',
              flexDirection: 'column',
              gap: theme.spacing(2),
            }}
            id="actionForm"
            noValidate // disabled tooltip
            onSubmit={handleSubmitWithoutDefault}
          >
            <Tabs
              entries={tabEntries}
              currentTab={currentTab}
              onChange={newValue => handleChangeTab(newValue)}
            />

            {currentTab === 'General' && (
              <GeneralFormTab />
            )}

            {currentTab === 'Commands' && (
              <CommandsFormTab disabledActionType={editing} />
            )}

            {currentTab === 'Output' && (
              <LockedFields><OutputFormTab /></LockedFields>
            )}

            {currentTab === 'DetectionRules' && (
              <LockedFields>
                {isRemediationEnabled
                  ? <ActionMitigationFormTab actionId={initialValues?.action_id || undefined} isValidForm={isFormValid} />
                  : <RemediationFormTabs actionId={initialValues?.action_id} />}
              </LockedFields>
            )}

            {currentTab === REMEDIATION_TAB && isRemediationEnabled && (
              <LockedFields>
                <ActionRemediationFormTab
                  actionId={initialValues?.action_id || undefined}
                  savedRemediation={savedRemediation}
                  onDeleted={() => setSavedRemediation(undefined)}
                />
              </LockedFields>
            )}

            {/* In-flow action buttons right after the form content, like every
                other drawer form in the app (no bottom-pinned footer). */}
            <div style={{
              display: 'flex',
              justifyContent: 'flex-end',
              gap: theme.spacing(1),
              marginTop: theme.spacing(1),
              marginBottom: theme.spacing(2),
            }}
            >
              <Button type="button" priority="secondary" onClick={handleClose} disabled={isSubmitting}>
                {t('Cancel')}
              </Button>
              <Button type="submit" disabled={isSubmitting || (!isDirty && !reviewsRemediation)}>
                {editing ? t('Update') : t('Create')}
              </Button>
            </div>
          </form>
        </FormProvider>
      </FiligranValuesContext.Provider>
    </>
  );
};

export default ThreatArsenalActionForm;
