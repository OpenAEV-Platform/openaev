import { Button, Checkbox, Chip, Spinner, Text } from '@filigran/design-system';
import { ExpandLess, ExpandMore } from '@mui/icons-material';
// fds:keep-mui the library has no Table yet (Figma DS Table 8582:34772 only); dressed to its spec by FDS_TABLE_SX
import { Alert, Box, Collapse, Skeleton, Table, TableBody, TableCell, TableHead, TableRow } from '@mui/material';
import { type FunctionComponent, type ReactNode, useEffect, useRef, useState } from 'react';

import { installCatalogPayload } from '../../../actions/catalog/payload-catalog-actions';
import { fetchThreatArsenalAction } from '../../../actions/threat_arsenals/threatArsenal-actions';
import { createNamedThreatArsenalDraft, discardThreatArsenalDraft, fetchThreatArsenalDrafts, renameThreatArsenalDraft } from '../../../actions/threat_arsenals/threatArsenal-draft-actions';
import {
  changeThreatArsenalVersion,
  fetchThreatArsenalHistory,
  fetchThreatArsenalUsages,
  fetchThreatArsenalVersions,
} from '../../../actions/threat_arsenals/threatArsenal-version-actions';
import { SkeletonRows } from '../../../components/common/content_versions/ContentVersionsTable';
import Drawer from '../../../components/common/Drawer';
import { FDS_GROUP_ROW_STYLE, FDS_TABLE_FRAME_STYLE, FDS_TABLE_SX } from '../../../components/common/fdsTableSpec';
import FdsPagination from '../../../components/common/pagination/FdsPagination';
import { useFormatter } from '../../../components/i18n';
import {
  type ContentHistoryOutput,
  type PayloadDraftOutput,
  type PayloadUsageOutput,
  type PayloadVersionChangeOutput,
  type PayloadVersionOutput,
  type ThreatArsenalActionFullOutput,
  type ThreatArsenalApprovalDecisionOutput,
} from '../../../utils/api-types';
import { MESSAGING$ } from '../../../utils/Environment';
import { useAbility } from '../../../utils/permissions/permissionsContext';
import { ACTIONS, SUBJECTS } from '../../../utils/permissions/types';
import { buildInitialValues } from './actionFormValues';
import ApprovalStatusChip from './approval/ApprovalStatusChip';
import RejectedVersionPanel from './approval/RejectedVersionPanel';
import VersionApprovalPanel from './approval/VersionApprovalPanel';
import DraftNameDialog from './drafts/DraftNameDialog';
import { publishedFromDrafts, suggestDraftName } from './drafts/draftSelection';
import PayloadDraftRows from './drafts/PayloadDraftRows';
import ThreatArsenalDraftEditor from './drafts/ThreatArsenalDraftEditor';
import { USAGE_TYPE_LABELS } from './payloadUsageLabels';
import PayloadVersionSelect from './PayloadVersionSelect';

const VERSIONS_PER_PAGE = 5;
const USAGES_PER_PAGE_OPTIONS = [10, 25, 50];

interface Props {
  actionId: string;
  onChanged?: () => void;
  /** Called after an approve / reject decision on a version (the drawer then offers to move the injects). */
  onDecided?: (decision: ThreatArsenalApprovalDecisionOutput) => void;
  /** Opened from a card's Migrate link: older versions still used are open, their usages ticked, the latest as target. */
  focusMigration?: boolean;
}

interface UsagesProps {
  source: PayloadVersionOutput;
  usages: PayloadUsageOutput[];
  targets: PayloadVersionOutput[];
  canMigrate: boolean;
  loading: boolean;
  installAction?: ReactNode;
  // Payload drafts: start a draft from this version (fix it, when it is rejected).
  draftAction?: ReactNode;
  // Payload drafts: the version a draft started from, when this version was published from it.
  fromVersion?: string;
  /** The newest approved version older than this one, which a pending version is compared with. */
  baseline?: PayloadVersionOutput;
  onDecided: (decision: ThreatArsenalApprovalDecisionOutput) => void;
  /** Open, with every usage ticked, ready to migrate (from a card's Migrate link). */
  focus?: boolean;
  /** Another version is focused: stay folded so the focused ones stand out. */
  folded?: boolean;
  scrollIntoView?: boolean;
  onMigrate: (source: PayloadVersionOutput, target: PayloadVersionOutput, usages: PayloadUsageOutput[]) => Promise<PayloadVersionChangeOutput | null>;
}

// The injects, atomic tests and chained steps on one version, moved together to another version (F30).
const VersionUsages: FunctionComponent<UsagesProps> = ({
  source,
  usages,
  targets,
  canMigrate,
  loading,
  installAction,
  draftAction,
  fromVersion,
  baseline,
  onDecided,
  focus = false,
  folded = false,
  scrollIntoView = false,
  onMigrate,
}) => {
  const { t } = useFormatter();
  const usageCount = source.payload_usage_count ?? 0;
  const pending = source.payload_approval_status === 'PENDING';
  // The latest version, and a version waiting for a decision, open on what to do with them.
  const [expanded, setExpanded] = useState(focus || (!folded && (!!source.payload_is_latest || pending)));
  const rowRef = useRef<HTMLDivElement>(null);
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [page, setPage] = useState(0);
  const [rowsPerPage, setRowsPerPage] = useState(USAGES_PER_PAGE_OPTIONS[0]);
  // The latest version is the usual target, so it is picked by default.
  const defaultTarget = (targets.find(v => v.payload_is_latest) ?? targets[0])?.payload_version ?? '';
  const [target, setTarget] = useState(defaultTarget);
  const [migrating, setMigrating] = useState(false);
  const [result, setResult] = useState<PayloadVersionChangeOutput | null>(null);
  const [names, setNames] = useState<Record<string, string>>({});
  useEffect(() => {
    setSelected(focus && canMigrate ? new Set(usages.map(usage => usage.usage_id)) : new Set());
    setPage(0);
  }, [usages]);
  useEffect(() => {
    if (scrollIntoView && usages.length > 0) rowRef.current?.scrollIntoView({
      block: 'start',
      behavior: 'smooth',
    });
  }, [scrollIntoView, usages.length]);
  useEffect(() => setTarget(defaultTarget), [defaultTarget]);

  // The header checkbox selects every usage of the version, on every page.
  const allSelected = usages.length > 0 && selected.size === usages.length;
  const pageUsages = usages.slice(page * rowsPerPage, (page + 1) * rowsPerPage);
  const toggle = (id: string) => setSelected((previous) => {
    const next = new Set(previous);
    if (next.has(id)) next.delete(id);
    else next.add(id);
    return next;
  });

  const migrate = () => {
    const targetVersion = targets.find(v => v.payload_version === target);
    if (!targetVersion) return;
    const chosen = usages.filter(usage => selected.has(usage.usage_id));
    // The moved usages leave this list: keep their names for the refusal messages.
    setNames(Object.fromEntries(chosen.map(usage => [usage.usage_id, usage.usage_name ?? usage.usage_id])));
    setMigrating(true);
    onMigrate(source, targetVersion, chosen)
      .then(setResult)
      .finally(() => setMigrating(false));
  };

  const sectionSx = {
    paddingInline: 2,
    paddingBlock: 1.5,
    borderBottom: '1px solid var(--border-elevation-subtle-soft)',
  };

  return (
    // One group of the versions table (its frame is the list): no box of its own.
    <Box ref={rowRef}>
      <Box
        role="button"
        tabIndex={0}
        aria-expanded={expanded}
        onClick={() => setExpanded(!expanded)}
        onKeyDown={(event) => {
          if (event.key === 'Enter' || event.key === ' ') {
            event.preventDefault();
            setExpanded(!expanded);
          }
        }}
        // The version is a Table group row of the DS: bold label, (count), its chips, then the chevron on the right.
        style={{
          ...FDS_GROUP_ROW_STYLE,
          cursor: 'pointer',
        }}
      >
        <Text variant="content-base-bold">{`v${source.payload_version ?? '-'}`}</Text>
        {fromVersion && (
          <Text variant="content-base" className="text-default-secondary">{t('from v{version}', { version: fromVersion })}</Text>
        )}
        {source.payload_installed && (
          <Text variant="content-base" className="text-default-secondary">
            {`(${t('{count} injects', { count: String(loading ? usageCount : usages.length) })})`}
          </Text>
        )}
        {!source.payload_installed && <Chip label={t('Not installed')} />}
        {source.payload_revoked && <Chip label={t('Revoked')} severity="critical" />}
        {source.payload_approval_status && source.payload_approval_status !== 'APPROVED' && <ApprovalStatusChip status={source.payload_approval_status} />}
        <Box sx={{ flex: 1 }} />
        {!source.payload_installed && <span onClick={event => event.stopPropagation()}>{installAction}</span>}
        {source.payload_installed && draftAction && <span onClick={event => event.stopPropagation()}>{draftAction}</span>}
        {/* On the right, as the MUI Accordion and the DS Accordion, and as the History rows. */}
        {expanded ? <ExpandLess fontSize="small" /> : <ExpandMore fontSize="small" />}
      </Box>
      <Collapse in={expanded} unmountOnExit>
        {source.payload_installed && pending && (
          <Box sx={sectionSx}>
            <VersionApprovalPanel version={source} baseline={baseline} onDecided={onDecided} />
          </Box>
        )}
        {source.payload_installed && source.payload_approval_status === 'REJECTED' && (
          <Box sx={sectionSx}>
            <RejectedVersionPanel version={source} baseline={baseline} />
          </Box>
        )}
        {source.payload_changelog && (
          <Box sx={sectionSx}>
            <Text variant="content-compact" className="text-default-secondary">{source.payload_changelog}</Text>
          </Box>
        )}
        {source.payload_revoked && (
          <Alert severity="warning" sx={{ borderRadius: 0 }}>{t('These injects are skipped at execution: migrate them to another version.')}</Alert>
        )}
        {result && (
          <Alert severity={(result.refused ?? []).length > 0 ? 'warning' : 'success'} sx={{ borderRadius: 0 }} onClose={() => setResult(null)}>
            {`${t('Moved')}: ${result.moved_ids?.length ?? 0}`}
            {(result.refused ?? []).map(refusal => (
              <div key={refusal.usage_id}>{`${t('Not moved')}: ${names[refusal.usage_id] ?? refusal.usage_id} (${refusal.reason})`}</div>
            ))}
          </Alert>
        )}
        {/* A version waiting for a decision cannot be used yet: saying nothing uses it adds nothing. */}
        {source.payload_installed && !pending && !loading && usages.length === 0 && (
          <Box sx={sectionSx}>
            <Text variant="content-compact" className="text-default-secondary">{t('No inject uses this version')}</Text>
          </Box>
        )}
        {source.payload_installed && ((loading && usageCount > 0) || usages.length > 0) && (
          <Table size="small" sx={FDS_TABLE_SX} aria-label={t('Injects on v{version}', { version: source.payload_version ?? '-' })}>
            <TableHead>
              <TableRow>
                {canMigrate && (
                  <TableCell padding="checkbox">
                    <Checkbox
                      aria-label={t('Select all')}
                      checked={allSelected}
                      onCheckedChange={() => setSelected(allSelected ? new Set() : new Set(usages.map(usage => usage.usage_id)))}
                    />
                  </TableCell>
                )}
                <TableCell>{t('Inject')}</TableCell>
                <TableCell>{t('Scenario')}</TableCell>
                <TableCell>{t('Type')}</TableCell>
              </TableRow>
            </TableHead>
            <TableBody>
              {loading && usages.length === 0 && (
                <SkeletonRows rows={Math.min(usageCount, rowsPerPage)} columns={canMigrate ? 4 : 3} />
              )}
              {pageUsages.map(usage => (
                <TableRow
                  key={usage.usage_id}
                  hover={canMigrate}
                  selected={selected.has(usage.usage_id)}
                  onClick={canMigrate ? () => toggle(usage.usage_id) : undefined}
                  sx={{ cursor: canMigrate ? 'pointer' : 'default' }}
                >
                  {canMigrate && (
                    <TableCell padding="checkbox" onClick={event => event.stopPropagation()}>
                      <Checkbox
                        aria-label={usage.usage_name ?? usage.usage_id}
                        checked={selected.has(usage.usage_id)}
                        onCheckedChange={() => toggle(usage.usage_id)}
                      />
                    </TableCell>
                  )}
                  <TableCell>{usage.usage_name ?? usage.usage_id}</TableCell>
                  <TableCell>{usage.usage_scenario_name ?? '-'}</TableCell>
                  <TableCell>{t(USAGE_TYPE_LABELS[usage.usage_type] ?? usage.usage_type)}</TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        )}
        {usages.length > USAGES_PER_PAGE_OPTIONS[0] && (
          <div style={{
            display: 'flex',
            justifyContent: 'flex-end',
            paddingTop: 8,
          }}
          >
            <FdsPagination
              count={usages.length}
              page={page}
              onPageChange={setPage}
              rowsPerPage={rowsPerPage}
              rowsPerPageOptions={USAGES_PER_PAGE_OPTIONS}
              onRowsPerPageChange={(next) => {
                setRowsPerPage(next);
                setPage(0);
              }}
            />
          </div>
        )}
        {canMigrate && usages.length > 0 && (
          <Box sx={{
            ...sectionSx,
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'flex-end',
            gap: 1,
          }}
          >
            {targets.length === 0
              ? <Text variant="content-compact" className="text-default-secondary">{t('No other version to migrate to')}</Text>
              : (
                  <>
                    <Text variant="content-compact" className="text-default-secondary" style={{ marginRight: 'auto' }}>
                      {t('{count} selected', { count: String(selected.size) })}
                    </Text>
                    <Text variant="content-compact">{t('Migrate to')}</Text>
                    <PayloadVersionSelect
                      value={target}
                      options={targets.map(v => ({
                        version: v.payload_version as string,
                        latest: v.payload_is_latest,
                        installed: v.payload_installed,
                      }))}
                      onChange={setTarget}
                    />
                    <Button disabled={selected.size === 0 || target === '' || migrating} onClick={migrate}>
                      {migrating ? <Spinner size="sm" /> : t('Migrate')}
                    </Button>
                  </>
                )}
          </Box>
        )}
      </Collapse>
    </Box>
  );
};

// F7: every version of the payload, installed or only in the catalogue, with the injects on each one.
const PayloadVersionsTab: FunctionComponent<Props> = ({ actionId, onChanged, onDecided, focusMigration = false }) => {
  const { t, tPick } = useFormatter();
  // Installing and moving usages both need to manage the arsenal, as the API requires.
  const canManage = useAbility().can(ACTIONS.MANAGE, SUBJECTS.THREAT_ARSENALS);
  const [versions, setVersions] = useState<PayloadVersionOutput[]>([]);
  // Usages per version action, fetched only for the versions of the page shown.
  const [usages, setUsages] = useState<Record<string, PayloadUsageOutput[]>>({});
  const [loadingUsages, setLoadingUsages] = useState<Set<string>>(new Set());
  const [loading, setLoading] = useState(true);
  const [page, setPage] = useState(1);
  const [installing, setInstalling] = useState<string | null>(null);
  // Payload drafts: null when the action cannot have drafts (catalogue or customized content).
  const [drafts, setDrafts] = useState<PayloadDraftOutput[] | null>(null);
  const [editing, setEditing] = useState<string | null>(null);
  const [duplicating, setDuplicating] = useState<string | null>(null);
  // Payload drafts: version published from a draft -> the version the draft started from.
  const [draftSources, setDraftSources] = useState<Record<string, string>>({});

  const listed = versions.filter(v => !!v.payload_version);
  // From a card's Migrate link: the older installed versions something still runs.
  const isFocused = (v: PayloadVersionOutput) => focusMigration && !v.payload_is_latest && !!v.payload_installed && (v.payload_usage_count ?? 0) > 0;
  const firstFocused = listed.find(isFocused);
  const pageCount = Math.max(1, Math.ceil(listed.length / VERSIONS_PER_PAGE));
  const pageVersions = listed.slice((page - 1) * VERSIONS_PER_PAGE, page * VERSIONS_PER_PAGE);

  const fetchUsages = (wanted: PayloadVersionOutput[]) => {
    const ids = wanted
      .filter(v => v.payload_installed && v.payload_action_id && (v.payload_usage_count ?? 0) > 0)
      .map(v => v.payload_action_id as string);
    if (ids.length === 0) return Promise.resolve();
    setLoadingUsages(previous => new Set([...previous, ...ids]));
    return Promise.all(ids.map(id => fetchThreatArsenalUsages(id)
      .then(response => setUsages(previous => ({
        ...previous,
        [id]: response.data as PayloadUsageOutput[],
      })))
      .finally(() => setLoadingUsages((previous) => {
        const next = new Set(previous);
        next.delete(id);
        return next;
      })))).then(() => undefined);
  };

  const load = () => fetchThreatArsenalVersions(actionId)
    .then((response) => {
      const loaded = response.data as PayloadVersionOutput[];
      setUsages({});
      setVersions(loaded);
      return loaded;
    })
    .finally(() => setLoading(false));
  const loadDrafts = () => fetchThreatArsenalDrafts(actionId)
    .then((response: { data: PayloadDraftOutput[] }) => setDrafts(response.data))
    .catch(() => setDrafts(null));
  const loadDraftSources = () => fetchThreatArsenalHistory(actionId)
    .then((response: { data: ContentHistoryOutput[] }) => setDraftSources(publishedFromDrafts(response.data)))
    .catch(() => setDraftSources({}));
  useEffect(() => {
    setLoading(true);
    setPage(1);
    load();
    loadDraftSources();
    if (canManage) loadDrafts();
  }, [actionId]);

  // Naming a draft: the version a new one starts from, or the draft being renamed.
  const [naming, setNaming] = useState<{
    version?: PayloadVersionOutput;
    draft?: PayloadDraftOutput;
  } | null>(null);
  // A draft starts with the content of the version, under the name given; a rejected version is
  // fixed in it.
  const duplicateToDraft = async (version: PayloadVersionOutput, name: string) => {
    if (!version.payload_action_id) return;
    setDuplicating(version.payload_action_id);
    try {
      const full = (await fetchThreatArsenalAction(version.payload_action_id)).data as ThreatArsenalActionFullOutput;
      const values = {
        ...buildInitialValues(full, tPick(full.action_labels)),
        payload_id: full.action_payload_id,
      };
      const created = (await createNamedThreatArsenalDraft(version.payload_action_id, {
        draft_content: values as unknown as Record<string, unknown>,
        draft_name: name,
      })).data as PayloadDraftOutput;
      setNaming(null);
      await loadDrafts();
      setEditing(`draft:${created.draft_id}`);
    } finally {
      setDuplicating(null);
    }
  };
  const fixedInDraft = (version: PayloadVersionOutput) => (drafts ?? [])
    .some(draft => draft.draft_rework && draft.draft_source_action_id === version.payload_action_id);
  const draftButton = (version: PayloadVersionOutput) => drafts !== null && !fixedInDraft(version) && (
    <Button size="sm" priority="tertiary" disabled={duplicating !== null} onClick={() => setNaming({ version })}>
      {duplicating === version.payload_action_id
        ? <Spinner size="sm" />
        : t(version.payload_approval_status === 'REJECTED' ? 'Fix in a draft' : 'Duplicate to draft')}
    </Button>
  );

  useEffect(() => {
    if (firstFocused) setPage(Math.floor(listed.indexOf(firstFocused) / VERSIONS_PER_PAGE) + 1);
  }, [firstFocused?.payload_id]);

  // Every reload resets the usages, so the page shown fetches them again.
  useEffect(() => {
    fetchUsages(pageVersions.filter(v => v.payload_action_id && !usages[v.payload_action_id]));
  }, [versions, page]);

  const reload = () => load().then(() => onChanged?.());

  const install = (version: PayloadVersionOutput) => {
    if (version.payload_external_id && version.payload_version) {
      setInstalling(version.payload_version);
      installCatalogPayload(version.payload_external_id, version.payload_version)
        .then(reload)
        .finally(() => setInstalling(null));
    }
  };

  // A target that is not installed yet is installed first, then the usages move to it.
  const migrate = async (source: PayloadVersionOutput, target: PayloadVersionOutput, chosen: PayloadUsageOutput[]) => {
    let targetId = target.payload_id;
    if (!target.payload_installed && target.payload_external_id && target.payload_version) {
      await installCatalogPayload(target.payload_external_id, target.payload_version);
      const refreshed = (await fetchThreatArsenalVersions(actionId)).data as PayloadVersionOutput[];
      targetId = refreshed.find(v => v.payload_version === target.payload_version)?.payload_id;
    }
    if (!targetId || !source.payload_action_id) return null;
    const response = await changeThreatArsenalVersion(source.payload_action_id, {
      target_payload_id: targetId,
      inject_ids: chosen.filter(usage => usage.usage_type !== 'step').map(usage => usage.usage_id),
      step_ids: chosen.filter(usage => usage.usage_type === 'step').map(usage => usage.usage_id),
    });
    await reload();
    return response.data as PayloadVersionChangeOutput;
  };

  const installButton = (version: PayloadVersionOutput) => !version.payload_revoked && (
    <Button size="sm" priority="secondary" disabled={!canManage || installing !== null} onClick={() => install(version)}>
      {installing === version.payload_version ? <Spinner size="sm" /> : t('Install')}
    </Button>
  );

  return (
    <div style={{
      display: 'flex',
      flexDirection: 'column',
      gap: 16,
    }}
    >
      {loading && versions.length === 0 && [0, 1].map(key => <Skeleton key={key} variant="rounded" height={96} />)}
      <PayloadDraftRows
        drafts={drafts ?? []}
        canEdit={canManage}
        onEdit={draft => setEditing(`draft:${draft.draft_id}`)}
        onRename={draft => setNaming({ draft })}
        onDiscard={draft => discardThreatArsenalDraft(actionId, draft.draft_id).then(() => {
          MESSAGING$.notifySuccess(t('Draft discarded'));
          return loadDrafts();
        })}
      />
      <DraftNameDialog
        open={naming !== null}
        title={t(naming?.draft ? 'Rename draft' : 'Name the draft')}
        initialName={naming?.draft?.draft_name ?? suggestDraftName(drafts ?? [], naming?.version?.payload_version)}
        drafts={drafts ?? []}
        exceptDraftId={naming?.draft?.draft_id}
        submitLabel={t(naming?.draft ? 'Rename' : 'Create draft')}
        onClose={() => setNaming(null)}
        onSubmit={async (name) => {
          if (naming?.draft) {
            await renameThreatArsenalDraft(actionId, naming.draft.draft_id, { draft_name: name });
            setNaming(null);
            await loadDrafts();
          } else if (naming?.version) {
            await duplicateToDraft(naming.version, name);
          }
        }}
      />
      {/* One DS table: each version a group row, its injects the rows under it. */}
      {pageVersions.length > 0 && (
        <div style={FDS_TABLE_FRAME_STYLE}>
          {pageVersions.map(source => (
            <VersionUsages
              key={source.payload_version}
              source={source}
              usages={source.payload_action_id ? usages[source.payload_action_id] ?? [] : []}
              // Payload approval: injects move only to an approved version (a catalogue version not
              // installed yet is approved when installed, its source being trusted).
              targets={versions.filter(v => v.payload_version && v.payload_version !== source.payload_version && !v.payload_revoked
                && (v.payload_installed ? v.payload_approval_status === 'APPROVED' : true))}
              canMigrate={canManage}
              loading={!!source.payload_action_id && (loadingUsages.has(source.payload_action_id) || (!usages[source.payload_action_id] && (source.payload_usage_count ?? 0) > 0))}
              installAction={installButton(source)}
              draftAction={draftButton(source)}
              fromVersion={source.payload_version ? draftSources[source.payload_version] : undefined}
              focus={isFocused(source)}
              folded={!!firstFocused && !isFocused(source)}
              scrollIntoView={source === firstFocused}
              baseline={listed.slice(listed.indexOf(source) + 1).find(v => v.payload_installed && v.payload_approval_status === 'APPROVED')}
              onDecided={(decision) => {
                reload();
                onDecided?.(decision);
              }}
              onMigrate={migrate}
            />
          ))}
        </div>
      )}
      {pageCount > 1 && (
        <div style={{
          display: 'flex',
          justifyContent: 'flex-end',
          paddingTop: 12,
        }}
        >
          <FdsPagination
            count={listed.length}
            rowsPerPage={VERSIONS_PER_PAGE}
            page={page - 1}
            onPageChange={next => setPage(next + 1)}
          />
        </div>
      )}
      <Drawer open={editing !== null} handleClose={() => setEditing(null)} title={t('Edit draft')}>
        {editing !== null
          ? (
              <ThreatArsenalDraftEditor
                actionId={actionId}
                initialSelection={editing}
                onClose={() => {
                  setEditing(null);
                  loadDrafts();
                }}
                onPublished={() => {
                  setEditing(null);
                  loadDrafts();
                  loadDraftSources();
                  reload();
                }}
              />
            )
          : <></>}
      </Drawer>
    </div>
  );
};

export default PayloadVersionsTab;
