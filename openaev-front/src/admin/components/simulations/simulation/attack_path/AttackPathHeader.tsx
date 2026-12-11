import { Button, ButtonGroup, ButtonGroupItem, Combobox, ComboboxContent, ComboboxControls, ComboboxField, ComboboxInput, ComboboxLabel, ComboboxTrigger, IconButton, Tooltip, TooltipContent, TooltipTrigger } from '@filigran/design-system';
import {
  AccountTreeOutlined,
  ArrowBackOutlined,
  FilterAltOffOutlined,
  FullscreenExitOutlined,
  FullscreenOutlined,
  HelpOutlineOutlined,
  ImageOutlined,
  LocalFireDepartment,
  MoreHorizOutlined,
  SearchOutlined,
  TableRowsOutlined,
} from '@mui/icons-material';
import { Box, ButtonBase, CircularProgress, ListItemButton, Paper, Popover, Typography } from '@mui/material';
import { alpha, useTheme } from '@mui/material/styles';
import { type FunctionComponent, type MouseEvent, type ReactNode, useState } from 'react';

import { useFormatter } from '../../../../../components/i18n';
import type { AttackPathSimSummaryRow } from '../../../../../utils/api-types';
import ExploreInGraphButton from '../../../graph/ExploreInGraphButton';
import { attackPathChokepointColor } from './attack-path-colors';
import AttackPathResultsExportButton from './AttackPathResultsExportButton';
import { type AttackPathFreshness } from './useAttackPathLiveGraph';

// Shared height of every interactive control in the band (beacon pill, hero stats, autocompletes,
// buttons, toggles) so they all sit on one centerline: 36px is the small-ToggleButton height, the
// tallest natural "small" control, and everything else is normalized to it.
const CONTROL_HEIGHT = 36;

// One summary stat of the header (curated or data-driven from the finding types present).
export interface FindingCard {
  key: string;
  label: string;
  icon: ReactNode;
  count: number;
  hint?: string;
  /** True for a data-driven finding-type card: only the first few show inline, the rest collapse. */
  extra?: boolean;
}

// Curated stats stay inline, data-driven finding-type stats collapse behind a single "+N" one. Every
// stat shares the band's width equally, so each extra one narrows all the others: an open-ended list
// of types crowds the band (and, before the wrap fix below, clipped every caption to a single letter
// — "13 C", "10 A"). The curated set is the fixed vocabulary of the view and always keeps its place,
// which also makes the band's size bounded regardless of what a run discovers.
//
// A lone discovered type is the exception: hiding one type behind a "+1" stat costs the same slot and
// only adds a click, so it stays inline.
const shouldCollapseExtras = (extraCount: number) => extraCount > 1;

// One entry of the graph search box: an endpoint, an injector, or a finding category. Selecting one
// adapts the graph (focus an endpoint path, highlight an injector, or open a finding-type panel).
export interface SearchOption {
  kind: 'endpoint' | 'injector' | 'finding';
  label: string;
  sub?: string;
  nodeId?: string;
  ref?: string;
  card?: FindingCard;
}

interface HeroStatButtonProps {
  label: string;
  /** A raw count, or a pre-formatted string when the stat is an overflow ("+6"). */
  value: number | string;
  icon: ReactNode;
  accent: string;
  active: boolean;
  onClick: (event: MouseEvent<HTMLElement>) => void;
  labelAdornment?: ReactNode;
  hint?: string;
  hasPopup?: boolean;
}

// A clickable HeroStat (EntityDetailCommon's tinted icon box + Geologica number + uppercase
// caption), with a pressed state for the currently focused category.
const HeroStatButton: FunctionComponent<HeroStatButtonProps> = ({
  label,
  value,
  icon,
  accent,
  active,
  onClick,
  labelAdornment,
  hint,
  hasPopup = false,
}) => {
  const theme = useTheme();
  const button = (
    <ButtonBase
      onClick={onClick}
      aria-pressed={active}
      aria-haspopup={hasPopup ? 'dialog' : undefined}
      sx={{
        'display': 'flex',
        'alignItems': 'center',
        'justifyContent': 'flex-start',
        'gap': 0.75,
        // The container is a single-row grid of equal columns: fill the cell rather than sizing on
        // content, so every stat gets the same slot and shrinks in step as more stats appear.
        'width': '100%',
        'minWidth': 0,
        'height': CONTROL_HEIGHT,
        'padding': theme.spacing(0, 0.75),
        'borderRadius': 1,
        'border': `1px solid ${active ? accent : 'transparent'}`,
        'backgroundColor': active ? alpha(accent, 0.08) : 'transparent',
        'transition': 'background-color 120ms, border-color 120ms',
        '&:hover': { backgroundColor: alpha(accent, 0.06) },
        '&.Mui-focusVisible': {
          borderColor: accent,
          boxShadow: `0 0 0 2px ${alpha(accent, 0.25)}`,
        },
      }}
    >
      <Box sx={{
        'display': 'flex',
        'alignItems': 'center',
        'justifyContent': 'center',
        'width': 26,
        'height': 26,
        'borderRadius': 1,
        'flexShrink': 0,
        'color': accent,
        'background': alpha(accent, 0.1),
        'boxShadow': `inset 0 0 12px ${alpha(accent, 0.13)}`,
        '& svg': { fontSize: 15 },
      }}
      >
        {icon}
      </Box>
      <Box sx={{
        minWidth: 0,
        textAlign: 'left',
      }}
      >
        <Typography sx={{
          fontFamily: '"Geologica", sans-serif',
          fontSize: 16,
          fontWeight: 500,
          lineHeight: 1.05,
          color: 'text.primary',
        }}
        >
          {value}
        </Typography>
        <Typography
          component="div"
          sx={{
            display: 'flex',
            alignItems: 'center',
            gap: 0.5,
            minWidth: 0,
            fontSize: 9.5,
            fontWeight: 600,
            letterSpacing: '0.07em',
            textTransform: 'uppercase',
            color: 'text.secondary',
            whiteSpace: 'nowrap',
            // Equal-width slots can be narrower than a long caption on a small screen: clip it rather
            // than letting it bleed past the card edge.
            overflow: 'hidden',
          }}
        >
          <span style={{
            minWidth: 0,
            overflow: 'hidden',
            textOverflow: 'ellipsis',
          }}
          >
            {label}
          </span>
          {labelAdornment}
        </Typography>
      </Box>
    </ButtonBase>
  );
  return hint
    ? (
        <Tooltip>
          <TooltipTrigger asChild>{button}</TooltipTrigger>
          <TooltipContent>{hint}</TooltipContent>
        </Tooltip>
      )
    : button;
};

interface Props {
  // Simulation picker (scenario context only).
  showPicker: boolean;
  pickerOptions: AttackPathSimSummaryRow[];
  selectedRow: AttackPathSimSummaryRow | null;
  labelFor: (simId?: string) => string;
  onSimulationChange: (simulationId: string) => void;
  // Focus escapes.
  hasCardFocus: boolean;
  onClearFocus: () => void;
  hasPathFocus: boolean;
  onClearPathFocus: () => void;
  // Freshness beacon (live / reconnecting / finished).
  freshness: AttackPathFreshness;
  freshnessLabel: string;
  freshnessTitle: string;
  // Summary stats.
  cards: FindingCard[];
  activeCard: string | null;
  onCardClick: (card: FindingCard) => void;
  /** 0 hides the chokepoint stat (also hidden in the focused finding-path view). */
  chokepointCount: number;
  chokepointOpen: boolean;
  onChokepointClick: () => void;
  // Graph / table toggle.
  view: 'graph' | 'table';
  onViewChange: (view: 'graph' | 'table') => void;
  // Fullscreen toggle.
  fullscreen: boolean;
  onToggleFullscreen: () => void;
  // PNG export of the whole graph (graph view only; omitted when there is nothing to export).
  onExportPng?: () => void;
  exportingPng?: boolean;
  // The run shown: its attack-path steps open in the exploration graph (#9447), and its results
  // export as CSV once it has executions.
  graphSimulationId?: string;
  hasExecutions: boolean;
  // Search (endpoint / injector / finding type).
  searchOptions: SearchOption[];
  searchInput: string;
  onSearchInputChange: (value: string) => void;
  onSearchSelect: (option: SearchOption | null) => void;
  searchGroupLabel: (kind: SearchOption['kind']) => string;
}

// The single header band over the attack-path canvas: live beacon and clickable summary stats on
// the left, search and the view/fullscreen segmented controls on the right, with the simulation
// picker and focus escapes when relevant. One Paper — no loose second toolbar row.
const AttackPathHeader: FunctionComponent<Props> = ({
  showPicker,
  pickerOptions,
  selectedRow,
  labelFor,
  onSimulationChange,
  hasCardFocus,
  onClearFocus,
  hasPathFocus,
  onClearPathFocus,
  freshness,
  freshnessLabel,
  freshnessTitle,
  cards,
  activeCard,
  onCardClick,
  chokepointCount,
  chokepointOpen,
  onChokepointClick,
  view,
  onViewChange,
  fullscreen,
  onToggleFullscreen,
  onExportPng,
  exportingPng,
  graphSimulationId,
  hasExecutions,
  searchOptions,
  searchInput,
  onSearchInputChange,
  onSearchSelect,
  searchGroupLabel,
}) => {
  const theme = useTheme();
  const { t } = useFormatter();
  const chokepointColor = attackPathChokepointColor(theme);
  // Only two rendered states: live (green) and reconnecting (amber) — the pill is not shown at all
  // once the run is finished.
  const beaconColor = freshness === 'reconnecting' ? theme.palette.warning.main : theme.palette.success.main;
  // Anchor of the collapsed finding-types popover (null = closed).
  const [moreAnchor, setMoreAnchor] = useState<HTMLElement | null>(null);
  const moreOpen = !!moreAnchor;

  // Split the stats: the curated ones stay inline, the discovered finding types collapse behind a
  // single "+N" stat opening a popover (they arrive sorted by count, so the popover reads worst-first).
  // Collapsed types stay reachable from the graph search box too.
  const shown = cards.filter(c => c.count > 0);
  const inlineCards = shown.filter(c => !c.extra);
  const extraCards = shown.filter(c => c.extra);
  const collapse = shouldCollapseExtras(extraCards.length);
  const visibleExtras = collapse ? [] : extraCards;
  const collapsedExtras = collapse ? extraCards : [];
  const collapsedActive = collapsedExtras.some(c => c.key === activeCard);

  return (
    // Stays on MUI: the live state paints a success-tinted linear gradient over
    // the strip, and the library Paper paints no gradient
    // (fds-migration/LIBRARY-FEEDBACK.md 29). The gradient is conditional but
    // the implementation cannot be: one surface, one component.
    <Paper
      variant="outlined"
      sx={{
        display: 'flex',
        alignItems: 'flex-end',
        flexWrap: 'wrap',
        columnGap: 1.5,
        rowGap: 0.75,
        padding: theme.spacing(0.75, 1.5),
        borderRadius: 1,
        background: freshness === 'live'
          ? `linear-gradient(135deg, ${alpha(theme.palette.success.main, 0.05)}, transparent 55%)`
          : undefined,
      }}
    >
      {showPicker && (
        // The panel is allowed to outgrow this width by the library itself
        // (min-w = trigger width, max-w-82), so the old slotProps override that
        // widened the MUI paper is no longer needed.
        <div style={{ width: 200 }}>
          <Combobox
            options={pickerOptions}
            value={selectedRow}
            onValueChange={(v) => {
              const next = v as typeof pickerOptions[number] | null;
              if (next?.simulationId) {
                onSimulationChange(next.simulationId);
              }
            }}
            isOptionEqualToValue={(o, v) => o.simulationId === v.simulationId}
            getOptionLabel={o => labelFor(o.simulationId)}
            renderOption={o => (
              <>
                <span>{labelFor(o.simulationId)}</span>
                <Typography
                  component="span"
                  variant="caption"
                  sx={{
                    color: 'text.secondary',
                    marginLeft: 'auto',
                  }}
                >
                  {`${o.endpointCount ?? 0} ${t('endpoints')} · ${o.executionCount ?? 0} ${t('exec.')}`}
                </Typography>
              </>
            )}
          >
            <ComboboxLabel>{t('Simulation')}</ComboboxLabel>
            <ComboboxField>
              <ComboboxInput />
              <ComboboxControls>
                <ComboboxTrigger />
              </ComboboxControls>
            </ComboboxField>
            <ComboboxContent />
          </Combobox>
        </div>
      )}

      {/* Focus escapes read as actions (buttons with a directional icon), not deletable chips. */}
      {hasPathFocus && (
        <Button type="button" priority="secondary" startIcon={<ArrowBackOutlined fontSize="small" />} onClick={onClearPathFocus} style={{ flexShrink: 0 }}>
          {t('Back to full graph')}
        </Button>
      )}
      {hasCardFocus && (
        <Button type="button" priority="secondary" startIcon={<FilterAltOffOutlined fontSize="small" />} onClick={onClearFocus} style={{ flexShrink: 0 }}>
          {t('Clear focus')}
        </Button>
      )}

      {/* Live beacon (ExecutionHero's status pill). Only for transient states (live / reconnecting):
          once the run is over, the page hero already says "Finished" — repeating it here would be a
          duplicate. */}
      {freshness !== 'finished' && (
        <Tooltip>
          <TooltipTrigger asChild>
            <Box
              role="status"
              sx={{
                display: 'flex',
                alignItems: 'center',
                gap: 1,
                height: CONTROL_HEIGHT,
                padding: theme.spacing(0, 1.5),
                borderRadius: 1,
                border: `1px solid ${alpha(beaconColor, 0.3)}`,
                backgroundColor: alpha(beaconColor, 0.08),
                flexShrink: 0,
              }}
            >
              <Box sx={{
                width: 8,
                height: 8,
                borderRadius: '50%',
                backgroundColor: beaconColor,
                ...(freshness === 'live'
                  ? {
                      'animation': 'attack-path-beacon 2s ease-out infinite',
                      '@keyframes attack-path-beacon': {
                        '0%': { boxShadow: `0 0 0 0 ${alpha(beaconColor, 0.5)}` },
                        '100%': { boxShadow: `0 0 0 7px ${alpha(beaconColor, 0)}` },
                      },
                      '@media (prefers-reduced-motion: reduce)': { animation: 'none' },
                    }
                  : {}),
              }}
              />
              <Typography sx={{
                fontFamily: '"Geologica", sans-serif',
                fontWeight: 600,
                fontSize: 11,
                letterSpacing: '0.12em',
                textTransform: 'uppercase',
                color: beaconColor,
                whiteSpace: 'nowrap',
              }}
              >
                {freshnessLabel}
              </Typography>
            </Box>
          </TooltipTrigger>
          {freshnessTitle && <TooltipContent>{freshnessTitle}</TooltipContent>}
        </Tooltip>
      )}

      {/* Clickable summary stats, hairline-separated (HeroStats language). */}
      <Box sx={{
        // ONE non-wrapping row of equal columns (`gridAutoFlow: column` + equal `gridAutoColumns`),
        // never a 4-per-row grid that spilled a 5th stat onto a second line. The stat set is bounded
        // at 8 (6 curated + the overflow or a lone type + chokepoints); as it grows each column
        // shrinks and its caption ellipsizes (every stat carries a tooltip, so a clipped caption
        // never loses meaning) — the band stays exactly one line whatever a run discovers.
        'display': 'grid',
        'gridAutoFlow': 'column',
        'gridAutoColumns': 'minmax(76px, 1fr)',
        'alignItems': 'center',
        'flex': 1,
        'minWidth': 'min-content',
        'columnGap': 0.75,
        // Hairline separators between stats: a short, vertically centered rule rather than a
        // full-height border. Suppressed after the last stat, where it would hang in the gutter.
        '& > *:not(:last-child)': {
          'position': 'relative',
          'paddingRight': 0.75,
          '&::after': {
            content: '""',
            position: 'absolute',
            right: 0,
            top: '50%',
            transform: 'translateY(-50%)',
            width: '1px',
            height: 16,
            backgroundColor: alpha(theme.palette.text.primary, 0.08),
          },
        },
      }}
      >
        {[...inlineCards, ...visibleExtras].map(c => (
          <HeroStatButton
            key={c.key}
            label={c.label}
            value={c.count}
            icon={c.icon}
            accent={theme.palette.primary.main}
            active={activeCard === c.key}
            onClick={() => onCardClick(c)}
            hint={c.hint ?? c.label}
          />
        ))}
        {/* The finding types that did not fit: one stat opening a popover, so the band stays legible
            however many types a simulation produces. */}
        {collapsedExtras.length > 0 && (
          <HeroStatButton
            // Counts TYPES, not findings: the number is what the popover lists, and "+N" reads as
            // "in addition to the stats shown" — the same wording as the graph's own chip.
            label={t('Other types')}
            value={`+${collapsedExtras.length}`}
            icon={<MoreHorizOutlined fontSize="small" />}
            accent={theme.palette.primary.main}
            active={collapsedActive || moreOpen}
            onClick={e => setMoreAnchor(e.currentTarget)}
            hasPopup
            hint={t('Other finding types discovered in this simulation. Click to list them.')}
          />
        )}
        {/* Top chokepoints: the most-exposed endpoints. Violet accent (off the verdict scale) and a
            ranked, clickable explainer dialog owned by the container. */}
        {chokepointCount > 0 && (
          <HeroStatButton
            label={t('Top chokepoints')}
            value={chokepointCount}
            icon={<LocalFireDepartment fontSize="small" />}
            accent={chokepointColor}
            active={chokepointOpen}
            onClick={onChokepointClick}
            hasPopup
            hint={t('Top chokepoints')}
            labelAdornment={(
              <Tooltip>
                <TooltipTrigger asChild>
                  <HelpOutlineOutlined sx={{
                    fontSize: 13,
                    color: 'text.disabled',
                    flexShrink: 0,
                  }}
                  />
                </TooltipTrigger>
                <TooltipContent>{t('Chokepoints rank endpoints by findings weighted by criticality (score = findings × criticality weight), so the top one is the most findings on the most critical endpoint. Click to see how it is computed.')}</TooltipContent>
              </Tooltip>
            )}
          />
        )}
      </Box>

      {/* Collapsed finding types: same click behaviour as an inline stat (focus the graph on that
          type and open its panel), just listed instead of squeezed into the band. */}
      <Popover
        open={moreOpen}
        anchorEl={moreAnchor}
        onClose={() => setMoreAnchor(null)}
        anchorOrigin={{
          vertical: 'bottom',
          horizontal: 'left',
        }}
        slotProps={{
          paper: {
            sx: {
              marginTop: 0.5,
              minWidth: 240,
              maxHeight: 320,
            },
          },
        }}
      >
        <Typography sx={{
          padding: theme.spacing(1, 1.5, 0.5),
          fontSize: 9.5,
          fontWeight: 600,
          letterSpacing: '0.07em',
          textTransform: 'uppercase',
          color: 'text.secondary',
        }}
        >
          {t('Other types')}
        </Typography>
        {collapsedExtras.map(c => (
          <ListItemButton
            key={c.key}
            selected={activeCard === c.key}
            onClick={() => {
              onCardClick(c);
              setMoreAnchor(null);
            }}
            sx={{
              display: 'flex',
              alignItems: 'center',
              gap: 1,
              paddingBlock: 0.5,
            }}
          >
            <Box sx={{
              'display': 'flex',
              'color': 'text.secondary',
              '& svg': { fontSize: 16 },
            }}
            >
              {c.icon}
            </Box>
            <Typography variant="body2" noWrap sx={{ flex: 1 }}>{c.label}</Typography>
            <Typography
              variant="body2"
              sx={{
                fontFamily: '"Geologica", sans-serif',
                fontVariantNumeric: 'tabular-nums',
                color: 'text.secondary',
              }}
            >
              {c.count}
            </Typography>
          </ListItemButton>
        ))}
      </Popover>

      <div style={{ width: 240 }}>
        <Combobox<SearchOption>
          labelPosition="none"
          options={searchOptions}
          value={null}
          inputValue={searchInput}
          onInputChange={(v, meta) => {
            if (meta.cause === 'type') {
              onSearchInputChange(v);
            }
          }}
          onValueChange={(v) => {
            onSearchSelect(v as SearchOption | null);
            onSearchInputChange('');
          }}
          keepInputOnBlur={false}
          groupBy={o => searchGroupLabel(o.kind)}
          getOptionLabel={o => o.label}
          isOptionEqualToValue={(o, v) => o.nodeId === v.nodeId && o.label === v.label}
          filterOptions={(opts, inputValue) => {
            const q = inputValue.trim().toLowerCase();
            if (!q) {
              return opts;
            }
            return opts.filter(o => o.label.toLowerCase().includes(q) || (o.sub ?? '').toLowerCase().includes(q));
          }}
          renderOption={o => (
            <div style={{ minWidth: 0 }}>
              <div style={{
                overflow: 'hidden',
                textOverflow: 'ellipsis',
                whiteSpace: 'nowrap',
              }}
              >
                {o.label}
              </div>
              {o.sub
                ? (
                    <div
                      className="content-caption text-default-secondary"
                      style={{
                        overflow: 'hidden',
                        textOverflow: 'ellipsis',
                        whiteSpace: 'nowrap',
                      }}
                    >
                      {o.sub}
                    </div>
                  )
                : null}
            </div>
          )}
          clearable={false}
        >
          <ComboboxField startIcon={<SearchOutlined fontSize="small" />}>
            <ComboboxInput
              placeholder={t('Search endpoint, injector, finding…')}
              aria-label={t('Search endpoint, injector, finding…')}
            />
            <ComboboxControls>
              <ComboboxTrigger />
            </ComboboxControls>
          </ComboboxField>
          <ComboboxContent emptyMessage={t('No results found')} />
        </Combobox>
      </div>
      <ButtonGroup
        size="md"
        usecase="isolated"
        value={view}
        onValueChange={v => onViewChange(v as 'graph' | 'table')}
        aria-label={t('View')}
      >
        <Tooltip>
          <TooltipTrigger asChild>
            <ButtonGroupItem value="graph" aria-label={t('Graph')} icon={<AccountTreeOutlined fontSize="small" />} />
          </TooltipTrigger>
          <TooltipContent>{t('Graph')}</TooltipContent>
        </Tooltip>
        <Tooltip>
          <TooltipTrigger asChild>
            <ButtonGroupItem value="table" aria-label={t('Table')} icon={<TableRowsOutlined fontSize="small" />} />
          </TooltipTrigger>
          <TooltipContent>{t('Table')}</TooltipContent>
        </Tooltip>
      </ButtonGroup>
      {/* The run's attack-path steps (ATTACK_STEP edges) in the exploration graph, where they
          pivot to the identities, groups and findings of each asset on the chain (#9447). */}
      {graphSimulationId && <ExploreInGraphButton type="SIMULATION" entityId={graphSimulationId} />}
      {/* Action, not a state — the library's secondary outline is the band's own,
          so it no longer has to be hand-rolled. Only the graph can be rasterized:
          the table has its own CSV export. */}
      {view === 'graph' && onExportPng && (
        <Tooltip>
          <TooltipTrigger asChild>
            <span>
              <IconButton
                priority="secondary"
                size="md"
                aria-label={t('Export as PNG')}
                icon={exportingPng ? <CircularProgress size={16} /> : <ImageOutlined fontSize="small" />}
                onClick={onExportPng}
                disabled={exportingPng}
              />
            </span>
          </TooltipTrigger>
          <TooltipContent>{t('Export as PNG')}</TooltipContent>
        </Tooltip>
      )}
      {graphSimulationId && <AttackPathResultsExportButton simulationId={graphSimulationId} disabled={!hasExecutions} />}
      {/* An on/off control, not a segment of a group: the pressed state travels
          as `active`, and the name follows it the way the tooltip does. */}
      <Tooltip>
        <TooltipTrigger asChild>
          <span style={{ display: 'inline-flex' }}>
            <IconButton
              priority="secondary"
              size="md"
              active={fullscreen}
              aria-label={fullscreen ? t('Exit fullscreen') : t('Fullscreen')}
              icon={fullscreen ? <FullscreenExitOutlined fontSize="small" /> : <FullscreenOutlined fontSize="small" />}
              onClick={onToggleFullscreen}
            />
          </span>
        </TooltipTrigger>
        <TooltipContent>{fullscreen ? t('Exit fullscreen') : t('Fullscreen')}</TooltipContent>
      </Tooltip>
    </Paper>
  );
};

export default AttackPathHeader;
