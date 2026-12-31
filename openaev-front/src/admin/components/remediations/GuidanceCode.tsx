import { Text } from '@filigran/design-system';

// A rule or a command, shown whole with its line breaks and indentation.
const GuidanceCode = ({ children }: { children: string }) => (
  <pre style={{
    margin: 0,
    whiteSpace: 'pre-wrap',
    wordBreak: 'break-word',
  }}
  >
    <Text
      variant="content-code"
      style={{
        // The font of the token is not bundled: without a fallback the code is not monospace.
        fontFamily: 'var(--font-content-code), monospace',
        // The theme pads every inline code, which would shift the first line.
        padding: 0,
      }}
    >
      {children}
    </Text>
  </pre>
);

export default GuidanceCode;
