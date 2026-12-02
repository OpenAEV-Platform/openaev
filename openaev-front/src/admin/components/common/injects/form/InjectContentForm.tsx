import { Button, IconButton, Tooltip, TooltipContent, TooltipTrigger } from '@filigran/design-system';
import { HelpOutlineOutlined, RotateLeftOutlined } from '@mui/icons-material';
import { InputLabel } from '@mui/material';
import { useTheme } from '@mui/material/styles';
import { useState } from 'react';
import { useFormContext, useWatch } from 'react-hook-form';

import type { ContractVariable } from '../../../../../actions/contract/contract';
import SwitchFieldController from '../../../../../components/fields/SwitchFieldController';
import { useFormatter } from '../../../../../components/i18n';
import type { Article, Variable } from '../../../../../utils/api-types';
import { type ContractElement, type EnhancedContractElement } from '../../../../../utils/api-types-custom';
import { Can, useAbility } from '../../../../../utils/permissions/permissionsContext';
import { ACTIONS, SUBJECTS } from '../../../../../utils/permissions/types';
import { isFeatureEnabled } from '../../../../../utils/utils';
import AssetGroupPopover from '../../../assets/asset_groups/AssetGroupPopover';
import AssetGroupsList from '../../../assets/asset_groups/AssetGroupsList';
import InjectAddAssetGroups from '../../../simulations/simulation/injects/asset_groups/InjectAddAssetGroups';
import AvailableVariablesDialog from '../../../simulations/simulation/variables/AvailableVariablesDialog';
import type { ExpectationInput } from '../expectations/Expectation';
import { enabledExpectations } from '../expectations/ExpectationUtils';
import InjectExpectations from '../expectations/InjectExpectations';
import InjectArticlesList from './articles/InjectArticlesList';
import InjectChallengesList from './challenges/InjectChallengesList';
import InjectCredentialReferencesList from './credential-references/InjectCredentialReferencesList';
import InjectDocumentsList from './documents/InjectDocumentsList';
import InjectEndpointsList from './endpoints/InjectEndpointsList';
import InjectContentFieldComponent from './InjectContentFieldComponent';
import InjectFormSection from './InjectFormSection';
import InjectTeamsList from './teams/InjectTeamsList';

interface Props {
  enhancedFields: EnhancedContractElement[];
  enhancedFieldsMapByType: Map<ContractElement['type'], EnhancedContractElement>;
  injectorContractVariables: ContractVariable[];
  injectId: string;
  isAtomic: boolean;
  isCreation: boolean;
  readOnly?: boolean;
  articles?: Article[];
  uriVariable?: string;
  variables?: Variable[];
}

const InjectContentForm = ({
  enhancedFields,
  enhancedFieldsMapByType,
  injectorContractVariables,
  injectId,
  isAtomic,
  isCreation,
  readOnly,
  articles = [],
  uriVariable = '',
  variables = [],
}: Props) => {
  const { t } = useFormatter();
  const theme = useTheme();
  const { control, setValue, getValues, formState: { errors } } = useFormContext();
  const ability = useAbility();
  const isCredentialAssetEnabled = isFeatureEnabled('CREDENTIAL_ASSET');
  const isLoggingEnabled = isFeatureEnabled('LOGGING_EXPECTATION');
  const isAgentHijackingEnabled = isFeatureEnabled('AGENT_HIJACKING_EXPECTATION');

  // -- TEAMS --
  const renderTeams = (err?: string | null) => (
    <InjectTeamsList
      readOnly={enhancedFieldsMapByType.get('team')?.readOnly || readOnly}
      hideEnabledUsersNumber={isAtomic}
      error={err}
    />
  );

  // -- ENDPOINTS --
  const renderSourceAssets = (err?: string | null, isInMandatoryGroup?: boolean, mandatoryGroupContractElementLabels?: string) => (
    <div key="asset">
      <InputLabel required={enhancedFieldsMapByType.get('asset')?.settings?.required} error={!!err}>{t(enhancedFieldsMapByType.get('asset')?.label || 'Assets')}</InputLabel>
      <InjectEndpointsList
        name="inject_assets"
        disabled={enhancedFieldsMapByType.get('asset')?.readOnly || readOnly}
        platforms={getValues('inject_injector_contract.injector_contract_platforms')}
        architectures={getValues('inject_injector_contract.injector_contract_arch')}
        errorLabel={err && isInMandatoryGroup ? t('At least one is required ({labels})', { labels: mandatoryGroupContractElementLabels || '' }) : err}
        label={isInMandatoryGroup && t('At least one is required ({labels})', { labels: mandatoryGroupContractElementLabels || '' })}
      />
    </div>
  );

  // -- ASSETS GROUPS --
  const injectAssetGroupIds = useWatch({
    control,
    name: 'inject_asset_groups',
  }) as string[];
  const onAssetGroupChange = (assetGroupIds: string[]) => setValue('inject_asset_groups', assetGroupIds, { shouldValidate: true });
  const removeAssetGroup = (assetGroupId: string) => setValue('inject_asset_groups', injectAssetGroupIds.filter(id => id !== assetGroupId), { shouldValidate: true });

  const renderSourceAssetGroups = (err?: string | null, isInMandatoryGroup?: boolean, mandatoryGroupContractElementLabels?: string) => (
    <div key="asset-group">
      <InputLabel required={enhancedFieldsMapByType.get('asset-group')?.settings?.required} error={!!err}>{t(enhancedFieldsMapByType.get('asset-group')?.label || 'Asset groups')}</InputLabel>
      <AssetGroupsList
        assetGroupIds={injectAssetGroupIds}
        renderActions={assetGroup => (
          <AssetGroupPopover
            disabled={enhancedFieldsMapByType.get('asset-group')?.readOnly || readOnly}
            assetGroup={assetGroup}
            inline
            actions={['update', 'manage-asset', 'remove']}
            onRemoveAssetGroupFromList={removeAssetGroup}
          />
        )}
      />

      <Can I={ACTIONS.ACCESS} a={SUBJECTS.ASSETS}>
        <InjectAddAssetGroups
          disabled={enhancedFieldsMapByType.get('asset-group')?.readOnly || readOnly}
          assetGroupIds={injectAssetGroupIds}
          onSubmit={onAssetGroupChange}
          errorLabel={err && isInMandatoryGroup ? t('At least one is required ({labels})', { labels: mandatoryGroupContractElementLabels || '' }) : err}
          label={isInMandatoryGroup && t('At least one is required ({labels})', { labels: mandatoryGroupContractElementLabels || '' })}
        />
      </Can>
    </div>
  );

  // -- ARTICLES --
  const renderArticles = () => (
    <InjectArticlesList
      allArticles={articles}
      readOnly={enhancedFieldsMapByType.get('article')?.readOnly || readOnly}
    />
  );

  // -- CHALLENGES --
  const renderChallenges = (err?: string | null) => (
    <InjectChallengesList
      readOnly={enhancedFieldsMapByType.get('challenge')?.readOnly || readOnly}
      error={err}
    />
  );

  // -- EXPECTATIONS --
  const injectExpectations = useWatch({
    control,
    name: 'inject_content.expectations',
  }) as ExpectationInput[];
  const onExpectationChange = (expectationIds: ExpectationInput[]) => setValue('inject_content.expectations', expectationIds, { shouldValidate: true });
  const expectationContractElement = enhancedFieldsMapByType.get('expectation');

  const renderExpectations = () => (
    <InjectExpectations
      expectationDatas={injectExpectations}
      handleExpectations={onExpectationChange}
      readOnly={enhancedFieldsMapByType.get('expectation')?.readOnly || readOnly}
      injectId={injectId}
      availableExpectations={enabledExpectations(expectationContractElement?.availableExpectations, isLoggingEnabled, isAgentHijackingEnabled)}
    />
  );

  // -- DOCUMENTS --
  const renderDocuments = () => (
    <InjectDocumentsList
      hasAttachments={enhancedFieldsMapByType.has('attachment')}
      readOnly={enhancedFieldsMapByType.get('attachment')?.readOnly || readOnly}
    />
  );

  // -- DYNAMIC FIELDS --
  const [openVariables, setOpenVariables] = useState(false);
  const openVariablesDialog = () => setOpenVariables(true);
  const dynamicFields = enhancedFields.filter(field => field.isInjectContentType || field.type === 'asset-group' || field.type === 'asset' || field.type === 'credential-reference');

  const resetDefaultValue = () => {
    dynamicFields
      .forEach((field) => {
        let defaultValue = field.cardinality === '1' ? (field.defaultValue?.[0] || '') : field.defaultValue;
        if (
          field.type === 'textarea'
          && field.richText
          && defaultValue
          && defaultValue.length > 0
        ) {
          defaultValue = (defaultValue as string ?? '').replaceAll('<#list challenges as challenge>', '&lt;#list challenges as challenge&gt;')
            .replaceAll('<#list articles as article>', '&lt;#list articles as article&gt;')
            .replaceAll('</#list>', '&lt;/#list&gt;');
        }
        setValue(field.key, defaultValue);
      });
  };

  // -- CREDENTIAL REFERENCES --
  const injectSecretReferenceIds = useWatch({
    control,
    name: 'inject_secret_references',
  }) as string[] | undefined;
  // Visual-only error, flagged in update mode like the other mandatory fields: a missing credential
  // must never block saving the inject (reported at execution time), so no zod rule is declared.
  const getCredentialReferencesError = () => {
    const isRequired = enhancedFieldsMapByType.get('credential-reference')?.settings?.required;
    return !isCreation && isRequired && !injectSecretReferenceIds?.length ? t('Required') : null;
  };

  const renderCredentialReferences = (err?: string | null) => (
    <div key="credential-reference">
      <InputLabel required={enhancedFieldsMapByType.get('credential-reference')?.settings?.required} error={!!err}>{t(enhancedFieldsMapByType.get('credential-reference')?.label || 'Credential reference')}</InputLabel>
      <InjectCredentialReferencesList
        errorLabel={err}
        disabled={enhancedFieldsMapByType.get('credential-reference')?.readOnly || readOnly}
        multiple={enhancedFieldsMapByType.get('credential-reference')?.cardinality && enhancedFieldsMapByType.get('credential-reference')?.cardinality !== '1'}
        credentialType={enhancedFieldsMapByType.get('credential-reference')?.credential_reference_type}
      />
    </div>
  );

  const renderDynamicFields = () => (
    <div style={{
      display: 'flex',
      flexDirection: 'column',
      gap: theme.spacing(2),
    }}
    >
      {
        (dynamicFields ?? []).filter(field => field.isVisible).map((field) => {
          if (field.type === 'asset') {
            const key = enhancedFieldsMapByType.get('asset')?.key;
            return renderSourceAssets(key ? errors[key]?.message as string : null, enhancedFieldsMapByType.get('asset')?.isInMandatoryGroup, enhancedFieldsMapByType.get('asset')?.mandatoryGroupContractElementLabels);
          } else if (field.type === 'asset-group') {
            const key = enhancedFieldsMapByType.get('asset-group')?.key;
            return renderSourceAssetGroups(key ? errors[key]?.message as string : null, enhancedFieldsMapByType.get('asset-group')?.isInMandatoryGroup, enhancedFieldsMapByType.get('asset-group')?.mandatoryGroupContractElementLabels);
          } else if (field.type === 'credential-reference') {
            if (!isCredentialAssetEnabled) {
              return null;
            }
            return renderCredentialReferences(getCredentialReferencesError());
          }

          return (
            <InjectContentFieldComponent
              key={field.key}
              field={field}
              readOnly={readOnly || field.readOnly}
            />
          );
        })
      }
    </div>
  );

  const canResetDefaults = !isAtomic
    || ability.can(ACTIONS.MANAGE, SUBJECTS.ASSESSMENT)
    || (!!injectId && ability.can(ACTIONS.MANAGE, SUBJECTS.RESOURCE, injectId));

  // Guard: these keys only exist when the contract actually has the field, so
  // dereference them safely while building the (unfiltered) parts array.
  const teamFieldKey = enhancedFieldsMapByType.get('team')?.key;

  const injectContentParts = [
    {
      key: 'teams',
      title: t('Targeted teams'),
      helper: t('Who receives this inject.'),
      required: enhancedFieldsMapByType.get('team')?.settings?.required,
      error: !!(teamFieldKey && errors[teamFieldKey]),
      action: !isAtomic && (
        <SwitchFieldController
          name="inject_all_teams"
          label={<strong>{t('All teams')}</strong>}
          disabled={enhancedFieldsMapByType.get('team')?.readOnly || readOnly}
        />
      ),
      render: () => renderTeams((teamFieldKey && errors[teamFieldKey]?.message as string) || null),
      show: enhancedFieldsMapByType.has('team'),
    },
    {
      key: 'media_pressure',
      title: t('Media pressure to publish'),
      required: enhancedFieldsMapByType.get('article')?.settings?.required,
      render: renderArticles,
      show: enhancedFieldsMapByType.has('article') && enhancedFieldsMapByType.get('article')?.isVisible,
    },
    {
      key: 'challenge',
      title: t('Challenges to publish'),
      required: enhancedFieldsMapByType.get('challenge')?.settings?.required,
      render: () => renderChallenges(errors[enhancedFieldsMapByType.get('challenge')!.key]?.message as string || null),
      show: enhancedFieldsMapByType.has('challenge') && enhancedFieldsMapByType.get('challenge')?.isVisible,
    },
    {
      key: 'inject_data',
      title: t('Inject data'),
      helper: t('The content and targets specific to this inject.'),
      titleAdornment: canResetDefaults && (
        <Tooltip>
          <TooltipTrigger asChild>
            <span>
              <span className="inline-flex">
                <IconButton
                  icon={<RotateLeftOutlined fontSize="small" />}
                  aria-label={t('Reset')}
                  disabled={enhancedFieldsMapByType.get('expectation')?.readOnly || readOnly}
                  onClick={resetDefaultValue}
                  priority="tertiary"
                  size="sm"
                />
              </span>
            </span>
          </TooltipTrigger>
          <TooltipContent>{t('Reset to default values')}</TooltipContent>
        </Tooltip>
      ),
      action: (
        <Button type="button" priority="secondary" size="sm" startIcon={<HelpOutlineOutlined fontSize="small" />} onClick={openVariablesDialog}>
          {t('Available variables')}
        </Button>
      ),
      render: renderDynamicFields,
      show: !!dynamicFields.length,
    },
    {
      key: 'expectations',
      title: t('Inject expectations'),
      helper: t('What must succeed or fail for this inject to be scored.'),
      required: enhancedFieldsMapByType.get('expectation')?.settings?.required,
      render: renderExpectations,
      show: enhancedFieldsMapByType.has('expectation') && enhancedFieldsMapByType.get('expectation')?.isVisible,
    },
    {
      key: 'documents',
      title: t('Inject documents'),
      required: enhancedFieldsMapByType.get('attachment')?.settings?.required,
      render: renderDocuments,
      show: enhancedFieldsMapByType.has('attachment') && enhancedFieldsMapByType.get('attachment')?.isVisible,
    },
  ];

  return (
    <>
      {injectContentParts.filter(part => part.show).map(part => (
        <InjectFormSection
          key={part.key}
          title={part.title}
          helper={part.helper}
          required={part.required}
          error={part.error}
          titleAdornment={part.titleAdornment}
          action={part.action}
        >
          {part.render()}
        </InjectFormSection>
      ))}
      <AvailableVariablesDialog
        uriVariable={uriVariable}
        variables={variables}
        open={openVariables}
        handleClose={() => setOpenVariables(false)}
        variablesFromInjectorContract={injectorContractVariables ?? []}
      />
    </>
  );
};

export default InjectContentForm;
