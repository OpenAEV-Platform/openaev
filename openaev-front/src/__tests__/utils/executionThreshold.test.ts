import { describe, expect, it } from 'vitest';

import {
  executionThresholdFieldValue,
  isValidExecutionThresholdMinutes,
  parseExecutionThresholdMinutes,
} from '../../utils/executionThreshold';

describe('Execution threshold utils', () => {
  describe('Function: parseExecutionThresholdMinutes()', () => {
    it('given an empty field, should return null (no override)', () => {
      expect(parseExecutionThresholdMinutes('')).toBeNull();
      expect(parseExecutionThresholdMinutes('  ')).toBeNull();
      expect(parseExecutionThresholdMinutes(null)).toBeNull();
      expect(parseExecutionThresholdMinutes(undefined)).toBeNull();
    });

    it('given typed minutes, should return the number', () => {
      expect(parseExecutionThresholdMinutes('60')).toBe(60);
      expect(parseExecutionThresholdMinutes(1440)).toBe(1440);
    });
  });

  describe('Function: executionThresholdFieldValue()', () => {
    it('given no stored value, should return an empty field', () => {
      expect(executionThresholdFieldValue(null)).toBe('');
      expect(executionThresholdFieldValue(undefined)).toBe('');
    });

    it('given stored minutes, should return them', () => {
      expect(executionThresholdFieldValue(60)).toBe(60);
    });
  });

  describe('Function: isValidExecutionThresholdMinutes()', () => {
    it('given an empty field, should be valid', () => {
      expect(isValidExecutionThresholdMinutes('')).toBe(true);
      expect(isValidExecutionThresholdMinutes(null)).toBe(true);
    });

    it('given whole minutes from 1 to 1440, should be valid', () => {
      expect(isValidExecutionThresholdMinutes('1')).toBe(true);
      expect(isValidExecutionThresholdMinutes(60)).toBe(true);
      expect(isValidExecutionThresholdMinutes('1440')).toBe(true);
    });

    it('given a value out of range or not whole, should be invalid', () => {
      expect(isValidExecutionThresholdMinutes('0')).toBe(false);
      expect(isValidExecutionThresholdMinutes(1441)).toBe(false);
      expect(isValidExecutionThresholdMinutes('-5')).toBe(false);
      expect(isValidExecutionThresholdMinutes('1.5')).toBe(false);
      expect(isValidExecutionThresholdMinutes('abc')).toBe(false);
    });
  });
});
