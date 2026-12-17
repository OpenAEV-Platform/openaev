import { describe, expect, it } from 'vitest';

import { splitPhoneNumber } from '../../utils/Option';

describe('splitPhoneNumber', () => {
  it('given no number should return an empty national number without country', () => {
    // Act
    const result = splitPhoneNumber(undefined);

    // Assert
    expect(result).toEqual({ nationalNumber: '' });
  });

  it('given a french number should split the dial code from the national number', () => {
    // Act
    const result = splitPhoneNumber('+33612345678');

    // Assert
    expect(result.country?.id).toBe('FRA');
    expect(result.nationalNumber).toBe('612345678');
  });

  it('given a dial code sharing its prefix with a shorter one should match the longest', () => {
    // Act: +1684 (American Samoa) also starts with +1
    const result = splitPhoneNumber('+16845551234');

    // Assert
    expect(result.country?.dialCode).toBe('+1684');
    expect(result.nationalNumber).toBe('5551234');
  });

  it('given a number without dial code should keep it whole as the national number', () => {
    // Act
    const result = splitPhoneNumber('0612345678');

    // Assert
    expect(result.country).toBeUndefined();
    expect(result.nationalNumber).toBe('0612345678');
  });

  it.each([
    ['a canadian number', 'CAN', '+12685551234', 'CAN', '2685551234'],
    ['an antiguan number', 'ATG', '+12685551234', 'ATG', '5551234'],
    ['a number from another country', 'FRA', '+12685551234', 'ATG', '5551234'],
  ])('given %s and the user country %s should split %s with the dial code of %s', (_, preferred, phone, country, nationalNumber) => {
    // Act: +1 is shared, +1268 (Antigua) also starts with it
    const result = splitPhoneNumber(phone, preferred);

    // Assert
    expect(result.country?.id).toBe(country);
    expect(result.nationalNumber).toBe(nationalNumber);
  });
});
