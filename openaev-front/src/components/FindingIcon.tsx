import { Tooltip, TooltipContent, TooltipTrigger } from '@filigran/design-system';
import { BugReportOutlined, InsertDriveFileOutlined } from '@mui/icons-material';
import {
  AccountAlertOutline,
  AccountArrowRight,
  AccountGroupOutline,
  AccountOutline,
  CubeScan,
  DesktopClassic,
  EmailOutline,
  FolderNetworkOutline,
  FormatText,
  Identifier,
  IpOutline,
  KeyOutline,
  MidiPort,
  Numeric,
  ShieldAlertOutline,
  ShieldLockOutline,
  TagSearchOutline,
} from 'mdi-material-ui';
import { type FunctionComponent } from 'react';

interface FindingIconProps {
  findingType: string;
  tooltip?: boolean;
}

const renderIcon = (findingType: string) => {
  switch (findingType) {
    case 'text':
      return <FormatText color="primary" />;
    case 'number':
      return <Numeric color="primary" />;
    case 'port':
      return <MidiPort color="primary" />;
    case 'portscan':
      return <CubeScan color="primary" />;
    case 'ipv4':
      return <IpOutline color="primary" />;
    case 'ipv6':
      return <IpOutline color="primary" />;
    case 'credentials':
      return <KeyOutline color="primary" />;
    case 'email':
      return <EmailOutline color="primary" />;
    case 'cve':
    case 'vulnerability':
      return <BugReportOutlined color="primary" />;
    case 'weakness':
      return <ShieldAlertOutline color="primary" />;
    case 'username':
    case 'admin_username':
      return <AccountOutline color="primary" />;
    case 'share':
      return <FolderNetworkOutline color="primary" />;
    case 'file':
      return <InsertDriveFileOutlined color="primary" />;
    case 'group':
      return <AccountGroupOutline color="primary" />;
    case 'computer':
      return <DesktopClassic color="primary" />;
    case 'password_policy':
      return <ShieldLockOutline color="primary" />;
    case 'delegation':
      return <AccountArrowRight color="primary" />;
    case 'sid':
      return <Identifier color="primary" />;
    case 'account_with_password_not_required':
    case 'asreproastable_account':
    case 'kerberoastable_account':
      return <AccountAlertOutline color="primary" />;
    default:
      return <TagSearchOutline color="primary" />;
  }
};
const FindingIcon: FunctionComponent<FindingIconProps> = ({ findingType, tooltip = false }) => {
  if (tooltip) {
    return (
      <Tooltip>
        <TooltipTrigger asChild>
          <span className="inline-flex">{renderIcon(findingType)}</span>
        </TooltipTrigger>
        <TooltipContent>{findingType}</TooltipContent>
      </Tooltip>
    );
  }
  return renderIcon(findingType);
};

export default FindingIcon;
