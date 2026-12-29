import { createElement, type CSSProperties } from 'react';

import { initSorting } from '../../../../components/common/queryable/Page';
import { type Header } from '../../../../components/common/SortHeadersList';
import ItemTenants from '../../../../components/items/ItemTenants';
import { type SortField, type UserOutput } from '../../../../utils/api-types';

// Local Storage
export const LOCAL_STORAGE_KEY_TENANT_USER = 'tenant_users';
export const LOCAL_STORAGE_KEY_PLATFORM_USER = 'platform_users';

// Entity
export const ENTITY_USER_PREFIX = 'user';

// Fields
const FIELD_EMAIL = 'user_email';
const FIELD_FIRSTNAME = 'user_firstname';
const FIELD_LASTNAME = 'user_lastname';
const FIELD_TENANTS = 'user_tenants';
const FIELD_USER_TYPE = 'user_type';

// Inline Styles
export const USER_INLINE_STYLES: Record<string, CSSProperties> = {
  [FIELD_EMAIL]: { width: '25%' },
  [FIELD_FIRSTNAME]: { width: '15%' },
  [FIELD_LASTNAME]: { width: '15%' },
};

export const PLATFORM_USER_INLINE_STYLES: Record<string, CSSProperties> = {
  ...USER_INLINE_STYLES,
  [FIELD_TENANTS]: { width: '35%' },
};

// Headers
type UserHeaderFields = Pick<UserOutput, 'user_email' | 'user_firstname' | 'user_lastname'>;

export const getUserHeaders = (t: (text: string) => string): Header[] => [
  {
    field: FIELD_EMAIL,
    label: t('Email address'),
    isSortable: true,
    value: (user: UserHeaderFields) => user.user_email,
  },
  {
    field: FIELD_FIRSTNAME,
    label: t('Firstname'),
    isSortable: true,
    value: (user: UserHeaderFields) => user.user_firstname || '-',
  },
  {
    field: FIELD_LASTNAME,
    label: t('Lastname'),
    isSortable: true,
    value: (user: UserHeaderFields) => user.user_lastname || '-',
  },
];

export const getPlatformUserHeaders = (t: (text: string) => string): Header[] => [
  ...getUserHeaders(t),
  {
    field: FIELD_TENANTS,
    label: 'Tenants',
    isSortable: false,
    value: (user: UserOutput) => createElement(ItemTenants, { tenants: user.user_tenants }),
  },
];

// Filters
export const USER_FILTERS = [FIELD_EMAIL, FIELD_FIRSTNAME, FIELD_LASTNAME];
export const PLATFORM_USER_FILTERS = [...USER_FILTERS, FIELD_USER_TYPE];

// Sorts
export const TENANT_USER_SORTS: SortField[] = initSorting(FIELD_FIRSTNAME);
export const PLATFORM_USER_SORTS: SortField[] = initSorting(FIELD_EMAIL);
