import qs from 'qs';
import { v4 as uuidv4 } from 'uuid';

import { type Filter, type FilterGroup, type PropertySchemaDTO, type RelatedEntityOutput, type SearchPaginationInput } from '../../../../utils/api-types';
import { isEmpty } from '../../../../utils/object';
import { type GroupOption, type Option } from '../../../../utils/Option';
import { buildSearchPagination } from '../QueryableUtils';

export const generateFilterId = (): string => {
  return uuidv4();
};

export const emptyFilterGroup: FilterGroup = {
  mode: 'and',
  filters: [],
};

export const buildEmptyFilter = (key: string, operator: Filter['operator']): Filter => {
  return {
    id: generateFilterId(),
    key,
    mode: 'and' as Filter['mode'],
    values: [],
    operator,
  };
};

export const buildFilter = (key: string, values: string[], operator: Filter['operator']): Filter => {
  return {
    id: generateFilterId(),
    key,
    mode: 'and' as Filter['mode'],
    values,
    operator,
  };
};

export const EXTERNAL_ID_PARAM = 'external_id';

/**
 * The state of a list opened on one object: `?external_id=<id>`, matched exactly. `scope` holds the filters
 * the id needs to name that object only, e.g. the type of a finding.
 */
export const buildExternalIdSearch = (
  searchParams: URLSearchParams,
  key: string,
  defaults: Partial<SearchPaginationInput>,
  scope: Filter[] = [],
): Partial<SearchPaginationInput> | undefined => {
  const externalId = searchParams.get(EXTERNAL_ID_PARAM);
  if (!externalId) {
    return undefined;
  }
  return {
    ...defaults,
    filterGroup: {
      mode: 'and',
      filters: [...scope, buildFilter(key, [externalId], 'eq')],
    },
  };
};

export const isExistingFilter = (filterGroup: FilterGroup, key: string) => {
  return filterGroup.filters?.find(f => f.key === key);
};

export const isEmptyFilter = (filterGroup: FilterGroup, key: string) => {
  const filter = filterGroup.filters?.find(f => f.key === key);
  return !filter || isEmpty(filter.values);
};

export const craftedDocumentFilter = (item: RelatedEntityOutput, keyFilter: string, key: string) => {
  return btoa(qs.stringify({
    ...buildSearchPagination({
      filterGroup: {
        mode: 'and',
        filters: [
          {
            id: generateFilterId(),
            key: keyFilter,
            operator: 'eq',
            values: [item.name ?? ''],
          },
        ],
      },
    }),
    key: key,
  }, { allowEmptyArrays: true }));
};

// -- OPERATOR --

export const convertOperatorToIcon = (t: (text: string) => string, operator: Filter['operator']) => {
  switch (operator) {
    case 'eq':
      return <>&nbsp;=</>;
    case 'not_eq':
      return <>&nbsp;&#8800;</>;
    case 'not_contains':
      return (
        <>
          &nbsp;
          {t('not contains')}
        </>
      );
    case 'contains':
      return (
        <>
          &nbsp;
          {t('contains')}
        </>
      );
    case 'starts_with':
      return (
        <>
          &nbsp;
          {t('starts with')}
        </>
      );
    case 'not_starts_with':
      return (
        <>
          &nbsp;
          {t('not starts with')}
        </>
      );
    case 'gt':
      return <>&nbsp;&#62;</>;
    case 'gte':
      return <>&nbsp;&#8805;</>;
    case 'lt':
      return <>&nbsp;&#60;</>;
    case 'lte':
      return <>&nbsp;&#8804;</>;
    case 'empty':
      return (
        <>
          &nbsp;
          {t('is empty')}
        </>
      );
    case 'not_empty':
      return (
        <>
          &nbsp;
          {t('is not empty')}
        </>
      );
    default:
      return null;
  }
};

export const OperatorKeyValues: { [key: string]: string } = {
  eq: 'Equals',
  not_eq: 'Not equals',
  contains: 'Contains',
  not_contains: 'Not contains',
  starts_with: 'Starts with',
  not_starts_with: 'Not starts with',
  gt: 'Greater than',
  gte: 'Greater than/ Equals',
  lt: 'Lower than',
  lte: 'Lower than/ Equals',
  empty: 'Empty',
  not_empty: 'Not empty',
};

const NUMERIC_PROPERTY_TYPES = ['double', 'float', 'integer', 'long', 'short', 'bigdecimal'];

export const isNumericProperty = (propertySchema: PropertySchemaDTO) => NUMERIC_PROPERTY_TYPES.includes(propertySchema.schema_property_type);

export const availableOperators = (propertySchema: PropertySchemaDTO) => {
  if (propertySchema.schema_property_override_operators && propertySchema.schema_property_override_operators.length > 0) {
    return propertySchema.schema_property_override_operators;
  }
  // Date
  if (propertySchema.schema_property_type.includes('instant')) {
    return ['gt', 'gte', 'lt', 'lte', 'empty', 'not_empty'];
  }
  // Number (Java simple names, lowercased by the schema DTO): comparison
  // operators. Only ES-backed properties are numeric today - the ES engine
  // supports range queries on any field, while no JPA schema exposes a
  // filterable numeric property (its gt/lt path only parses dates).
  if (isNumericProperty(propertySchema)) {
    return ['gte', 'lte', 'gt', 'lt', 'eq', 'not_eq', 'empty', 'not_empty'];
  }
  // Enum & not array
  if (propertySchema.schema_property_values && !propertySchema.schema_property_type_array) {
    return ['eq', 'not_eq', 'empty', 'not_empty'];
  }
  // Dynamic value & not array
  if (propertySchema.schema_property_has_dynamic_value && !propertySchema.schema_property_type_array) {
    return ['eq', 'not_eq', 'empty', 'not_empty'];
  }
  // Array
  if (propertySchema.schema_property_type_array) {
    return ['contains', 'not_contains', 'empty', 'not_empty'];
  }
  return [
    'eq',
    'not_eq',
    'contains',
    'not_contains',
    'starts_with',
    'not_starts_with',
  ];
};

export const convertJsonClassToJavaClass = (input: string) => {
  const segments = input.split('_');

  return segments
    .map((segment) => {
      return segment.charAt(0).toUpperCase() + segment.slice(1);
    })
    .join('');
};

export const getSelectedOptions = (
  entitiesOptions: Array<GroupOption | Option>,
  filterValues: string[],
  t_i18n: (s: string) => string,
): GroupOption[] => {
  const selectedGroup = t_i18n('selected').replace(/^./, letter => letter.toUpperCase());

  return filterValues
    .map((value) => {
      const selectedOption = entitiesOptions.find(option => option.id === value);
      if (selectedOption) {
        return {
          ...selectedOption,
          group: selectedGroup,
        };
      }
      return {
        id: value,
        label: value,
        group: selectedGroup,
      };
    })
    .sort((a, b) => a.label.localeCompare(b.label));
};
