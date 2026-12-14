// A `"` opens a quoted string; inside it, `\` escapes the next character
const QUOTED_STRING_REGEX = /^"((?:[^"\\]|\\.)*)"?/;
const PERCENT_ENCODED_REGEX = /^(?:[^%]|%[0-9A-Fa-f]{2})*$/;

/**
 * Splits a header on the `;` that sit outside a quoted string.
 */
const splitParameters = (header: string): string[] => {
  const segments: string[] = [];
  let current = '';
  let inQuotes = false;
  let escaped = false;
  for (const char of header) {
    if (!inQuotes && char === ';') {
      segments.push(current);
      current = '';
    } else {
      if (escaped) {
        escaped = false;
      } else if (inQuotes && char === '\\') {
        escaped = true;
      } else if (char === '"') {
        inQuotes = !inQuotes;
      }
      current += char;
    }
  }
  segments.push(current);
  return segments;
};

/**
 * Reads the value of a parameter: a quoted string (unescaped) or a token.
 */
const parameterValue = (rawValue: string): string => {
  const quoted = rawValue.match(QUOTED_STRING_REGEX);
  return quoted ? quoted[1].replace(/\\(.)/g, '$1') : rawValue;
};

/**
 * Reads the parameters of a header, after its first segment, by lower-case name.
 * The first occurrence of a name is the one read.
 */
const parseParameters = (header: string): Map<string, string> => {
  const parameters = new Map<string, string>();
  splitParameters(header).slice(1).forEach((segment) => {
    const separator = segment.indexOf('=');
    if (separator < 0) {
      return;
    }
    const name = segment.slice(0, separator).trim().toLowerCase();
    if (name && !parameters.has(name)) {
      parameters.set(name, parameterValue(segment.slice(separator + 1).trim()));
    }
  });
  return parameters;
};

const decodeIsoLatin1 = (encoded: string): string => encoded.replace(
  /%([0-9A-Fa-f]{2})/g,
  (_, hex: string) => String.fromCharCode(Number.parseInt(hex, 16)),
);

/**
 * Decodes an RFC 5987 value `<charset>'<language>'<percent-encoded value>`, in UTF-8 or ISO-8859-1.
 * Gives `undefined` for another charset or a value that does not decode.
 */
const decodeExtendedValue = (value: string): string | undefined => {
  const parts = value.split('\'');
  if (parts.length !== 3 || !PERCENT_ENCODED_REGEX.test(parts[2])) {
    return undefined;
  }
  const charset = parts[0].toUpperCase();
  if (charset === 'ISO-8859-1') {
    return decodeIsoLatin1(parts[2]);
  }
  if (charset !== 'UTF-8') {
    return undefined;
  }
  try {
    return decodeURIComponent(parts[2]);
  } catch {
    return undefined;
  }
};

/**
 * Reads the file name of a `Content-Disposition` response header.
 * The `filename*` form (UTF-8 or ISO-8859-1, percent-encoded) comes first, then the `filename` form, quoted or not.
 * A `;` or a parameter text inside a quoted string is part of the value.
 *
 * e.g. `attachment; filename="a b.json"; filename*=UTF-8''a%20b.json` → `a b.json`
 *      `attachment; filename="notes; v2.json"` → `notes; v2.json`
 *      `attachment; filename=export.csv` → `export.csv`
 *
 * @param contentDisposition the header value, if any
 * @param defaultFileName the name to use when the header carries no file name
 */
export const fileNameFromContentDisposition = (contentDisposition: string | null | undefined, defaultFileName: string): string => {
  if (!contentDisposition) {
    return defaultFileName;
  }
  const parameters = parseParameters(contentDisposition);
  const extended = parameters.get('filename*');
  const extendedFileName = extended ? decodeExtendedValue(extended) : undefined;
  return extendedFileName || parameters.get('filename') || defaultFileName;
};
