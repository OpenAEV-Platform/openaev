import { describe, expect, it } from 'vitest';

import { DEFAULT_PAYLOAD_EXPECTATIONS, expectationTypeLabelKey } from '../../../../../../admin/components/common/injects/expectations/Expectation';
import {
  isManualExpectation,
  isTechnicalExpectation,
  predefinedExpectations,
} from '../../../../../../admin/components/common/injects/expectations/ExpectationUtils';
import { type InjectExpectationOutput } from '../../../../../../utils/api-types';

describe('Expectation type helpers', () => {
  describe('Function: expectationTypeLabelKey()', () => {
    it.each([
      ['PREVENTION', 'Prevention'],
      ['detection', 'Detection'],
      ['LOGGING', 'Logging'],
      ['HUMAN_RESPONSE', 'Human Response'],
      ['ARTICLE', 'Article'],
      ['NOT_A_TYPE', undefined],
      [undefined, undefined],
    ])('given %s, should return %s', (type, expected) => {
      // -- ACT & ASSERT --
      expect(expectationTypeLabelKey(type)).toBe(expected);
    });
  });

  describe('Functions: isTechnicalExpectation() and isManualExpectation()', () => {
    it.each<[InjectExpectationOutput['inject_expectation_type'], boolean, boolean]>([
      ['PREVENTION', true, false],
      ['DETECTION', true, false],
      ['LOGGING', true, false],
      ['VULNERABILITY', true, false],
      ['MANUAL', false, true],
      ['CHALLENGE', false, true],
      ['ARTICLE', false, true],
    ])('given %s, should be technical: %s, manual: %s', (type, technical, manual) => {
      // -- ACT & ASSERT --
      expect(isTechnicalExpectation(type)).toBe(technical);
      expect(isManualExpectation(type)).toBe(manual);
    });
  });

  describe('Function: predefinedExpectations()', () => {
    const contractExpectations = [
      {
        expectation_type: 'PREVENTION',
        expectation_is_predefined: true,
      },
      {
        expectation_type: 'DETECTION',
        expectation_is_predefined: false,
      },
      {
        expectation_type: 'LOGGING',
        expectation_is_predefined: true,
      },
    ];

    it('should keep only the predefined expectations', () => {
      // -- ACT --
      const predefinedTypes = predefinedExpectations(contractExpectations).map(e => e.expectation_type);

      // -- ASSERT --
      expect(predefinedTypes).toEqual(['PREVENTION', 'LOGGING']);
    });

    it('given no contract expectations, should return an empty list', () => {
      // -- ACT & ASSERT --
      expect(predefinedExpectations(undefined)).toEqual([]);
    });
  });

  describe('Constant: DEFAULT_PAYLOAD_EXPECTATIONS', () => {
    it('should expect Prevention, Detection and Logging', () => {
      // -- ACT & ASSERT --
      expect(DEFAULT_PAYLOAD_EXPECTATIONS).toEqual(['PREVENTION', 'DETECTION', 'LOGGING']);
    });
  });
});
