import { zodResolver } from '@hookform/resolvers/zod';
import { useTheme } from '@mui/material/styles';
import { FormProvider, type Resolver, type SubmitHandler, useForm } from 'react-hook-form';
import { z } from 'zod';

import { type DomainHelper } from '../../../../../actions/domains/domain-helper';
import ActionButtons from '../../../../../components/common/ActionButtons';
import Tabs from '../../../../../components/common/tabs/Tabs';
import useTabs from '../../../../../components/common/tabs/useTabs';
import AttackPatternFieldController from '../../../../../components/fields/AttackPatternFieldController';
import DomainFieldController from '../../../../../components/fields/DomainFieldController';
import TagFieldController from '../../../../../components/fields/TagFieldController';
import { useFormatter } from '../../../../../components/i18n';
import { useHelper } from '../../../../../store';
import type { Domain, ThreatArsenalRemediationInput, ThreatArsenalRemediationOutput } from '../../../../../utils/api-types';
import { useIsFeatureEnabled } from '../../../../../utils/utils';
import TabLabelWithEE from '../../../common/entreprise_edition/TabLabelWithEE';
import useEnterpriseTabGuard from '../../../common/entreprise_edition/useEnterpriseTabGuard';
import ActionRemediationFormTab from '../../../threat_arsenal/form/ActionRemediationFormTab';
import useRemediationTab, { REMEDIATION_TAB } from '../../../threat_arsenal/hook/useRemediationTab';
import remediationSchema from '../../../threat_arsenal/utils/remediationSchema';

export interface InjectorContractFormValues {
  injector_contract_attack_patterns?: string[];
  injector_contract_domains: string[];
  injector_contract_tags?: string[];
  action_remediation?: ThreatArsenalRemediationInput;
}

// An action of the Threat Arsenal also has a remediation to edit.
interface RemediationTab {
  actionId: string;
  // As the backend holds it, to show who wrote it.
  saved?: ThreatArsenalRemediationOutput;
}

interface Props {
  onSubmit: SubmitHandler<InjectorContractFormValues>;
  handleClose: () => void;
  editing?: boolean;
  // The tab to open on.
  initialTab?: string;
  initialValues?: Partial<InjectorContractFormValues>;
  remediation?: RemediationTab;
}

const InjectorContractForm = ({
  onSubmit,
  handleClose,
  editing = false,
  initialTab = 'General',
  remediation,
  initialValues = {
    injector_contract_attack_patterns: [],
    injector_contract_domains: [],
    injector_contract_tags: [],
  },
}: Props) => {
  const { t } = useFormatter();
  const theme = useTheme();

  const schema = z.object({
    injector_contract_attack_patterns: z.string().array().optional(),
    injector_contract_domains: z.string().array().refine(arr => arr.length > 0, t('This field is required.')),
    injector_contract_tags: z.string().array().optional(),
    action_remediation: remediationSchema(t).optional(),
  });

  const methods = useForm<InjectorContractFormValues>({
    mode: 'onTouched',
    resolver: zodResolver(schema) as Resolver<InjectorContractFormValues>,
    defaultValues: initialValues,
  });

  const {
    handleSubmit,
    formState: { isDirty, isSubmitting, dirtyFields },
  } = methods;

  const isRemediationEnabled = useIsFeatureEnabled('MITIGATION_REMEDIATION');
  const showsRemediation = !!remediation && isRemediationEnabled;
  const { currentTab, handleChangeTab } = useTabs(initialTab);
  const {
    saved: savedRemediation,
    setSaved: setSavedRemediation,
    reviews: reviewsRemediation,
    toInput: withRemediation,
  } = useRemediationTab({
    enabled: showsRemediation,
    currentTab,
    dirty: !!dirtyFields.action_remediation,
    initialSaved: remediation?.saved,
  });
  useEnterpriseTabGuard(
    currentTab,
    showsRemediation ? { [REMEDIATION_TAB]: t('Remediation') } : {},
    () => handleChangeTab('General'),
  );
  const tabEntries = [
    {
      key: 'General',
      label: t('General'),
    },
    {
      key: REMEDIATION_TAB,
      label: <TabLabelWithEE label={t('Remediation')} />,
    },
  ];

  const domainOptions: Domain[] = useHelper((helper: DomainHelper) => {
    return helper.getDomains();
  });

  return (
    <FormProvider {...methods}>
      <form
        style={{
          display: 'flex',
          flexDirection: 'column',
          minHeight: '100%',
          gap: theme.spacing(2),
        }}
        id="injectorContractForm"
        noValidate // disabled tooltip
        onSubmit={handleSubmit(
          data => onSubmit(withRemediation(data)),
          // Opens the tab of the field in error, General first: a hidden error makes the button look broken.
          errors => handleChangeTab(Object.keys(errors).some(field => field !== 'action_remediation') ? 'General' : REMEDIATION_TAB),
        )}
      >
        {showsRemediation && (
          <Tabs entries={tabEntries} currentTab={currentTab} onChange={handleChangeTab} />
        )}
        {currentTab === 'General' && (
          <>
            <AttackPatternFieldController
              name="injector_contract_attack_patterns"
              label={t('Attack patterns')}
            />
            <DomainFieldController
              name="injector_contract_domains"
              label={t('Domains')}
              domains={domainOptions}
              required
            />
            <TagFieldController
              name="injector_contract_tags"
              label={t('Tags')}
            />
          </>
        )}
        {currentTab === REMEDIATION_TAB && showsRemediation && (
          <ActionRemediationFormTab
            actionId={remediation.actionId}
            savedRemediation={savedRemediation}
            onDeleted={() => setSavedRemediation(undefined)}
          />
        )}
        <ActionButtons
          onCancel={handleClose}
          submitLabel={editing ? t('Update') : t('Create')}
          cancelLabel={t('Cancel')}
          disabled={!isDirty && !reviewsRemediation}
          submitting={isSubmitting}
          style={{
            flexDirection: 'row',
            justifyContent: 'flex-end',
          }}
        />
      </form>
    </FormProvider>
  );
};

export default InjectorContractForm;
