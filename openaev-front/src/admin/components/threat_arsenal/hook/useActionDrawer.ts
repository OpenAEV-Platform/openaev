import { useEffect, useReducer, useState } from 'react';

import { installCatalogPayload } from '../../../../actions/catalog/payload-catalog-actions';
import { useFormatter } from '../../../../components/i18n';
import { type PayloadVersionOutput, type ThreatArsenalAction } from '../../../../utils/api-types';
import { MESSAGING$ } from '../../../../utils/Environment';
import { useIsFeatureEnabled } from '../../../../utils/utils';
import useCatalogPayloadVersions from '../catalog/useCatalogPayloadVersions';
import useCustomization from '../customization/useCustomization';
import { olderUsageCount } from '../versions/usages/usageCounts';
import useUsageCounts from '../versions/usages/useUsageCounts';
import useUsagesByVersion from '../versions/usages/useUsagesByVersion';
import useAfterNewVersion from '../versions/useAfterNewVersion';
import usePayloadVersions from '../versions/usePayloadVersions';
import useShownVersion from '../versions/useShownVersion';
import { notInstalledVersions } from '../versions/versionRows';
import useActionDetails from './useActionDetails';
import { type OpenedTab } from './useOpenedAction';

const increment = (key: number) => key + 1;

/**
 * What the drawer of an action shows: its versions and the one picked, the details of the shown one, the
 * catalogue versions not installed, the usages left on older versions and the customization of a copy.
 */
const useActionDrawer = (
  open: boolean,
  action: ThreatArsenalAction | null,
  initialTab: OpenedTab | undefined,
  onUpdate?: (action: ThreatArsenalAction, replacedId?: string) => void,
  onShowSaved?: (action: ThreatArsenalAction) => void,
) => {
  const { t, tPick } = useFormatter();
  const [tab, setTab] = useState<string>(initialTab ? 'versions' : 'overview');
  useEffect(() => setTab(initialTab ? 'versions' : 'overview'), [open, action, initialTab]);

  const showVersions = useIsFeatureEnabled('CATALOG') && !!action?.action_payload;
  const [versionsKey, reloadVersions] = useReducer(increment, 0);
  const versions = usePayloadVersions(action?.injector_contract_id ?? '', open && showVersions, versionsKey);
  // A move changes the usages of two versions: they are all loaded again.
  const [usagesKey, reloadUsages] = useReducer(increment, 0);
  const counts = useUsageCounts(open && showVersions ? action?.injector_contract_id : undefined, usagesKey);
  // The usages of a version load when it is opened, and are kept while the drawer is.
  const openedFor = open ? action?.injector_contract_id : undefined;
  const [openedVersions, setOpenedVersions] = useState({
    openedFor,
    ids: new Set<string>(),
  });
  if (openedVersions.openedFor !== openedFor) setOpenedVersions({
    openedFor,
    ids: new Set(),
  });
  const openVersion = ({ payload_id }: PayloadVersionOutput) => setOpenedVersions(previous => (previous.ids.has(payload_id)
    ? previous
    : {
        ...previous,
        ids: new Set(previous.ids).add(payload_id),
      }));
  const usages = useUsagesByVersion(versions?.filter(version => openedVersions.ids.has(version.payload_id)) ?? [], usagesKey);
  const customization = useCustomization(open ? action : null);
  const { shownId, show, installed, shownAction, notInstalledVersion } = useShownVersion(action, versions);

  // Always fetch the full details: both payload-based contracts (execution, arguments, cleanup) and
  // injector-based ones (e.g. AI Red Team) carry predefined expectations we surface in the drawer.
  const opened = useActionDetails(open ? action?.injector_contract_id : undefined);
  const otherVersion = shownAction !== action;
  const other = useActionDetails(otherVersion ? shownAction?.injector_contract_id : undefined);
  const { details, loading } = otherVersion ? other : opened;

  const externalId = opened.details?.action_external_id;
  const catalogue = useCatalogPayloadVersions(showVersions && action?.action_payload_managed ? externalId : undefined);
  const notInstalled = versions ? notInstalledVersions(catalogue, versions) : [];
  const shownCatalogueVersion = catalogue.find(item => item.catalog_payload_version === notInstalledVersion);

  const latest = versions?.find(version => version.payload_is_latest);
  const toMove = versions && counts && latest ? olderUsageCount(versions, counts, latest.payload_action_id) : 0;

  const [installing, setInstalling] = useState<string | null>(null);
  const install = (version: string) => {
    if (!externalId || !action) return;
    setInstalling(version);
    installCatalogPayload(externalId, version)
      .then(({ installed_id }) => {
        MESSAGING$.notifySuccess(t('{name} v{version} installed', {
          name: tPick(action.action_labels),
          version,
        }));
        reloadVersions();
        show(installed_id);
      })
      .catch(() => undefined)
      .finally(() => setInstalling(null));
  };

  const afterSave = useAfterNewVersion(action?.injector_contract_id ?? '', onUpdate, onShowSaved);

  return {
    tab,
    setTab,
    showVersions,
    versions,
    counts,
    usages,
    openVersion,
    reloadUsages,
    customization,
    shownId,
    show,
    installed,
    shownAction,
    otherVersion,
    details,
    loading,
    notInstalled,
    notInstalledVersion,
    shownCatalogueVersion,
    toMove,
    installing,
    install,
    afterSave,
  };
};

export default useActionDrawer;
