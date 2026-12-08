import { Button } from '@filigran/design-system';
import { zodResolver } from '@hookform/resolvers/zod';
import { useContext, useEffect, useState } from 'react';
import { FormProvider, type SubmitHandler, useForm } from 'react-hook-form';
import { makeStyles } from 'tss-react/mui';
import { z, type ZodObject } from 'zod/v4';

import TagFieldController from '../../../../../components/fields/TagFieldController';
import TextFieldController from '../../../../../components/fields/TextFieldController';
import { useFormatter } from '../../../../../components/i18n';
import Loader from '../../../../../components/Loader';
import {
  type Article,
  type AttackPattern,
  type Inject,
  type InjectInput,
  type Variable,
} from '../../../../../utils/api-types';
import { type ContractElement, type EnhancedContractElement, type InjectorContractConverted } from '../../../../../utils/api-types-custom';
import {
  EXECUTION_THRESHOLD_MAX,
  EXECUTION_THRESHOLD_MIN,
  isValidExecutionThresholdMinutes,
  parseExecutionThresholdMinutes,
} from '../../../../../utils/executionThreshold';
import { splitDuration } from '../../../../../utils/Time';
import { PermissionsContext } from '../../Context';
import { getValidatingRule, isInjectContentType, isRequiredField, isVisibleField, normalizeSingleSelectValue } from '../utils';
import InjectContentForm from './InjectContentForm';
import InjectFormSection from './InjectFormSection';
import InjectInjectorSelector from './InjectInjectorSelector';

const useStyles = makeStyles()(theme => ({
  injectFormContainer: {
    display: 'flex',
    flexDirection: 'column',
    gap: theme.spacing(3),
    marginTop: theme.spacing(2),
  },
  injectFormButtonsContainer: {
    display: 'flex',
    justifyContent: 'flex-end',
    gap: theme.spacing(1),
    marginTop: theme.spacing(1),
    marginBottom: theme.spacing(2),
  },
  durationGrid: {
    display: 'grid',
    gridTemplateColumns: 'repeat(3, 1fr)',
    gap: theme.spacing(2),
  },
}));

type FieldValue = string | number | boolean | string[] | AttackPattern[] | object | {
  key: string;
  value: string;
  type?: string;
}
| {
  key: string;
  value: string;
  type?: string;
}[];

type InjectInputForm = Omit<InjectInput, 'inject_depends_duration' | 'inject_execution_threshold_minutes'> & {
  inject_depends_duration_days?: string;
  inject_depends_duration_hours?: string;
  inject_depends_duration_minutes?: string;
  // Typed as text by the number field; empty means "use the contract default, then the platform setting".
  inject_execution_threshold_minutes?: string | number | null;
};

interface Props {
  handleClose: () => void;
  disabled?: boolean;
  isAtomic: boolean;
  isCreation?: boolean;
  defaultInject: Inject | Omit<Inject, 'inject_created_at' | 'inject_updated_at'>;
  onSubmitInject: (data: InjectInput) => Promise<void>;
  injectorContractContent?: InjectorContractConverted['convertedContent'];
  articlesFromExerciseOrScenario: Article[];
  uriVariable: string;
  variablesFromExerciseOrScenario: Variable[];
  injectorNames?: Record<string, string>;
  onInjectorChange?: (injectorId: string, injectorName: string) => void;
}

const initialZodSchema = z.object({ inject_content: z.object({}) });

const InjectForm = ({
  handleClose,
  disabled = false,
  isAtomic,
  isCreation = false,
  defaultInject = {} as Inject,
  injectorContractContent,
  onSubmitInject,
  articlesFromExerciseOrScenario,
  uriVariable,
  variablesFromExerciseOrScenario,
  injectorNames = {},
  onInjectorChange,
}: Props) => {
  const { classes } = useStyles();
  const { t } = useFormatter();
  const { permissions } = useContext(PermissionsContext);

  const [fieldsMapByKey, setFieldsMapByKey] = useState<Record<ContractElement['key'], ContractElement>>({});
  const [enhancedFields, setEnhancedFields] = useState<EnhancedContractElement[]>([]);
  const [enhancedFieldsMapByType, setEnhancedFieldsMapByType] = useState<Map<ContractElement['type'], EnhancedContractElement>>(new Map());
  const [defaultValues, setDefaultValues] = useState<Partial<InjectInputForm>>({});
  const [mandatoryKeys, setMandatoryKeys] = useState<ZodObject>(initialZodSchema);
  const [mandatoryGroupKeys, setMandatoryGroupKeys] = useState<ZodObject>(initialZodSchema);
  const notDynamicFields = [
    'teams',
    'assets',
    'asset_groups',
    'articles',
    'challenges',
    'attachments',
    'expectations',
  ];

  // From the inject, or from what was typed: then only the contract's own arguments are kept.
  const getInitialValues = (typed?: InjectInputForm): Record<string, FieldValue> => {
    const duration = splitDuration(defaultInject?.inject_depends_duration || 0);
    const contractKeys = new Set(injectorContractContent?.fields.map(field => field.key));
    const typedContent = Object.entries((typed?.inject_content ?? {}) as Record<string, FieldValue>)
      .filter(([key]) => !injectorContractContent || contractKeys.has(key));
    const initialValues = {
      ...defaultInject,
      inject_content: (defaultInject?.inject_content ?? {}) as Record<string, FieldValue>,
      inject_tags: defaultInject?.inject_tags || [],
      inject_depends_duration_days: duration.days,
      inject_depends_duration_hours: duration.hours,
      inject_depends_duration_minutes: duration.minutes,
      inject_execution_threshold_minutes: defaultInject?.inject_execution_threshold_minutes ?? '',
      inject_all_teams: defaultInject?.inject_all_teams ?? false,
      inject_teams: defaultInject?.inject_teams ?? [],
      inject_injector: (defaultInject as Inject)?.inject_injector ?? (Object.keys(injectorNames).length > 0 ? Object.keys(injectorNames)[0] : ''),
      ...(typed && {
        ...(typed as Record<string, FieldValue>),
        inject_content: Object.fromEntries(typedContent),
      }),
    };

    // Enrich initialValues with default contract value
    if (injectorContractContent) {
      injectorContractContent.fields
        .filter(f => !notDynamicFields.includes(f.key) && isInjectContentType(f.type))
        .forEach((field: ContractElement) => {
          if (field.key in initialValues.inject_content) {
            initialValues.inject_content[field.key] = normalizeSingleSelectValue(field, initialValues.inject_content[field.key]) as FieldValue;
          }
          if (!initialValues.inject_content[field.key]) {
            initialValues.inject_content = {
              ...initialValues.inject_content,
              [field.key]: (field.cardinality === '1' ? field.defaultValue?.[0] : field.defaultValue) || '',
            };
          }

          // Specific richText type field
          if (
            field.type === 'textarea'
            && field.richText
          ) {
            initialValues.inject_content[field.key] = (initialValues.inject_content[field.key] as string)
              .replaceAll('<#list challenges as challenge>', '&lt;#list challenges as challenge&gt;')
              .replaceAll('<#list articles as article>', '&lt;#list articles as article&gt;')
              .replaceAll('</#list>', '&lt;/#list&gt;');
          }
        });
    }
    return initialValues;
  };

  const formatInjectContentData = (content: Record<string, FieldValue>): object | null => {
    const formattedContent = { ...content };
    injectorContractContent?.fields
      .filter(f => !notDynamicFields.includes(f.key))
      .forEach((field) => {
        if (field.type === 'number' && typeof formattedContent[field.key] === 'string') {
          formattedContent[field.key] = parseInt(formattedContent[field.key].toString(), 10);

        // Specific richText type field
        } else if (
          field.type === 'textarea'
          && field.richText
          && (String(formattedContent[field.key]))?.length > 0
        ) {
          const regex = /&lt;#list\s+(\w+)\s+as\s+(\w+)&gt;/g;
          formattedContent[field.key] = (formattedContent[field.key] as string)
            .replace(regex, (_, listName, identifier) => `<#list ${listName} as ${identifier}>`)
            .replaceAll('&lt;/#list&gt;', '</#list>');
        }
      });
    return formattedContent;
  };

  const strictKeys = {
    inject_title: z.string().min(1, { message: t('This field is required.') }),
    inject_depends_duration_days: z.string().min(1, { message: t('This field is required.') }).optional(),
    inject_depends_duration_hours: z.string().min(1, { message: t('This field is required.') }).optional(),
    inject_depends_duration_minutes: z.string().min(1, { message: t('This field is required.') }).optional(),
    inject_execution_threshold_minutes: z.union([z.string(), z.number(), z.null()]).optional()
      .refine(isValidExecutionThresholdMinutes, { message: t('The value must be between 1 and 1440') }),
  };

  const methods = useForm<InjectInputForm>({
    mode: isCreation ? 'onSubmit' : 'all',
    reValidateMode: isCreation ? 'onSubmit' : 'onChange',
    resolver: zodResolver(z.object({
      ...strictKeys,
      ...mandatoryKeys.shape,
    }).check(({ value, issues }) => {
      if (isCreation) return;

      const parsedTeamError = z.object({ inject_teams: z.array(z.string()).min(1, { message: t('Required') }).default([]) }).safeParse(value);
      const injectTeamsError = parsedTeamError?.error?.issues.find(i => i.path.includes('inject_teams'));

      // @ts-expect-error Because the fields are dynamic, zod doesn't know the expected values
      if (injectTeamsError && !value.inject_all_teams) {
        // @ts-expect-error Because the fields are dynamic, zod doesn't know the expected values
        issues.push({
          ...injectTeamsError,
          error: t('At least one of these fields is required.'),
        });
      }

      const parsed = mandatoryGroupKeys.safeParse(value);
      if (!parsed?.error?.issues) return;
      injectorContractContent?.fields.forEach((field) => {
        if (field.mandatoryGroups) {
          const newIssues: (z.core.$ZodIssue & { currentField?: boolean })[] = [];
          field.mandatoryGroups.forEach((mandatoryField) => {
            const issue = parsed.error.issues.find(err => isInjectContentType(fieldsMapByKey[mandatoryField].type) ? err.path[1] === mandatoryField : err.path[0] === `inject_${mandatoryField}`);
            if (issue) {
              newIssues.push({
                ...issue,
                message: t('At least one of these fields is required.'),
                ...(mandatoryField === field.key && { currentField: true }),
              });
            }
          });
          if (newIssues.length === field.mandatoryGroups.length) {
            // @ts-expect-error Because the fields are dynamic, zod doesn't know the expected values
            newIssues.filter(i => !i.currentField).forEach(i => issues.push(i));
          }
        }
      });
    })),
    defaultValues: defaultValues,
  });

  const cleanInvisibleFields = (injectValues: InjectInput) => {
    injectorContractContent?.fields.forEach((fieldContract) => {
      if (isVisibleField(fieldContract, injectorContractContent.fields, injectValues)) {
        return;
      }
      if (fieldContract.type === 'credential-reference') {
        injectValues.inject_secret_references = [];
        return;
      }

      const isNotDynamic = notDynamicFields.includes(fieldContract.key);
      const targetObj = (isNotDynamic ? injectValues : injectValues.inject_content) as Record<string, unknown>;
      const keyProp = isNotDynamic ? `inject_${fieldContract.key}` : fieldContract.key;
      targetObj[keyProp] = Array.isArray(targetObj[keyProp]) ? [] : '';
    });
  };

  const { handleSubmit, reset, subscribe, getValues, setError, clearErrors, trigger, watch, formState: { isSubmitting } } = methods;

  // Notify parent when the selected injector changes
  const selectedInjectorId = watch('inject_injector');
  useEffect(() => {
    if (onInjectorChange && selectedInjectorId) {
      onInjectorChange(selectedInjectorId, injectorNames[selectedInjectorId] ?? '');
    }
  }, [selectedInjectorId]);

  const onSubmit: SubmitHandler<InjectInputForm> = async (data) => {
    // we cannot save, even in draft, without title
    if (!data.inject_title?.length) {
      setError('inject_title', { message: t('This field is required.') });
      return;
    }
    if (!isValidExecutionThresholdMinutes(data.inject_execution_threshold_minutes)) {
      setError('inject_execution_threshold_minutes', { message: t('The value must be between 1 and 1440') });
      return;
    }
    if (injectorContractContent) {
      const inject_depends_duration = Number(data.inject_depends_duration_days) * 3600 * 24
        + Number(data.inject_depends_duration_hours) * 3600
        + Number(data.inject_depends_duration_minutes) * 60;
      const values = {
        inject_title: data.inject_title,
        inject_injector_contract: injectorContractContent.contract_id,
        inject_description: data.inject_description as string,
        inject_tags: data.inject_tags,
        inject_content: formatInjectContentData(data.inject_content as Record<string, FieldValue>),
        inject_all_teams: data.inject_all_teams,
        inject_teams: data.inject_all_teams ? [] : data.inject_teams,
        inject_assets: data.inject_assets,
        inject_asset_groups: data.inject_asset_groups,
        inject_secret_references: data.inject_secret_references,
        inject_documents: data.inject_documents,
        inject_depends_duration,
        // Empty = no override: the contract default, then the platform setting, applies.
        inject_execution_threshold_minutes: parseExecutionThresholdMinutes(data.inject_execution_threshold_minutes) ?? undefined,
        inject_depends_on: data.inject_depends_on ? data.inject_depends_on : [],
        // Preserve the activation state: the backend input defaults inject_enabled to true, so
        // omitting it would silently re-enable a disabled inject on every update.
        inject_enabled: defaultInject.inject_enabled ?? true,
        ...(data.inject_injector ? { inject_injector: data.inject_injector } : {}),
      } as InjectInput;
      cleanInvisibleFields(values);
      await onSubmitInject(values);
    }
    handleClose();
  };

  useEffect(() => {
    const fieldsToSubscribe: (keyof InjectInputForm)[] = [];
    injectorContractContent?.fields.forEach((field) => {
      if (field.key === 'teams') {
        fieldsToSubscribe.push('inject_all_teams');
      }
      if (field.mandatoryConditionFields?.length) {
        field.mandatoryConditionFields.forEach((mandatoryConditionField) => {
          const mandatoryConditionFieldType = injectorContractContent?.fields.find(f => f.key === mandatoryConditionField)?.type;
          const fieldToSubscribe = ((mandatoryConditionFieldType && isInjectContentType(mandatoryConditionFieldType)) ? `inject_content.${mandatoryConditionField}` : `inject_${mandatoryConditionField}`) as (keyof InjectInputForm);
          if (fieldsToSubscribe.indexOf(fieldToSubscribe) === -1) {
            fieldsToSubscribe.push(fieldToSubscribe);
          }
        });
      } else if (field.visibleConditionFields?.length) {
        field.visibleConditionFields.forEach((visibleConditionField) => {
          const visibleConditionFieldType = injectorContractContent?.fields.find(f => f.key === visibleConditionField)?.type;
          const fieldToSubscribe = ((visibleConditionFieldType && isInjectContentType(visibleConditionFieldType)) ? `inject_content.${visibleConditionField}` : `inject_${visibleConditionField}`) as (keyof InjectInputForm);
          if (fieldsToSubscribe.indexOf(fieldToSubscribe) === -1) {
            fieldsToSubscribe.push(fieldToSubscribe);
          }
        });
      }
    });

    const unsubscribe = subscribe({
      name: fieldsToSubscribe,
      exact: true,
      formState: { values: true },
      callback: ({ values }) => {
        const newEnhancedFields: EnhancedContractElement[] = [];
        const newEnhancedFieldsMapByType: Map<ContractElement['type'], EnhancedContractElement> = new Map();

        let manda: ZodObject = initialZodSchema;
        let mandaGroup: ZodObject = initialZodSchema;

        injectorContractContent?.fields.forEach((field) => {
          const isInjectContent = isInjectContentType(field.type);
          const isRequired = isRequiredField(field, injectorContractContent?.fields, values);
          const isVisible = isVisibleField(field, injectorContractContent?.fields, values);
          const enhancedField = {
            ...field,
            key: isInjectContent ? `inject_content.${field.key}` : `inject_${field.key}`,
            originalKey: field.key,
            isInjectContentType: isInjectContent && field.type !== 'expectation',
            isVisible,
            isInMandatoryGroup: !!field.mandatoryGroups?.length,
            mandatoryGroupContractElementLabels: injectorContractContent?.fields.filter(f => field.mandatoryGroups?.includes(f.key)).reduce((acc, f, index) => {
              let newAcc = acc;
              if (index !== 0) newAcc += ', ';
              newAcc += t(f.label);
              return newAcc;
            }, ''),
            settings: { required: isRequired },
          };
          newEnhancedFields.push(enhancedField);
          newEnhancedFieldsMapByType.set(field.type, enhancedField);

          if (field.key === 'teams') {
            clearErrors(`inject_teams` as (keyof InjectInputForm));
            manda = z.object({
              ...manda.shape,
              inject_all_teams: z.boolean(),
              inject_teams: z.string().array().optional(),
            });
            return;
          }

          if (!isCreation) {
            if (isRequired) {
              const validatingRule = getValidatingRule(field, t);
              if (isInjectContent) {
                clearErrors(`inject_content.${field.key}` as (keyof InjectInputForm));
                manda = z.object({
                  ...manda.shape,
                  inject_content: z.object({
                    ...manda.shape.inject_content.shape,
                    [field.key]: validatingRule,
                  }),
                });
              } else {
                clearErrors(`inject_${field.key}` as (keyof InjectInputForm));
                manda = z.object({
                  ...manda.shape,
                  [`inject_${field.key}`]: validatingRule,
                });
              }
            } else if (field.mandatoryGroups) {
              const validatingRule = getValidatingRule(field, t);

              if (isInjectContent) {
                mandaGroup = z.object({
                  ...mandaGroup.shape,
                  inject_content: z.object({
                    ...mandaGroup.shape.inject_content.shape,
                    [field.key]: validatingRule,
                  }),
                });
                manda = z.object({
                  ...manda.shape,
                  inject_content: z.object({
                    ...manda.shape.inject_content.shape,
                    [field.key]: z.any(),
                  }),
                });
              } else {
                mandaGroup = z.object({
                  ...mandaGroup.shape,
                  [`inject_${field.key}`]: validatingRule,
                });
                manda = z.object({
                  ...manda.shape,
                  [`inject_${field.key}`]: z.any(),
                });
              }
            }
          }
        });
        if (!isCreation) {
          setMandatoryKeys(manda);
          setMandatoryGroupKeys(mandaGroup);
        }
        setEnhancedFields(newEnhancedFields);
        setEnhancedFieldsMapByType(newEnhancedFieldsMapByType);
      },
    });
    return unsubscribe;
  }, [subscribe, injectorContractContent]);

  useEffect(() => {
    let unsubscribe;
    if (!isCreation) {
      const mandatoryGroupFields = (injectorContractContent?.fields.filter(field => field.mandatoryGroups?.length).map(field => isInjectContentType(field.type) ? `inject_content.${field.key}` : `inject_${field.key}`) || []) as (keyof InjectInputForm)[];
      unsubscribe = subscribe({
        name: mandatoryGroupFields,
        exact: true,
        formState: { values: true },
        callback: () => {
          trigger(mandatoryGroupFields as (keyof InjectInputForm)[]);
        },
      });
    }
    return unsubscribe;
  }, [subscribe, injectorContractContent]);

  useEffect(() => {
    if (!isCreation) {
      trigger();
    }
  }, [isCreation, mandatoryKeys]);

  useEffect(() => {
    if (injectorContractContent?.fields) {
      setFieldsMapByKey(injectorContractContent.fields.reduce<Record<ContractElement['key'], ContractElement>>((acc, field) => {
        acc[field.key] = field;
        return acc;
      }, {}));
    }
  }, [injectorContractContent]);

  // The first contract fills the form from the inject; another one (a version, or on creation the chosen contract) keeps what was typed.
  useEffect(() => {
    const values = getInitialValues(Object.keys(defaultValues).length > 0 ? getValues() : undefined);
    reset(values);
    setDefaultValues(values);
  }, [injectorContractContent]);

  if (Object.keys(defaultValues).length === 0) {
    return <Loader variant="inElement" />;
  }

  return (
    <FormProvider {...methods}>
      <form
        id="injectForm"
        noValidate // disabled tooltip
        className={classes.injectFormContainer}
        onSubmit={handleSubmit(onSubmit)}
      >
        <InjectFormSection
          title={t('General')}
          helper={t('Name this inject and describe what it does.')}
        >
          <TextFieldController name="inject_title" label={t('Title')} required disabled={isSubmitting || disabled || permissions.readOnly} />
          <TextFieldController name="inject_description" label={t('Description')} multiline rows={2} disabled={isSubmitting || disabled || permissions.readOnly} />
          <TagFieldController name="inject_tags" label={t('Tags')} disabled={isSubmitting || disabled || permissions.readOnly} />
          <InjectInjectorSelector
            injectorNames={injectorNames}
            disabled={isSubmitting || disabled || permissions.readOnly}
          />
        </InjectFormSection>

        {!isAtomic && (
          <InjectFormSection
            title={t('Scheduling')}
            helper={t('Delay before this inject runs, counted from the start of the simulation.')}
          >
            <div className={classes.durationGrid}>
              <TextFieldController name="inject_depends_duration_days" label={t('Days')} type="number" disabled={permissions.readOnly || disabled} />
              <TextFieldController name="inject_depends_duration_hours" label={t('Hours')} type="number" disabled={permissions.readOnly || disabled} />
              <TextFieldController name="inject_depends_duration_minutes" label={t('Minutes')} type="number" disabled={permissions.readOnly || disabled} />
            </div>
          </InjectFormSection>
        )}

        {!isAtomic && (
          <InjectFormSection
            title={t('Execution')}
            helper={t('Time this inject waits for its result before it ends in error, from 1 to 1440 minutes. Example: 60 for an Nmap scan of more than 100 hosts.')}
          >
            <TextFieldController
              name="inject_execution_threshold_minutes"
              label={t('Execution threshold (minutes)')}
              type="number"
              min={EXECUTION_THRESHOLD_MIN}
              max={EXECUTION_THRESHOLD_MAX}
              step={1}
              placeholder={t('Default')}
              helperText={t('Leave empty to use the injector contract default, then the platform setting.')}
              disabled={isSubmitting || disabled || permissions.readOnly}
            />
          </InjectFormSection>
        )}

        {injectorContractContent && (
          <InjectContentForm
            enhancedFields={enhancedFields}
            enhancedFieldsMapByType={enhancedFieldsMapByType}
            injectorContractVariables={injectorContractContent.variables || []}
            readOnly={isSubmitting || disabled || permissions.readOnly}
            injectId={defaultInject.inject_id}
            isAtomic={isAtomic}
            isCreation={isCreation}
            uriVariable={uriVariable}
            variables={variablesFromExerciseOrScenario}
            articles={articlesFromExerciseOrScenario}
          />
        )}

        <div className={classes.injectFormButtonsContainer}>
          <Button type="button" priority="secondary" onClick={handleClose} disabled={isSubmitting}>
            {t('Cancel')}
          </Button>
          <Button
            type="button"
            data-testid="inject-form-submit-button"
            onClick={() => {
              onSubmit(getValues());
            }}
            disabled={isSubmitting || disabled || permissions.readOnly}
          >
            {isCreation ? t('Create') : t('Update')}
          </Button>
        </div>
      </form>
    </FormProvider>
  );
};

export default InjectForm;
