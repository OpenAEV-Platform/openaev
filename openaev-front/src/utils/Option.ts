import countriesJson from '../static/geo/countries.json';
import {
  type AttackPattern,
  type KillChainPhase,
  type Organization,
  type Tag,
  type UserTenantOutput,
} from './api-types';
import { validHexColor } from './Colors';

interface Country {
  code: string;
  name: string;
  dialCode: string;
}

type Countries = Country[];

export interface Option {
  id: string;
  label: string;
  color?: string;
  /** Renders the option label in italic (e.g. hardcoded "Platform default"). */
  italic?: boolean;
}

export interface GroupOption extends Option { group: string }

const countries = countriesJson as Countries;

export const createGroupOption: (id: string, label: string, group: string, color?: string) => GroupOption = (id, label, group, color?) => {
  return {
    id: id,
    label: label,
    group: group,
    color: color,
  };
};

export const tagOptions = (
  tag_ids: string[] | undefined,
  tagsMap: Record<string, Tag>,
) => (tag_ids ?? [])
  .map(tagId => tagsMap[tagId])
  .filter(tagItem => tagItem !== undefined)
  .map(
    tagItem => ({
      id: tagItem.tag_id,
      label: tagItem.tag_name,
      color: validHexColor(tagItem.tag_color),
    }) as Option,
  );

export const attackPatternOptions = (
  attack_pattern_ids: string[] | undefined,
  attackPatternsMap: Record<string, AttackPattern>,
  killChainPhasesMap: Record<string, KillChainPhase>,
) => (attack_pattern_ids ?? [])
  .map(attackPatternId => attackPatternsMap[attackPatternId])
  .filter(attackPatternItem => attackPatternItem !== undefined)
  .map(
    (attackPatternItem) => {
      const killChainPhase = attackPatternItem.attack_pattern_kill_chain_phases?.[0];
      const killChainName = killChainPhase ? killChainPhasesMap[killChainPhase]?.phase_kill_chain_name ?? null : null;
      return {
        id: attackPatternItem.attack_pattern_id,
        label: killChainName ? `[${killChainName}] [${attackPatternItem.attack_pattern_external_id}] ${attackPatternItem.attack_pattern_name}` : `[${attackPatternItem.attack_pattern_external_id}] ${attackPatternItem.attack_pattern_name}`,
      } as Option;
    },
  );

export const killChainPhaseOptions = (
  kill_chain_phase_ids: string[] | undefined,
  killChainPhasesMap: Record<string, KillChainPhase>,
) => (kill_chain_phase_ids ?? [])
  .map(killChainPhaseId => killChainPhasesMap[killChainPhaseId])
  .filter(killChainPhaseItem => killChainPhaseItem !== undefined)
  .map(
    killChainPhaseItem => ({
      id: killChainPhaseItem.phase_id,
      label: `[${killChainPhaseItem.phase_kill_chain_name}] ${killChainPhaseItem.phase_name}`,
    }) as Option,
  );

export const organizationOption = (
  organizationId: string | undefined,
  organizationsMap: Record<string, Organization>,
) => {
  if (!organizationId) {
    return undefined;
  }
  const value = organizationsMap[organizationId];
  return value
    ? ({
        id: value.organization_id,
        label: value.organization_name,
      } as Option)
    : undefined;
};

export const countryOptions = () => countries.map(
  n => ({
    id: n.code,
    label: n.name,
  }) as Option,
);

export const countryOption = (iso3: string | undefined) => {
  if (!iso3) {
    return undefined;
  }
  const country = countries.find(n => n.code === iso3);
  if (!country) {
    return undefined;
  }
  return {
    id: country.code,
    label: country.name,
  } as Option;
};

export interface DialCodeOption extends Option { dialCode: string }

const DIAL_CODE_OPTIONS: readonly DialCodeOption[] = countries.map(n => ({
  id: n.code,
  label: n.name,
  dialCode: n.dialCode,
}));

const DIAL_CODE_OPTIONS_BY_ID = new Map(DIAL_CODE_OPTIONS.map(option => [option.id, option]));

const DIAL_CODE_OPTIONS_BY_LENGTH_DESC = [...DIAL_CODE_OPTIONS].sort((a, b) => b.dialCode.length - a.dialCode.length);

export const dialCodeOptions = (): readonly DialCodeOption[] => DIAL_CODE_OPTIONS;

export const dialCodeOption = (iso3: string | undefined): DialCodeOption | undefined => (iso3 ? DIAL_CODE_OPTIONS_BY_ID.get(iso3) : undefined);

/**
 * Splits a phone number into its dial code country and its national part.
 * Dial codes are shared (+1 is the code of Canada, the United States and, followed by an area
 * code, of Caribbean countries), so the preferred country (the user's own) wins when its dial code
 * starts the number. Otherwise the longest dial code wins, so "+1684" beats "+1".
 */
export const splitPhoneNumber = (
  phoneNumber: string | undefined,
  preferredCountryCode?: string,
): {
  country?: DialCodeOption;
  nationalNumber: string;
} => {
  if (!phoneNumber) {
    return { nationalNumber: '' };
  }
  const preferred = dialCodeOption(preferredCountryCode);
  const country = preferred && phoneNumber.startsWith(preferred.dialCode)
    ? preferred
    : DIAL_CODE_OPTIONS_BY_LENGTH_DESC.find(o => phoneNumber.startsWith(o.dialCode));
  return {
    country,
    nationalNumber: country
      ? phoneNumber.slice(country.dialCode.length)
      : phoneNumber,
  };
};

export const tenantOptions = (
  tenants: UserTenantOutput[] | undefined,
): Option[] => (tenants ?? [])
  .filter(t => t.tenant_id)
  .map(t => ({
    id: t.tenant_id!,
    label: t.tenant_name ?? '',
  }));
