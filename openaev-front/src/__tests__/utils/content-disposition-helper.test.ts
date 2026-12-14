import { describe, expect, it } from 'vitest';

import { fileNameFromContentDisposition } from '../../utils/content-disposition-helper';

const DEFAULT_FILE_NAME = 'default.json';

describe('content-disposition-helper', () => {
  describe('Function: fileNameFromContentDisposition()', () => {
    it.each([
      {
        label: 'a plain name',
        header: 'attachment; filename=export.csv',
        expected: 'export.csv',
      },
      {
        label: 'a quoted name with escaped quotes, a backslash and a semicolon',
        header: 'attachment; filename="Q3 \\"plan\\"; v=2 \\\\ a.txt"',
        expected: 'Q3 "plan"; v=2 \\ a.txt',
      },
      {
        label: 'a filename* with accents',
        header: 'attachment; filename*=UTF-8\'\'Q3%3Bv%3D2%C3%A9-2026.json',
        expected: 'Q3;v=2é-2026.json',
      },
      {
        label: 'a filename* after an ascii fallback',
        header: 'attachment; filename="=?UTF-8?Q?=E4=BC=9A=E8=AD=B0.txt?="; filename*=UTF-8\'\'%E4%BC%9A%E8%AD%B0%20%E3%83%A1%E3%83%A2.txt',
        expected: '会議 メモ.txt',
      },
      {
        label: 'a filename* that does not decode, after a quoted name',
        header: 'attachment; filename="report.txt"; filename*=UTF-8\'\'report%E0.txt',
        expected: 'report.txt',
      },
      {
        label: 'a quoted name that contains a filename* text',
        header: 'attachment; filename="notes; filename*=UTF-8\'\'wrong.json"',
        expected: 'notes; filename*=UTF-8\'\'wrong.json',
      },
      {
        label: 'a quoted name that contains a filename* text, then a filename*',
        header: 'attachment; filename="notes; filename*=UTF-8\'\'wrong.json"; filename*=UTF-8\'\'notes%3B%20final.json',
        expected: 'notes; final.json',
      },
      {
        label: 'a quoted name with an escaped quote before a filename* text',
        header: 'attachment; filename="say \\"hi; filename*=UTF-8\'\'x.json\\".txt"',
        expected: 'say "hi; filename*=UTF-8\'\'x.json".txt',
      },
      {
        label: 'a quoted name with a semicolon after a parameter that contains a filename text',
        header: 'attachment; name="draft; filename=old.txt"; filename="minutes; v2.txt"',
        expected: 'minutes; v2.txt',
      },
      {
        label: 'a filename* in ISO-8859-1',
        header: 'attachment; filename="cafe.txt"; filename*=iso-8859-1\'en\'caf%E9.txt',
        expected: 'café.txt',
      },
    ])('given $label, should return the file name', ({ header, expected }) => {
      // Act
      const fileName = fileNameFromContentDisposition(header, DEFAULT_FILE_NAME);

      // Assert
      expect(fileName).toBe(expected);
    });

    it.each([
      {
        label: 'no header',
        header: undefined,
      },
      {
        label: 'an empty header',
        header: '',
      },
      {
        label: 'a header without a file name',
        header: 'attachment',
      },
    ])('given $label, should return the default name', ({ header }) => {
      // Act
      const fileName = fileNameFromContentDisposition(header, DEFAULT_FILE_NAME);

      // Assert
      expect(fileName).toBe(DEFAULT_FILE_NAME);
    });
  });
});
