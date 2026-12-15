import { type ApiEndpoints, type ChatMode, ChatPanel } from '@filigran/chatbot';
import { Alert, SvgIcon } from '@mui/material';
import type { Theme } from '@mui/material/styles';
import { useTheme } from '@mui/material/styles';
import { LogoXtmOneIcon } from 'filigran-icon';
import type React from 'react';
import { useEffect, useState } from 'react';
import { createPortal } from 'react-dom';
import { useIntl } from 'react-intl';
import { useLocation } from 'react-router';

import { useFormatter } from '../../../components/i18n';
import { api } from '../../../network';
import useBannerSettings from '../../../public/components/systembanners/useBannerSettings';
import { MESSAGING$ } from '../../../utils/Environment';
import useAuth from '../../../utils/hooks/useAuth';
import { toHttpUrl } from '../../../utils/url-helper';
import installChatbotCsrf from './installChatbotCsrf';

interface AskArianePanelProps {
  mode: ChatMode;
  onClose: () => void;
  onModeChange: (mode: ChatMode) => void;
  onWidthChange?: (width: number) => void;
  onResizeStart?: () => void;
  onResizeEnd?: () => void;
}

type AgentFetchState = 'loading' | 'success' | 'no_agents' | 'error';

// Paths relative to the '/api/xtmone/chat' proxy base. Every route the panel
// uses must be named here: the chatbot defaults ('/chat/...') assume XTM One
// paths and 404 behind the OpenAEV proxy.
const CHAT_API_ENDPOINTS = {
  agents: '/agents',
  messages: '/messages',
  steer: '/messages/steer',
  // Setting these is what makes the panel advertise `supports_tool_approval`
  // upstream; left unset it never claims support and gated tools degrade to
  // a plain assistant message instead of pausing the turn.
  approve: '/messages/approve',
  pendingApprovals: '/conversations',
  // The conversation's event stream ('/conversations/{id}/events'): a turn whose
  // own stream dropped (a background tab, back online) is followed there
  // instead of staying on "thinking" until a reload. Naming it also makes the
  // panel send X-Chat-Client-Id, so its own turns are never relayed back.
  events: '/conversations',
  sessions: '/sessions',
  upload: '/upload',
  download: '/files',
  // Composer prompt picker and quota indicator: the chatbot hides either one
  // whenever its route fails or has nothing to show.
  prompts: '/prompts',
  quota: '/quota',
  // Base of the per-message rating route: the chatbot appends
  // '/{conversationId}/messages/{messageId}/feedback' (POST rates, DELETE retracts).
  feedback: '/conversations',
  // Base of the deck, report and video routes: a card downloads one through
  // POST '/{kind}/{id}/download' and follows a video still rendering through
  // GET '/{kind}/{id}'. Unset, the cards only link to XTM One.
  artifacts: '/artifacts',
} satisfies ApiEndpoints;

const AskArianePanel: React.FC<AskArianePanelProps> = ({
  mode,
  onClose,
  onModeChange,
  onWidthChange,
  onResizeStart,
  onResizeEnd,
}) => {
  const theme = useTheme<Theme>();
  const { t, locale } = useFormatter();
  const { messages } = useIntl();
  // The chatbot calls t(key) with no values and fills '{quota}', '{count}'...
  // itself, so it gets the raw catalog string: through formatMessage those
  // placeholders are ICU arguments with no value and log a FORMAT_ERROR.
  const chatbotT = (key: string) => {
    const message = messages[key];
    return typeof message === 'string' ? message : key;
  };
  const location = useLocation();
  const { me, settings } = useAuth();
  const [container, setContainer] = useState<HTMLDivElement | null>(null);
  const [agentFetchState, setAgentFetchState] = useState<AgentFetchState>('loading');

  // Sit flush under the app bar, pushed down by any active top banner (EE trial,
  // system messages) so the panel never slides under the header when a banner
  // is shown.
  const { bannerHeightNumber } = useBannerSettings(settings);
  const headerHeight = parseFloat(
    getComputedStyle(document.documentElement).getPropertyValue('--fds-header-height'),
  );
  const topOffset = (Number.isFinite(headerHeight) ? headerHeight : 68) + bannerHeightNumber;
  const firstName = me.user_email?.split('@')[0] ?? 'User';
  // `ai` is a required PaletteColor (components/Theme.ts), so the literal
  // fallback was unreachable — and it carried the DARK value, which would
  // have been wrong in light mode had it ever been reached.
  const accentColor = theme.palette.ai.main;
  // Guarded by the shared http(s)-only helper: the URL is forwarded to the
  // chatbot widget as `agentDashboardUrl` (an anchor href), so a misconfigured
  // scheme must never reach it.
  const xtmOneUrl = toHttpUrl(settings.platform_xtm_one_url) || '';
  const isDarkMode = theme.palette.mode === 'dark';

  const logoIcon = (
    <SvgIcon
      component={LogoXtmOneIcon}
      inheritViewBox
      sx={{
        fontSize: 'inherit',
        color: 'inherit',
      }}
    />
  );

  const promptSuggestions = [
    t('Help me create a new simulation scenario'),
    t('What are the latest attack patterns?'),
    t('How do I configure detection rules?'),
    t('Summarize my recent findings'),
  ];

  // Forward the user's current in-app location so the agent is always aware
  // of the page (URI) the question is being asked from, e.g.
  // `/admin/atomic_testings/<id>`. Only the pathname is sent — the query
  // string is intentionally omitted to avoid forwarding UI state (filters,
  // view settings, …) that would bloat the payload and could leak more than
  // the agent needs. The shape is extensible — more context (page title,
  // selected entity, etc.) can be added later.
  const pageContext = { url: location.pathname };

  useEffect(() => {
    installChatbotCsrf();
    // Bootstrap the Spring Security XSRF-TOKEN cookie before the chatbot
    // widget fires its first mutating request, so installChatbotCsrf can
    // inject the X-XSRF-TOKEN header.
    api().get('/csrf').catch(() => undefined).finally(() => {
      // `credentials: 'include'` keeps this call consistent with the `withCredentials: true`
      // axios instance and avoids 401/403 in cross-origin deployments.
      fetch('/api/xtmone/chat/agents', { credentials: 'include' })
        .then((response) => {
          if (response.ok) {
            setAgentFetchState('success');
          } else if (response.status === 404) {
            setAgentFetchState('no_agents');
          } else {
            setAgentFetchState('error');
          }
        })
        .catch(() => {
          setAgentFetchState('error');
        });
    });
  }, []);

  useEffect(() => {
    const div = document.createElement('div');
    div.id = 'ask-ariane-portal';
    div.className = isDarkMode ? 'dark' : '';
    document.body.appendChild(div);
    setContainer(div);
    return () => {
      document.body.removeChild(div);
    };
  }, []);

  useEffect(() => {
    if (container) {
      container.className = isDarkMode ? 'dark' : '';
      // The design system controls inside the panel (icon highlight, Button,
      // Chip focus ring) paint from the host's brand family, which is the
      // OpenAEV blue. Ask Ariane is an AI surface: its brand family is the AI
      // purple it already passes as accent, as in XTM One mode. Declared on the
      // portal itself because the `dark` class re-declares the family on this
      // element. The dark hover step lightens (purple-200) to keep AA (F18).
      container.style.setProperty('--color-filigran-brand-primary', accentColor);
      container.style.setProperty('--color-filigran-brand-secondary', 'var(--color-filigran-ia-secondary)');
      container.style.setProperty(
        '--color-filigran-brand-tertiary',
        isDarkMode ? 'var(--purple-200)' : 'var(--color-filigran-ia-tertiary)',
      );
      container.style.setProperty('--icon-highlight', accentColor);
    }
  }, [isDarkMode, accentColor, container]);

  if (!container) {
    return null;
  }

  if (agentFetchState === 'error' || agentFetchState === 'no_agents') {
    const severity = agentFetchState === 'no_agents' ? 'info' : 'error';
    const message = agentFetchState === 'no_agents'
      ? t('No AI assistant agents are available at the moment.')
      : t('The AI assistant service is currently unavailable. Please try again later.');
    return createPortal(
      <div
        style={{
          position: 'fixed',
          right: 0,
          top: topOffset,
          bottom: 0,
          width: 400,
          zIndex: 1200,
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'center',
          backgroundColor: theme.palette.background.paper,
          borderLeft: `1px solid ${theme.palette.divider}`,
        }}
      >
        <Alert severity={severity} sx={{ m: 2 }}>
          {message}
        </Alert>
      </div>,
      container,
    );
  }

  if (agentFetchState === 'loading') {
    return null;
  }

  const chatPanelProps = {
    mode,
    onClose,
    onModeChange,
    topOffset,
    backendType: 'rest' as const,
    apiBaseUrl: '/api/xtmone/chat',
    apiEndpoints: CHAT_API_ENDPOINTS,
    user: { firstName },
    disableFileManagement: false,
    t: chatbotT,
    locale,
    accentColor,
    logoIcon,
    agentDashboardUrl: xtmOneUrl || undefined,
    promptSuggestions,
    pageContext,
    resizable: mode === 'sidebar',
    onWidthChange,
    onResizeStart,
    onResizeEnd,
    onTaskComplete: (_title: string, body: string) => MESSAGING$.notifySuccess(body),
  };

  return createPortal(
    <ChatPanel {...chatPanelProps} />,
    container,
  );
};

export default AskArianePanel;
