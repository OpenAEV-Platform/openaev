import { type FunctionComponent, type ReactNode, useEffect, useState } from 'react';
import { IntlProvider, useIntl } from 'react-intl';

import { DEFAULT_LANG } from '../../../../constants/Lang';
import { type LanguageCode, loadLocaleMessages } from '../../../../utils/locales';

interface Props {
  language?: string;
  children: ReactNode;
}

/**
 * Renders the report in the language chosen on the report, whatever the language of the platform
 * or of the user who opens it. Without a chosen language the report follows the surrounding one.
 */
const ReportingRenderLanguage: FunctionComponent<Props> = ({ language, children }) => {
  const parent = useIntl();
  const [messages, setMessages] = useState<Record<string, string> | null>(null);

  useEffect(() => {
    if (!language) return undefined;
    let cancelled = false;
    loadLocaleMessages(language as LanguageCode).then((loaded) => {
      if (!cancelled) setMessages(loaded);
    });
    return () => {
      cancelled = true;
    };
  }, [language]);

  if (!language) return <>{children}</>;
  // Wait for the catalog: the capture must not print labels in the wrong language.
  if (!messages) return null;
  return (
    <IntlProvider
      locale={language}
      defaultLocale={DEFAULT_LANG}
      key={language}
      messages={messages}
      onError={parent.onError}
    >
      {children}
    </IntlProvider>
  );
};

export default ReportingRenderLanguage;
