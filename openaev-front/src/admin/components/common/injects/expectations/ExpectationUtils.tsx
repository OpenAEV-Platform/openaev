import { type InjectExpectationOutput, type InjectExpectationResult } from '../../../../../utils/api-types';
import expectationIconByType from '../../ExpectationIconByType';
import { type ExpectationInput, ExpectationType, HUMAN_EXPECTATION_TYPES, type InjectExpectationsStore, TECHNICAL_EXPECTATION_TYPES } from './Expectation';

export const FAILED = 'Failed';
export const SUCCESS = 'Successful';

const AUTOMATIC_EXPECTATION_TYPES: InjectExpectationOutput['inject_expectation_type'][] = [
  ExpectationType.ARTICLE,
  ExpectationType.PREVENTION,
  ExpectationType.DETECTION,
  ExpectationType.LOGGING,
  ExpectationType.VULNERABILITY,
];

export const isAutomatic = (type: InjectExpectationOutput['inject_expectation_type']) => AUTOMATIC_EXPECTATION_TYPES.includes(type);

// Single source of truth for expectation-type icons (shared coherent set).
export const typeIcon = (type: string) => expectationIconByType(type);

export const isTechnicalExpectation = (type: InjectExpectationOutput['inject_expectation_type']) => TECHNICAL_EXPECTATION_TYPES.includes(type);

export const isManualExpectation = (type: InjectExpectationOutput['inject_expectation_type']) => HUMAN_EXPECTATION_TYPES.includes(type);

// A contract can declare several definitions of one type (e.g. the phishing steps, all MANUAL): each one
// is then told apart by its name, which the phishing scoring also matches on.
export const hasSeveralDefinitions = (definitions: ExpectationInput[], type: ExpectationInput['expectation_type']) => definitions
  .filter(definition => definition.expectation_type === type).length > 1;

export const isSameDefinition = (a: ExpectationInput, b: ExpectationInput) => a.expectation_type === b.expectation_type
  && a.expectation_name === b.expectation_name;

// A contract keeps the Logging expectation it was synchronised with while the preview feature was
// on: new content must not take it from the contract once the feature is off.
export const enabledExpectations = <T extends { expectation_type: string }>(
  expectations: T[] | undefined,
  isLoggingEnabled: boolean,
): T[] => (expectations ?? []).filter(expectation => isLoggingEnabled || expectation.expectation_type !== ExpectationType.LOGGING);

// The contract expectations a new inject starts with.
export const predefinedExpectations = <T extends {
  expectation_type: string;
  expectation_is_predefined?: boolean;
}>(
  expectations: T[] | undefined,
  isLoggingEnabled: boolean,
): T[] => enabledExpectations(expectations, isLoggingEnabled).filter(expectation => expectation.expectation_is_predefined);

/**
 * Returns a formatted label for the source of an expectation result.
 *
 * @param {InjectExpectationResult | null | undefined} expectationResult - The result object containing source information.
 * @returns {string} The formatted source label, e.g. "sourceName (sourcePlatform)" or "-" if not available.
 */
export const getSourceLabel = (
  expectationResult?: InjectExpectationResult | null,
): string => {
  const sourceName = expectationResult?.sourceName?.trim();
  const sourcePlatform = expectationResult?.sourcePlatform?.trim();

  if (!sourceName) {
    return '-';
  }

  return sourcePlatform ? `${sourceName} (${sourcePlatform})` : sourceName;
};

export const groupedByAsset = (es: InjectExpectationsStore[]): Map<string, InjectExpectationsStore[]> => {
  return es.reduce((group, expectation) => {
    const { inject_expectation_asset } = expectation;
    if (inject_expectation_asset) {
      const values = group.get(inject_expectation_asset) ?? [];
      values.push(expectation);
      group.set(inject_expectation_asset, values);
    }
    return group;
  }, new Map());
};

export const isAssetGroupExpectation = (injectExpectation: InjectExpectationOutput) => {
  return injectExpectation.inject_expectation_asset_group != null
    && injectExpectation.inject_expectation_asset == null
    && injectExpectation.inject_expectation_agent == null;
};

export const isAssetExpectation = (injectExpectation: InjectExpectationOutput) => {
  return injectExpectation.inject_expectation_asset != null
    && injectExpectation.inject_expectation_agent == null;
};

export const isAgentExpectation = (injectExpectation: InjectExpectationOutput) => {
  return injectExpectation.inject_expectation_agent != null;
};

export const isPlayerExpectation = (injectExpectation: InjectExpectationOutput) => {
  return injectExpectation.inject_expectation_user != null;
};

export const useIsManuallyUpdatable = (injectExpectation: InjectExpectationOutput) => {
  const expectationType = injectExpectation.inject_expectation_type;

  // Technical: manually updatable at agent level (result on that agent only, then
  // propagated up) and at asset level (result written on each agent of the endpoint).
  // Asset groups are always computed from their assets, never updated directly.
  if (isTechnicalExpectation(expectationType)) {
    return !isAssetGroupExpectation(injectExpectation);
  }
  return isManualExpectation(expectationType);
};
