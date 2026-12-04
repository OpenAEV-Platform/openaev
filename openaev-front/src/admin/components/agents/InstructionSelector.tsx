import { Button, Radio, RadioGroup, Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@filigran/design-system';
import { ContentCopyOutlined, TerminalOutlined } from '@mui/icons-material';
import { Alert, CircularProgress, Typography } from '@mui/material';
import { useTheme } from '@mui/material/styles';
import { Bash, DownloadCircleOutline, Powershell } from 'mdi-material-ui';
import { useEffect, useState } from 'react';

import { fetchOpenAevAgentInstallerToken } from '../../../actions/executors/executor-action';
import { fetchCalderaSettings } from '../../../actions/settings/settings-action';
import Tabs, { type TabsEntry } from '../../../components/common/tabs/Tabs';
import useTabs from '../../../components/common/tabs/useTabs';
import { useFormatter } from '../../../components/i18n';
import { type BasePayload, type CalderaSettings, type ExecutorOutput } from '../../../utils/api-types';
import { MESSAGING$ } from '../../../utils/Environment';
import useAuth from '../../../utils/hooks/useAuth';
import { DEFAULT_TENANT_UUID } from '../../../utils/url-helper';
import { copyToClipboard, download } from '../../../utils/utils';
import AndroidEnrollment from './AndroidEnrollment';

const USER = 'user';
const SYSTEM = 'system';
const WINDOWS = 'Windows';
const MACOS = 'MacOS';
const LINUX = 'Linux';
const ANDROID = 'Android';
const x86_64 = 'x86_64';
const OPENAEV_CALDERA = 'openaev_caldera_executor';
const OPENAEV_AGENT = 'openaev_agent';

interface InstructionSelectorProps {
  platform: string;
  selectedExecutor: ExecutorOutput;
}

const InstructionSelector: React.FC<InstructionSelectorProps> = ({ platform, selectedExecutor }) => {
  const theme = useTheme();
  const { t } = useFormatter();
  const [selectedOption, setSelectedOption] = useState(USER);
  const [agentFolder] = useState<null | string>(null);
  const [arch, setArch] = useState<string>(x86_64);
  const [calderaSettings, setCalderaSettings] = useState<null | CalderaSettings[]>(null);
  const [installerToken, setInstallerToken] = useState<string>('');
  const [installerTokenStatus, setInstallerTokenStatus] = useState<'error' | 'loading' | 'ready'>('loading');

  // Fetching data
  useEffect(() => {
    fetchCalderaSettings().then(({ data }) => {
      setCalderaSettings(data);
    });
  }, []);

  const executorCalderaPublicUrl = calderaSettings !== null && Array.isArray(calderaSettings) && calderaSettings.length > 0 ? calderaSettings[0].executor_caldera_public_url : '';

  const tabEntries: TabsEntry[] = platform === MACOS
    ? [
        {
          key: 'Advanced Installation',
          label: t('Advanced Installation'),
        },
      ]
    : [
        {
          key: 'Standard Installation',
          label: t('Standard Installation'),
        },
        {
          key: 'Advanced Installation',
          label: t('Advanced Installation'),
        },
      ];
  const { currentTab, setCurrentTab, handleChangeTab } = useTabs(tabEntries[0].key);

  const { settings, currentUserTenant } = useAuth();
  const tenantPrefix = `/api/tenants/${currentUserTenant?.tenant_id ?? DEFAULT_TENANT_UUID}`;

  useEffect(() => {
    let cancelled = false;
    setInstallerTokenStatus('loading');
    fetchOpenAevAgentInstallerToken(tenantPrefix)
      .then(({ data }) => {
        if (cancelled) return;
        setInstallerToken(data);
        setInstallerTokenStatus('ready');
      })
      .catch(() => {
        // The global error handler ignores 401/404, so raise the toast explicitly, and stop the
        // spinner instead of leaving it spinning forever on a rejected promise.
        if (cancelled) return;
        setInstallerTokenStatus('error');
        MESSAGING$.notifyError(t('Failed to load the agent installer token.'));
      });
    return () => {
      cancelled = true;
    };
  }, [tenantPrefix]);

  const handleOptionChange = (value: string) => {
    setSelectedOption(platform === MACOS ? SYSTEM : value);
  };

  useEffect(() => {
    if (!tabEntries.some(entry => entry.key === currentTab)) {
      setCurrentTab(tabEntries[0].key);
    }
  }, [currentTab, setCurrentTab, tabEntries]);

  useEffect(() => {
    if (platform === MACOS && selectedOption !== SYSTEM) {
      setSelectedOption(SYSTEM);
    }
  }, [platform, selectedOption]);

  const buildInstallationUrl = (baseUrl: string) => {
    if (currentTab === 'Standard Installation') return `${baseUrl}/session-user`;
    if (currentTab === 'Advanced Installation' && selectedOption === USER) return `${baseUrl}/service-user`;
    return `${baseUrl}/service`;
  };
  const buildCalderaInstallerScript = () => {
    switch (platform) {
      case WINDOWS:
        return {
          icon: <Powershell />,
          label: 'powershell',
          defaultAgentFolder: 'C:\\Program Files (x86)\\Filigran\\OAEV Caldera',
          exclusions: `${agentFolder ?? 'C:\\Program Files (x86)\\Filigran\\OAEV Caldera'}
${agentFolder ?? 'C:\\Program Files (x86)\\Filigran\\OAEV Caldera'}\\oaev-agent-caldera.exe
MD5: 68c1795fb45cb9b522d6cf48443fdc37
SHA1: 5f87d06f818ff8cba9e11e8cd1c6f9d990eca0f8
SHA256: 6b180913acb8cdac3fb8d3154a2f6a0bed13c056a477f4f94c4679414ec13b9f
SHA512: 6185b7253eedfa6253f26cd85c4bcfaf05195219b6ab06b43d9b07279d7d0cdd3c957bd58d36058d7cde405bc8c5084f3ac060a6080bfc18a843738d3bee87fd`,
          displayedCode: `$server="${executorCalderaPublicUrl}";
$url="${settings.platform_base_url}/api/implant/caldera/windows/${arch}";
$wc=New-Object System.Net.WebClient;
$data=$wc.DownloadData($url);
get-process | ? {$_.modules.filename -like '${agentFolder ?? 'C:\\Program Files (x86)\\Filigran\\OAEV Caldera'}\\oaev-agent-caldera.exe'} | stop-process -f;
rm -force '${agentFolder ?? 'C:\\Program Files (x86)\\Filigran\\OAEV Caldera'}\\oaev-agent-caldera.exe' -ea ignore;
New-Item -ItemType Directory -Force -Path '${agentFolder ?? 'C:\\Program Files (x86)\\Filigran\\OAEV Caldera'}' | Out-Null;
[io.file]::WriteAllBytes('${agentFolder ?? 'C:\\Program Files (x86)\\Filigran\\OAEV Caldera'}\\oaev-agent-caldera.exe',$data) | Out-Null;
$data=$wc.DownloadData($url + "/ps1");
rm -force 'C:\\Program Files (x86)\\Filigran\\OAEV Caldera\\oaev-agent-caldera.ps1' -ea ignore;
[io.file]::WriteAllBytes('C:\\Program Files (x86)\\Filigran\\OAEV Caldera\\oaev-agent-caldera.ps1',$data) | Out-Null;
New-NetFirewallRule -DisplayName "Allow OpenAEV" -Direction Inbound -Program '${agentFolder ?? 'C:\\Program Files (x86)\\Filigran\\OAEV Caldera'}\\oaev-agent-caldera.exe' -Action Allow | Out-Null;
New-NetFirewallRule -DisplayName "Allow OpenAEV" -Direction Outbound -Program '${agentFolder ?? 'C:\\Program Files (x86)\\Filigran\\OAEV Caldera'}\\oaev-agent-caldera.exe' -Action Allow | Out-Null;
Start-Process -FilePath '${agentFolder ?? 'C:\\Program Files (x86)\\Filigran\\OAEV Caldera'}\\oaev-agent-caldera.exe' -ArgumentList "-server $server -group red" -WindowStyle hidden;
schtasks /create /tn OpenAEVCaldera /sc onlogon /rl highest /tr "Powershell -ExecutionPolicy Bypass -NoProfile -WindowStyle hidden -File 'C:\\Program Files (x86)\\Filigran\\OAEV Caldera\\oaev-agent-caldera.ps1' $server";`,
          code: `$server="${executorCalderaPublicUrl}";$url="${settings.platform_base_url}/api/implant/caldera/windows/${arch}";$wc=New-Object System.Net.WebClient;$data=$wc.DownloadData($url);get-process | ? {$_.modules.filename -like '${agentFolder ?? 'C:\\Program Files (x86)\\Filigran\\OAEV Caldera'}\\oaev-agent-caldera.exe'} | stop-process -f;rm -force '${agentFolder ?? 'C:\\Program Files (x86)\\Filigran\\OAEV Caldera'}\\oaev-agent-caldera.exe' -ea ignore;New-Item -ItemType Directory -Force -Path '${agentFolder ?? 'C:\\Program Files (x86)\\Filigran\\OAEV Caldera'}' | Out-Null;[io.file]::WriteAllBytes('${agentFolder ?? 'C:\\Program Files (x86)\\Filigran\\OAEV Caldera'}\\oaev-agent-caldera.exe',$data) | Out-Null;$data=$wc.DownloadData($url + "/ps1");rm -force 'C:\\Program Files (x86)\\Filigran\\OAEV Caldera\\oaev-agent-caldera.ps1' -ea ignore;[io.file]::WriteAllBytes('C:\\Program Files (x86)\\Filigran\\OAEV Caldera\\oaev-agent-caldera.ps1',$data) | Out-Null;New-NetFirewallRule -DisplayName "Allow OpenAEV" -Direction Inbound -Program '${agentFolder ?? 'C:\\Program Files (x86)\\Filigran\\OAEV Caldera'}\\oaev-agent-caldera.exe' -Action Allow | Out-Null;New-NetFirewallRule -DisplayName "Allow OpenAEV" -Direction Outbound -Program '${agentFolder ?? 'C:\\Program Files (x86)\\Filigran\\OAEV Caldera'}\\oaev-agent-caldera.exe' -Action Allow | Out-Null;Start-Process -FilePath '${agentFolder ?? 'C:\\Program Files (x86)\\Filigran\\OAEV Caldera'}\\oaev-agent-caldera.exe' -ArgumentList "-server $server -group red" -WindowStyle hidden;schtasks /create /tn OpenAEVCaldera /sc onlogon /rl highest /tr "Powershell -ExecutionPolicy Bypass -NoProfile -WindowStyle hidden -File 'C:\\Program Files (x86)\\Filigran\\OAEV Caldera\\oaev-agent-caldera.ps1' $server";`,
        };
      case LINUX:
        return {
          icon: <Bash />,
          label: 'sh',
          defaultAgentFolder: '/opt/openaev-caldera-agent',
          exclusions: `${agentFolder ?? '/opt/openaev-caldera-agent'}
${agentFolder ?? '/opt/openaev-caldera-agent/openaev-caldera-agent'}
MD5: d604c952bb3c6d96621594d39992c499
SHA1: 5b6087f87f5f2ae129f888bba799611836eb39a2
SHA256: 98d1e64445bbef46a36d4724699a386646de78881a1b6f2b346122c76d696c12
SHA512: ca07dc1d0a5297e29327e483f4f35dadb254d96a16a5c33da5ad048e6965a3863d621518a2be40f1a42226c68cbf5e779382a37ee5baa7dd7c538ec73ce059e8`,
          displayedCode: `server="${executorCalderaPublicUrl}";
mkdir -p ${agentFolder ?? '/opt/openaev-caldera-agent'};
curl -s -X GET ${settings.platform_base_url}/api/implant/caldera/linux/${arch} > ${agentFolder ?? '/opt/openaev-caldera-agent'}/openaev-caldera-agent;
chmod +x ${agentFolder ?? '/opt/openaev-caldera-agent'}/openaev-caldera-agent;
nohup ${agentFolder ?? '/opt/openaev-caldera-agent'}/openaev-caldera-agent -server $server -group red &`,
          code: `server="${executorCalderaPublicUrl}";mkdir -p ${agentFolder ?? '/opt/openaev-caldera-agent'};curl -s -X GET ${settings.platform_base_url}/api/implant/caldera/linux/${arch} > ${agentFolder ?? '/opt/openaev-caldera-agent'}/openaev-caldera-agent;chmod +x ${agentFolder ?? '/opt/openaev-caldera-agent'}/openaev-caldera-agent;nohup ${agentFolder ?? '/opt/openaev-caldera-agent'}/openaev-caldera-agent -server $server -group red &`,
        };
      case MACOS:
        return {
          icon: <TerminalOutlined />,
          label: 'sh',
          defaultAgentFolder: '/opt/openaev',
          exclusions: `${agentFolder ?? '/opt/openaev'}
${agentFolder ?? '/opt/openaev/openaev-caldera-agent'}
MD5: 1132906cc40001f51673108847b88d0c
SHA1: 3177df4a8fa13a2e13ce63670c579955ad55df3f
SHA256: 2b4397160925bf6b9dcca0949073fd9b2fc590ab641ea1d1c3d7d36048ed674a
SHA512: f1c8cf0c41c7d193bcb2aad21d7a739c785902c3231e15986b2eb37f911824a802f50cb2dbb509deba1c7a2a535fb7b34cf100303c61a6087102948628133747`,
          displayedCode: `server="${executorCalderaPublicUrl}";
mkdir -p ${agentFolder ?? '/opt/openaev'};
curl -s -X GET ${settings.platform_base_url}/api/implant/caldera/macos/${arch} > ${agentFolder ?? '/opt/openaev-caldera-agent'}/openaev-caldera-agent;
chmod +x ${agentFolder ?? '/opt/openaev-caldera-agent'}/openaev-caldera-agent;
nohup ${agentFolder ?? '/opt/openaev-caldera-agent'}/openaev-caldera-agent -server $server -group red &`,
          code: `server="${executorCalderaPublicUrl}";mkdir -p ${agentFolder ?? '/opt/openaev-caldera-agent'};curl -s -X GET ${settings.platform_base_url}/api/implant/caldera/macos/${arch} > ${agentFolder ?? '/opt/openaev-caldera-agent'}/openaev-caldera-agent;chmod +x ${agentFolder ?? '/opt/openaev-caldera-agent'}/openaev-caldera-agent;nohup ${agentFolder ?? '/opt/openaev-caldera-agent'}/openaev-caldera-agent -server $server -group red &`,
        };
      default:
        return {
          icon: <Bash />,
          label: 'sh',
          defaultAgentFolder: '/opt/openaev-caldera-agent',
          exclusions: `${agentFolder ?? '/opt/openaev-caldera-agent'}
${agentFolder ?? '/opt/openaev-caldera-agent/openaev-caldera-agent'}`,
          displayedCode: `server="${executorCalderaPublicUrl}";
mkdir -p ${agentFolder ?? '/opt/openaev-caldera-agent'};
curl -s -X GET ${settings.platform_base_url}/api/implant/caldera/linux/${arch} > ${agentFolder ?? '/opt/openaev-caldera-agent'}/openaev-caldera-agent;
chmod +x ${agentFolder ?? '/opt/openaev-caldera-agent'}/openaev-caldera-agent;
nohup ${agentFolder ?? '/opt/openaev-caldera-agent'}/openaev-caldera-agent -server $server -group red &`,
          code: `server="${executorCalderaPublicUrl}";mkdir -p ${agentFolder ?? '/opt/openaev-caldera-agent'};curl -s -X GET ${settings.platform_base_url}/api/implant/caldera/linux/${arch} > ${agentFolder ?? '/opt/openaev-caldera-agent'}/openaev-caldera-agent;chmod +x ${agentFolder ?? '/opt/openaev-caldera-agent'}/openaev-caldera-agent;nohup ${agentFolder ?? '/opt/openaev-caldera-agent'}/openaev-caldera-agent -server $server -group red &`,
        };
    }
  };
  const buildOpenAEVInstallerScript = () => {
    const buildExtraParams = (advanced: string, standard: string, other: string) => {
      let result = other;
      if (currentTab === 'Advanced Installation' && selectedOption === USER && platform !== MACOS) {
        result = advanced;
      } else if (currentTab === 'Standard Installation') {
        result = standard;
      }
      return result;
    };
    // The installer endpoint now requires the INSTALL_AGENT capability, so the copy-pasted
    // command must carry the tenant's service-account token itself to authenticate.
    const buildUrlScript2Windows = () => {
      if (currentTab === 'Advanced Installation' && selectedOption === USER) {
        return `&([scriptblock]::Create((iwr -Headers @{Authorization="Bearer ${installerToken}"} ${buildInstallationUrl(settings.platform_base_url + tenantPrefix + '/agent/installer/openaev/windows')}))) ${buildExtraParams('-User USER -Password PASSWORD', '', '')}`;
      }
      return `iex (iwr -Headers @{Authorization="Bearer ${installerToken}"} ${buildInstallationUrl(settings.platform_base_url + tenantPrefix + '/agent/installer/openaev/windows')}).Content`;
    };
    const buildUrlScript2Unix = (baseUrl: string) =>
      `curl -s -H "Authorization: Bearer ${installerToken}" ${buildInstallationUrl(baseUrl)} ${buildExtraParams(' | sudo sh -s -- --user USER --group GROUP', '| sh', '| sudo sh')}`;

    switch (platform) {
      case WINDOWS:
        return {
          icon: <Powershell />,
          label: 'powershell',
          exclusions: '',
          displayedCode: buildUrlScript2Windows(),
          code: buildUrlScript2Windows(),
        };
      case LINUX:
        return {
          icon: <Bash />,
          label: 'sh',
          exclusions: '',
          displayedCode: buildUrlScript2Unix(settings.platform_agent_url + tenantPrefix + '/agent/installer/openaev/linux'),
          code: buildUrlScript2Unix(settings.platform_agent_url + tenantPrefix + '/agent/installer/openaev/linux'),
        };
      case MACOS:
        return {
          icon: <TerminalOutlined />,
          label: 'sh',
          exclusions: '',
          displayedCode: buildUrlScript2Unix(settings.platform_agent_url + tenantPrefix + '/agent/installer/openaev/macos'),
          code: buildUrlScript2Unix(settings.platform_agent_url + tenantPrefix + '/agent/installer/openaev/macos'),
        };
      default:
        return {
          icon: <Bash />,
          label: 'sh',
          exclusions: '',
          displayedCode: buildUrlScript2Unix(settings.platform_agent_url + tenantPrefix + '/agent/installer/openaev/linux'),
          code: buildUrlScript2Unix(settings.platform_agent_url + tenantPrefix + '/agent/installer/openaev/linux'),
        };
    }
  };
  const buildArchitectureFormControl = () => {
    if (platform !== MACOS) return <></>;

    return (
      <Select
        value={arch}
        onValueChange={(next) => {
          const allowedArchs = ['x86_64', 'arm64', 'ALL_ARCHITECTURES'] as const;
          if (allowedArchs.includes(next as BasePayload['payload_execution_arch'])) {
            setArch(next as BasePayload['payload_execution_arch']);
          } else {
            setArch(x86_64);
          }
        }}
      >
        <SelectTrigger className="w-full">
          <SelectValue />
        </SelectTrigger>
        <SelectContent>
          <SelectItem value="x86_64">{t(x86_64)}</SelectItem>
          <SelectItem value="arm64">{t('arm64')}</SelectItem>
        </SelectContent>
      </Select>
    );
  };
  const stepOneInstallationTitle = () => {
    return (
      <Typography variant="h2" style={{ marginTop: theme.spacing(3) }}>
        {t('Step 1 - Install the agent')}
      </Typography>
    );
  };
  const buildStepTwoExclusions = () => {
    const exclusions = selectedExecutor?.executor_type === OPENAEV_CALDERA ? buildCalderaInstallerScript().exclusions : buildOpenAEVInstallerScript().exclusions;
    return (
      <>
        <Typography variant="h2" style={{ marginTop: theme.spacing(2) }}>{t('Step 2 - Add antivirus exclusions')}</Typography>
        <p>
          {t('You will need to add proper antivirus exclusions for this agent (to ensure injects execution to work properly). It may not be necessary in the future but this is generally a good practice to ensure the agent will be always available.')}
        </p>
        <pre style={{ margin: theme.spacing(2, 0, 1) }}>{exclusions}</pre>
      </>
    );
  };
  const buildInstallationScriptsAndActionButtons = () => {
    const fileExtension = platform === WINDOWS ? 'ps1' : 'sh';
    const code = selectedExecutor?.executor_type === OPENAEV_CALDERA ? buildCalderaInstallerScript().code : buildOpenAEVInstallerScript().code;
    const displayedCode = selectedExecutor?.executor_type === OPENAEV_CALDERA ? buildCalderaInstallerScript().displayedCode : buildOpenAEVInstallerScript().displayedCode;

    const buildInstallationMessage = () => {
      let message = '';
      if (selectedExecutor?.executor_type === OPENAEV_AGENT) {
        if (currentTab === 'Standard Installation' && platform === WINDOWS) {
          message = t('Run the following PowerShell snippet in a standard prompt or download the .ps1 script.');
        } else if (currentTab === 'Standard Installation' && platform !== WINDOWS) {
          message = t('Run the following bash snippet in a terminal or download the .sh script.');
        } else if (currentTab !== 'Standard Installation' && platform === WINDOWS && selectedOption === USER) {
          message = `${t('To install, copy and paste the following PowerShell snippet into an elevated prompt or download the .ps1 script.')} ${t('It can be run as administrator or as a standard user depending on the user rights used in the script parameters.')}`;
        } else if (currentTab !== 'Standard Installation' && platform === WINDOWS && selectedOption !== USER) {
          message = `${t('To install, copy and paste the following PowerShell snippet into an elevated prompt or download the .ps1 script and run it with administrator privileges.')} ${t('Installing it as a system grants system-wide privileges.')}`;
        } else if (currentTab !== 'Standard Installation' && platform !== WINDOWS && selectedOption === USER) {
          message = `${t('To install, copy and paste the following bash snippet into a terminal with root privileges, or download the .sh script and run it as root.')} ${t('It can be run as administrator or as a standard user depending on the user rights used in the script parameters.')}`;
        } else if (currentTab !== 'Standard Installation' && platform !== WINDOWS && selectedOption !== USER) {
          message = `${t('To install, copy and paste the following bash snippet into a terminal with root privileges, or download the .sh script and run it as root.')} ${t(`Installing it as a system grants system-wide privileges.`)}`;
        }
      } else if (selectedExecutor?.executor_type !== OPENAEV_AGENT && platform === WINDOWS) {
        message = t('You can whether directly copy and paste the following Powershell snippet in an elevated prompt or download the .ps1 script (and execute it as an administrator).');
      } else if (selectedExecutor?.executor_type !== OPENAEV_AGENT && platform !== WINDOWS) {
        message = t('You can whether directly copy and paste the following bash snippet in a root console or download the .sh script (and execute it as root).');
      }
      return (
        <p>{message}</p>
      );
    };

    return (
      <>
        {buildInstallationMessage()}
        {selectedExecutor?.executor_type === OPENAEV_CALDERA && platform !== WINDOWS && (
          <Alert variant="outlined" severity="warning">
            {t('For the moment, the following snippet or script will not add the agent at boot. Please be sure to add it in rc.local or other files to make it persistent. We will release proper packages in the near future.')}
          </Alert>
        )}
        <pre style={{ margin: theme.spacing(2, 0, 2) }}>{displayedCode}</pre>
        <div style={{
          display: 'flex',
          justifyContent: 'center',
          gap: 8,
        }}
        >
          <Button type="button" priority="secondary" startIcon={<ContentCopyOutlined fontSize="small" />} onClick={() => copyToClipboard(t, code)} style={{ marginBottom: theme.spacing(2) }}>
            {t('Copy')}
          </Button>
          <Button type="button" priority="secondary" startIcon={<DownloadCircleOutline fontSize="small" />} onClick={() => download(displayedCode, `openaev.${fileExtension}`, 'text/plain')} style={{ marginBottom: theme.spacing(2) }}>
            {t('Download')}
          </Button>
        </div>
      </>
    );
  };
  const buildPlatformInstallationForCaldera = () => {
    return (
      <>
        {platform === WINDOWS && (buildInstallationScriptsAndActionButtons())}
        {platform !== WINDOWS && (buildInstallationScriptsAndActionButtons())}
      </>
    );
  };
  const buildStandardInstallation = () => {
    return (
      platform && (
        <>
          <Alert
            variant="outlined"
            severity="info"
            style={{ marginTop: theme.spacing(2) }}
          >
            {`${t('The agent runs in the background as a session and only executes when the user is logged in and active.')} ${t('For further details, refer to the')} `}
            <a target="_blank" href={selectedExecutor?.executor_doc} rel="noreferrer">
              {t('{executor_name} documentation.', { executor_name: selectedExecutor?.executor_name })}
            </a>
          </Alert>
          <p>
            {`${t('Install the agent using your own user account.')} ${platform === WINDOWS ? t('It can be run as administrator or as a standard user, depending on the PowerShell elevation.') : t('This installation requires only local standard privileges.')}`}
          </p>
          {buildInstallationScriptsAndActionButtons()}
        </>
      ));
  };
  const buildAdvancedInstallation = () => {
    return (
      <>
        <Alert
          variant="outlined"
          severity="info"
          style={{ marginTop: theme.spacing(2) }}
        >
          {`${t('The agent runs in the background as a service and starts automatically when the machine powers on.')} ${t('For further details, refer to the')} `}
          <a target="_blank" href={selectedExecutor?.executor_doc} rel="noreferrer">
            {t('{executor_name} documentation.', { executor_name: selectedExecutor?.executor_name })}
          </a>
        </Alert>
        <p>
          {`${platform === MACOS
            ? t('Install the agent as a system service. This installation requires local administrator privileges.')
            : t('Install the agent as a user or a system service. This installation requires local administrator privileges.')}`}
        </p>
        {platform === MACOS && (
          <Alert
            variant="outlined"
            severity="warning"
            style={{ marginTop: theme.spacing(1) }}
          >
            {t('On macOS, only Advanced installation as System is currently available.')}
          </Alert>
        )}
        <div
          style={{
            marginTop: theme.spacing(2),
            display: 'flex',
            flexDirection: 'row',
            gap: '20px',
          }}
        >
          <RadioGroup
            aria-label={t('Installation mode')}
            orientation="horizontal"
            value={selectedOption}
            onValueChange={handleOptionChange}
          >
            {platform !== MACOS && (
              <Radio value={USER} label={t('Install Agent as User')} />
            )}
            <Radio value={SYSTEM} label={t('Install Agent as System')} />
          </RadioGroup>
        </div>
        {
          selectedOption === USER && platform === WINDOWS && (
            <Alert
              variant="outlined"
              severity="info"
              style={{ marginTop: theme.spacing(1) }}
            >
              {`${t('You should add "Log on as a service" policy if you are installing as a user.')} ${t('For further details, refer to the')} `}
              <a target="_blank" href="https://learn.microsoft.com/en-us/system-center/scsm/enable-service-log-on-sm?view=sc-sm-2025" rel="noreferrer">
                {t('Windows documentation.')}
              </a>
            </Alert>
          )
        }
        {
          platform && (buildInstallationScriptsAndActionButtons())
        }
      </>
    );
  };
  const buildOaevAgentPanel = () => {
    if (installerTokenStatus === 'error') {
      // The failure toast is raised in the fetch's catch; no token means no install command to show.
      return null;
    }
    if (installerTokenStatus === 'loading') {
      // The install command embeds the service-account token fetched above; rendering it before
      // that fetch resolves would produce a command with an empty bearer token.
      return (
        <div style={{
          display: 'flex',
          justifyContent: 'center',
          padding: theme.spacing(4),
        }}
        >
          <CircularProgress size={24} />
        </div>
      );
    }
    if (platform === ANDROID) {
      // Android enrols with QR codes (download + deep link), not a shell install command.
      return <AndroidEnrollment baseUrl={settings.platform_base_url ?? ''} tenantPrefix={tenantPrefix} token={installerToken} />;
    }
    return (
      <div>
        <Tabs
          entries={tabEntries}
          currentTab={currentTab}
          onChange={newValue => handleChangeTab(newValue)}
        />
        {currentTab === 'Standard Installation' && (buildStandardInstallation())}
        {currentTab === 'Advanced Installation' && (buildAdvancedInstallation())}
      </div>
    );
  };

  return (
    <div>
      {selectedExecutor && (
        <div style={{ padding: theme.spacing(0, 2, 1) }}>
          {/* Caldera */}
          {selectedExecutor.executor_type === OPENAEV_CALDERA && (
            <div>
              {buildArchitectureFormControl()}
              {stepOneInstallationTitle()}
              <Alert variant="outlined" severity="info">
                {t('Installing the agent is requiring local administrator privileges.')}
              </Alert>
              {buildPlatformInstallationForCaldera()}
              {buildStepTwoExclusions()}
            </div>
          )}

          {/* OAEV */}
          {selectedExecutor && selectedExecutor.executor_type === OPENAEV_AGENT && (
            buildOaevAgentPanel()
          )}
        </div>
      )}
    </div>
  );
};

export default InstructionSelector;
