import { Button, type ButtonProps, Icon } from '@filigran/design-system';
import { type FunctionComponent } from 'react';

// Same look as the "Generate with AI" button of the Remediation tab (DetectionRemediationUseAriane):
// AI variant, secondary, default size, XTM One icon, label on one line.
const GenerateAiButton: FunctionComponent<Omit<ButtonProps, 'variant' | 'priority' | 'startIcon' | 'size'>> = ({ style, ...props }) => (
  <Button
    variant="ia"
    priority="secondary"
    type="button"
    startIcon={<Icon name="custom/xtmone" size={16} aria-hidden />}
    style={{
      whiteSpace: 'nowrap',
      ...style,
    }}
    {...props}
  />
);

export default GenerateAiButton;
