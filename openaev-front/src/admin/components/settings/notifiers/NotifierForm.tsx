import { Button, IconButton, Select, SelectContent, SelectItem, SelectLabel, SelectTrigger, SelectValue } from '@filigran/design-system';
import { AddOutlined, DeleteOutlined } from '@mui/icons-material';
import { Typography } from '@mui/material';
import { type FunctionComponent, type SyntheticEvent, useState } from 'react';

import TextFieldFds from '../../../../components/fields/TextFieldFds';
import { useFormatter } from '../../../../components/i18n';
import { type NotifierInput, type NotifierOutput } from '../../../../utils/api-types';

interface HeaderPair {
  key: string;
  value: string;
}

interface Props {
  onSubmit: (input: NotifierInput) => void;
  editing?: boolean;
  initialValues?: NotifierOutput;
}

// The UI notifier is built-in only (aligned with OpenCTI): users can only
// create email and webhook notifiers.
const NOTIFIER_TYPES = ['EMAIL', 'WEBHOOK'] as const;

// Mirrors NotificationTemplate.PLACEHOLDERS on the server
const TEMPLATE_PLACEHOLDERS = ['notification_name', 'notification_type', 'platform_url', 'user_email', 'user_name', 'content']
  .map(name => `\${${name}}`)
  .join(', ');

/** Creation / edition form for notifiers, with type-specific configuration fields. */
const NotifierForm: FunctionComponent<Props> = ({
  onSubmit,
  editing,
  initialValues,
}) => {
  const { t } = useFormatter();
  const placeholdersHelp = t('Available placeholders: {placeholders}', { placeholders: TEMPLATE_PLACEHOLDERS });

  const configuration = initialValues?.notifier_configuration ?? {};
  const initialHeaders: HeaderPair[] = Object.entries((configuration.headers as Record<string, string> | undefined) ?? {})
    .map(([key, value]) => ({
      key,
      value: String(value),
    }));

  const [name, setName] = useState(initialValues?.notifier_name ?? '');
  const [description, setDescription] = useState(initialValues?.notifier_description ?? '');
  const [type, setType] = useState<'EMAIL' | 'WEBHOOK'>(
    initialValues?.notifier_type === 'WEBHOOK' ? 'WEBHOOK' : 'EMAIL',
  );
  const [subject, setSubject] = useState(String(configuration.subject ?? ''));
  const [template, setTemplate] = useState(String(configuration.template ?? ''));
  const [url, setUrl] = useState(String(configuration.url ?? ''));
  const [verb, setVerb] = useState(String(configuration.verb ?? 'POST'));
  const [headers, setHeaders] = useState<HeaderPair[]>(initialHeaders);
  const [submitted, setSubmitted] = useState(false);

  const nameError = submitted && !name.trim() ? t('Should not be empty') : undefined;
  const urlError = submitted && type === 'WEBHOOK' && !/^https?:\/\//.test(url.trim())
    ? t('A valid http(s) URL is required')
    : undefined;

  const handleSubmit = (e: SyntheticEvent) => {
    e.preventDefault();
    e.stopPropagation();
    setSubmitted(true);
    if (!name.trim() || (type === 'WEBHOOK' && !/^https?:\/\//.test(url.trim()))) {
      return;
    }
    const config: Record<string, unknown> = {};
    if (type === 'EMAIL') {
      if (subject.trim()) config.subject = subject.trim();
      if (template.trim()) config.template = template.trim();
    }
    if (type === 'WEBHOOK') {
      config.url = url.trim();
      config.verb = verb;
      if (template.trim()) config.template = template.trim();
      const headersMap = Object.fromEntries(headers
        .filter(header => header.key.trim())
        .map(header => [header.key.trim(), header.value]));
      if (Object.keys(headersMap).length > 0) config.headers = headersMap;
    }
    onSubmit({
      notifier_name: name.trim(),
      notifier_description: description.trim() || undefined,
      notifier_type: type,
      notifier_configuration: config,
    });
  };

  return (
    <form id="notifierForm" onSubmit={handleSubmit}>
      <TextFieldFds
        label={t('Name')}
        value={name}
        onChange={e => setName(e.target.value)}
        error={!!nameError}
        helperText={nameError}
      />
      <TextFieldFds
        label={t('Description')}
        value={description}
        onChange={e => setDescription(e.target.value)}
        style={{ marginTop: 20 }}
      />
      <div style={{ marginTop: 20 }}>
        <Select
          value={type}
          onValueChange={next => setType(next as typeof type)}
          disabled={editing}
        >
          <SelectLabel>{t('Type')}</SelectLabel>
          <SelectTrigger className="w-full">
            <SelectValue placeholder={t('Type')} />
          </SelectTrigger>
          <SelectContent>
            {NOTIFIER_TYPES.map((option) => {
              const labels: Record<string, string> = {
                EMAIL: 'Email',
                WEBHOOK: 'Webhook',
              };
              return (
                <SelectItem key={option} value={option}>
                  {t(labels[option])}
                </SelectItem>
              );
            })}
          </SelectContent>
        </Select>
      </div>
      {type === 'EMAIL' && (
        <>
          <TextFieldFds
            label={t('Subject template')}
            value={subject}
            onChange={e => setSubject(e.target.value)}
            style={{ marginTop: 20 }}
            // eslint-disable-next-line no-template-curly-in-string
            placeholder="[OpenAEV] ${notification_name}"
            helperText={placeholdersHelp}
          />
          <TextFieldFds
            multiline
            minRows={6}
            label={t('Body template (empty = default template)')}
            value={template}
            onChange={e => setTemplate(e.target.value)}
            style={{ marginTop: 20 }}
            helperText={placeholdersHelp}
          />
        </>
      )}
      {type === 'WEBHOOK' && (
        <>
          <TextFieldFds
            label={t('URL')}
            value={url}
            onChange={e => setUrl(e.target.value)}
            style={{ marginTop: 20 }}
            error={!!urlError}
            helperText={urlError}
          />
          <div style={{ marginTop: 20 }}>
            <Select
              value={verb}
              onValueChange={next => setVerb(next)}
            >
              <SelectLabel>{t('Verb')}</SelectLabel>
              <SelectTrigger className="w-full">
                <SelectValue placeholder={t('Verb')} />
              </SelectTrigger>
              <SelectContent>
                {['POST', 'PUT', 'GET', 'DELETE'].map(option => (
                  <SelectItem key={option} value={option}>{option}</SelectItem>
                ))}
              </SelectContent>
            </Select>
          </div>
          <Typography variant="h5" style={{ marginTop: 20 }}>{t('Headers')}</Typography>
          {headers.map((header, index) => (
            <div
              key={index}
              style={{
                display: 'flex',
                gap: 10,
                alignItems: 'end',
              }}
            >
              <TextFieldFds
                fullWidth={false}
                label={t('Key')}
                value={header.key}
                onChange={e => setHeaders(headers.map((existing, i) => (i === index
                  ? {
                      ...existing,
                      key: e.target.value,
                    }
                  : existing)))}
                style={{ flex: 1 }}
              />
              <TextFieldFds
                fullWidth={false}
                label={t('Value')}
                value={header.value}
                onChange={e => setHeaders(headers.map((existing, i) => (i === index
                  ? {
                      ...existing,
                      value: e.target.value,
                    }
                  : existing)))}
                style={{ flex: 2 }}
              />
              <IconButton
                icon={<DeleteOutlined fontSize="small" />}
                aria-label={t('Delete')}
                onClick={() => setHeaders(headers.filter((_, i) => i !== index))}
                variant="destructive"
                priority="tertiary"
                size="sm"
              />
            </div>
          ))}
          <Button
            type="button"
            priority="tertiary"
            size="sm"
            startIcon={<AddOutlined fontSize="small" />}
            onClick={() => setHeaders([...headers, {
              key: '',
              value: '',
            }])}
            style={{ marginTop: 10 }}
          >
            {t('Add header')}
          </Button>
          <TextFieldFds
            multiline
            minRows={6}
            label={t('Body template (empty = default JSON payload)')}
            value={template}
            onChange={e => setTemplate(e.target.value)}
            style={{ marginTop: 20 }}
            helperText={placeholdersHelp}
          />
        </>
      )}
      <div style={{
        float: 'right',
        marginTop: 20,
      }}
      >
        <Button type="submit">
          {editing ? t('Update') : t('Create')}
        </Button>
      </div>
    </form>
  );
};

export default NotifierForm;
