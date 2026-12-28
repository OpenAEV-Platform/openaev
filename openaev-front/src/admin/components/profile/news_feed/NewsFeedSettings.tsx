import { Paper, Switch, Text } from '@filigran/design-system';
// fds:keep-mui Divider has no library equivalent yet
import { Divider } from '@mui/material';
import { useTheme } from '@mui/material/styles';
import { Fragment, useId } from 'react';

import { useFormatter } from '../../../../components/i18n';
import SimpleError from '../../../../components/SimpleError';
import type { NewsFeedSettingsOutput } from '../../../../utils/api-types';
import { NEWS_FEED_PRODUCT_RELEASE_TYPE } from './newsFeedUtils';
import { NEWS_FEED_TYPES, type NewsFeedType } from './useNewsFeedSettings';

interface Props {
  settings: NewsFeedSettingsOutput | null;
  failed: boolean;
  saving: boolean;
  onChange: (subscribedTypes: NewsFeedType[]) => void;
}

interface SettingRowProps {
  label: string;
  checked: boolean;
  disabled: boolean;
  /** The switch of a group: its label is emphasised, the ones of the types are secondary. */
  primary?: boolean;
  onCheckedChange: (checked: boolean) => void;
}

/** A label on the left, its switch on the right. The label is the switch's accessible name and toggles it. */
const SettingRow = ({ label, checked, disabled, primary = false, onCheckedChange }: SettingRowProps) => {
  const id = useId();
  const theme = useTheme();

  return (
    <div style={{
      display: 'flex',
      alignItems: 'center',
      justifyContent: 'space-between',
      gap: theme.spacing(2),
    }}
    >
      <Text
        as="label"
        htmlFor={id}
        variant={primary ? 'content-base-bold' : 'content-compact-medium'}
        className={primary ? undefined : 'text-default-secondary'}
      >
        {label}
      </Text>
      <Switch id={id} checked={checked} disabled={disabled} onCheckedChange={onCheckedChange} />
    </div>
  );
};

interface SettingsGroup {
  label: string;
  types: NewsFeedType[];
  /** The types of the group that have their own switch under the one of the group. */
  typeSwitches: {
    type: NewsFeedType;
    label: string;
  }[];
}

/** Subscriptions of the user: one switch per group of news feed types XTM Hub provisions, and one per type of a group. */
const NewsFeedSettings = ({ settings, failed, saving, onChange }: Props) => {
  const theme = useTheme();
  const { t } = useFormatter();

  if (failed) {
    return <SimpleError />;
  }
  if (!settings) {
    return null;
  }

  const subscribedTypes = settings.news_feed_settings_subscribed_types;
  // Until XTM Hub told which types it provisions (no collector run since the upgrade), every known type is listed but the
  // product releases, which XTM Hub does not provision before this version.
  const listedTypes = settings.news_feed_settings_available_types.length > 0
    ? settings.news_feed_settings_available_types
    : NEWS_FEED_TYPES.filter(type => type !== NEWS_FEED_PRODUCT_RELEASE_TYPE);
  // Changing the preferences is only possible when XTM Hub delivers the items.
  const disabled = saving || !settings.news_feed_settings_hub_registered;

  const allGroups: SettingsGroup[] = [
    {
      label: t('Enable XTM Hub News Feed notifications'),
      types: ['RESOURCE_SCENARIO'],
      typeSwitches: [
        {
          type: 'RESOURCE_SCENARIO',
          label: t('Scenario'),
        },
      ],
    },
    {
      label: t('Enable Last releases notifications'),
      types: ['PRODUCT_RELEASE', 'GITHUB_RELEASE'],
      typeSwitches: [
        {
          type: 'PRODUCT_RELEASE',
          label: t('Product release'),
        },
        {
          type: 'GITHUB_RELEASE',
          label: t('GitHub release'),
        },
      ],
    },
    {
      label: t('Enable Blogposts notifications'),
      types: ['BLOG_POST'],
      typeSwitches: [],
    },
  ];
  const groups = allGroups.filter(group => group.types.some(type => listedTypes.includes(type)));

  const setSubscribed = (types: NewsFeedType[], checked: boolean) => {
    const others = subscribedTypes.filter(type => !types.includes(type));
    onChange(checked ? [...others, ...types] : others);
  };

  return (
    <section style={{
      display: 'flex',
      flexDirection: 'column',
      gap: theme.spacing(2),
      width: '50%',
    }}
    >
      <Text variant="content-compact" as="h2" className="text-default-secondary" style={{ margin: 0 }}>{t('XTM Hub News feed settings')}</Text>
      <Paper padding={16}>
        <div style={{
          display: 'flex',
          flexDirection: 'column',
          gap: theme.spacing(2),
        }}
        >
          {groups.map((group, index) => {
            const typeSwitches = group.typeSwitches.filter(({ type }) => listedTypes.includes(type));
            return (
              <Fragment key={group.label}>
                {index > 0 && <Divider />}
                <SettingRow
                  primary
                  label={group.label}
                  // On when a listed type is: a subscription to a type that is not listed shows nowhere.
                  checked={group.types.some(type => listedTypes.includes(type) && subscribedTypes.includes(type))}
                  disabled={disabled}
                  onCheckedChange={checked => setSubscribed(group.types, checked)}
                />
                {typeSwitches.length > 0 && (
                  <div style={{
                    display: 'flex',
                    flexDirection: 'column',
                    gap: theme.spacing(2),
                    padding: theme.spacing(0, 2),
                  }}
                  >
                    {typeSwitches.map(({ type, label }) => (
                      <SettingRow
                        key={type}
                        label={label}
                        checked={subscribedTypes.includes(type)}
                        disabled={disabled}
                        onCheckedChange={checked => setSubscribed([type], checked)}
                      />
                    ))}
                  </div>
                )}
              </Fragment>
            );
          })}
        </div>
      </Paper>
    </section>
  );
};

export default NewsFeedSettings;
