import { Box, List, ListItem, ListItemIcon, ListItemText } from '@mui/material';
import { LockPattern } from 'mdi-material-ui';
import { useState } from 'react';
import { useSearchParams } from 'react-router';
import { makeStyles } from 'tss-react/mui';

import { searchAttackPatterns } from '../../../../actions/AttackPattern';
import Breadcrumbs from '../../../../components/Breadcrumbs';
import EllipsisTooltip from '../../../../components/common/EllipsisTooltip';
import ExportButton from '../../../../components/common/ExportButton';
import { buildExternalIdSearch } from '../../../../components/common/queryable/filter/FilterUtils';
import ListSearchError from '../../../../components/common/queryable/ListSearchError';
import { initSorting } from '../../../../components/common/queryable/Page';
import PaginationComponentV2 from '../../../../components/common/queryable/pagination/PaginationComponentV2';
import { buildSearchPagination } from '../../../../components/common/queryable/QueryableUtils';
import SortHeadersComponentV2 from '../../../../components/common/queryable/sort/SortHeadersComponentV2';
import useBodyItemsStyles from '../../../../components/common/queryable/style/style';
import useListSearch from '../../../../components/common/queryable/useListSearch';
import { useQueryableWithLocalStorage } from '../../../../components/common/queryable/useQueryableWithLocalStorage';
import Empty from '../../../../components/Empty';
import { useFormatter } from '../../../../components/i18n';
import PaginatedListLoader from '../../../../components/PaginatedListLoader';
import { OpenCtiRowMark } from '../../../../components/xtm/XtmPivot';
import { useHelper } from '../../../../store';
import { Can } from '../../../../utils/permissions/permissionsContext';
import { ACTIONS, SUBJECTS } from '../../../../utils/permissions/types';
import TaxonomiesMenu from '../TaxonomiesMenu';
import AttackPatternPopover from './AttackPatternPopover';
import CreateAttackPattern from './CreateAttackPattern';

const useStyles = makeStyles()(() => ({
  itemHead: {
    textTransform: 'uppercase',
    cursor: 'pointer',
  },
  item: { height: 50 },
}));

const inlineStyles = {
  kill_chain_phase: {
    flex: '4 1 0',
    minWidth: 0,
    cursor: 'default',
  },
  attack_pattern_external_id: { flex: '0 0 clamp(110px, 15%, 190px)' },
  attack_pattern_name: {
    flex: '5 1 0',
    minWidth: 0,
  },
  // Wide enough for a full date and time: 215px in the longest language (Korean), 185px in the others.
  attack_pattern_created_at: { flex: '0 0 clamp(185px, 18%, 215px)' },
  attack_pattern_updated_at: { flex: '0 0 clamp(185px, 18%, 215px)' },
};

const availableFilterNames = ['attack_pattern_external_id'];
const defaultSearch = buildSearchPagination({ sorts: initSorting('attack_pattern_external_id') });

const AttackPatterns = () => {
  // Standard hooks
  const { classes } = useStyles();
  const bodyItemsStyles = useBodyItemsStyles();
  const { t, nsdt } = useFormatter();
  const { killChainPhasesMap } = useHelper(helper => ({ killChainPhasesMap: helper.getKillChainPhasesMap() }));

  // Headers
  const headers = [
    {
      field: 'kill_chain_phase',
      label: 'Kill chain phase',
      isSortable: false,
    },
    {
      field: 'attack_pattern_external_id',
      label: 'External ID',
      isSortable: true,
    },
    {
      field: 'attack_pattern_name',
      label: 'Name',
      isSortable: true,
    },
    {
      field: 'attack_pattern_created_at',
      label: 'Created',
      isSortable: true,
    },
    {
      field: 'attack_pattern_updated_at',
      label: 'Updated',
      isSortable: true,
    },
  ];

  const [attackPatterns, setAttackPatterns] = useState([]);
  const [searchParams] = useSearchParams();
  const { queryableHelpers, searchPaginationInput } = useQueryableWithLocalStorage(
    'attack-patterns',
    defaultSearch,
    buildExternalIdSearch(searchParams, 'attack_pattern_external_id', defaultSearch),
  );

  const { loading, failed, retry, paginationProps } = useListSearch(searchAttackPatterns);

  const killChainPhaseLabel = (attackPattern) => {
    const phaseId = attackPattern.attack_pattern_kill_chain_phases.at(0);
    return phaseId
      ? `[${killChainPhasesMap[phaseId]?.phase_kill_chain_name}] ${killChainPhasesMap[phaseId]?.phase_name}`
      : '-';
  };

  // Export
  const exportProps = {
    exportType: 'attack_patterns',
    exportKeys: [
      'attack_pattern_external_id',
      'attack_pattern_name',
      'attack_pattern_created_at',
      'attack_pattern_updated_at',
    ],
    exportData: attackPatterns,
    exportFileName: `${t('AttackPatterns')}.csv`,
  };

  return (
    <div style={{ display: 'flex' }}>
      <div style={{
        flexGrow: 1,
        minWidth: 0,
      }}
      >
        <Breadcrumbs
          variant="list"
          elements={[{ label: t('Settings') }, { label: t('Taxonomies') }, {
            label: t('Attack patterns'),
            current: true,
          }]}
        />
        <PaginationComponentV2
          {...paginationProps}
          searchPaginationInput={searchPaginationInput}
          setContent={setAttackPatterns}
          entityPrefix="attack_pattern"
          availableFilterNames={availableFilterNames}
          queryableHelpers={queryableHelpers}
          topBarButtons={(
            <Box
              sx={{
                display: 'flex',
                gap: 1,
                alignItems: 'center',
              }}
            >
              <ExportButton
                totalElements={queryableHelpers.paginationHelpers.getTotalElements()}
                exportProps={exportProps}
              />
              <Can I={ACTIONS.MANAGE} a={SUBJECTS.TENANT_SETTINGS}>
                <CreateAttackPattern
                  onCreate={(result) => {
                    setAttackPatterns([result, ...attackPatterns]);
                    queryableHelpers.paginationHelpers.incrementTotalElements(1);
                  }}
                />
              </Can>
            </Box>
          )}
        />
        <List>
          <ListItem
            classes={{ root: classes.itemHead }}
            divider={false}
            style={{ paddingTop: 0 }}
            secondaryAction={<>&nbsp;</>}
          >
            <ListItemIcon>
              <span
                style={{
                  padding: '0 8px 0 8px',
                  fontWeight: 700,
                  fontSize: 12,
                }}
              >
              &nbsp;
              </span>
            </ListItemIcon>
            <ListItemText
              primary={(
                <SortHeadersComponentV2
                  headers={headers}
                  inlineStylesHeaders={inlineStyles}
                  sortHelpers={queryableHelpers.sortHelpers}
                />
              )}
            />
          </ListItem>
          {loading && <PaginatedListLoader Icon={LockPattern} headers={headers} headerStyles={inlineStyles} />}
          {!loading && !failed && attackPatterns.map(attackPattern => (
            <ListItem
              key={attackPattern.attack_pattern_id}
              classes={{ root: classes.item }}
              divider={true}
              secondaryAction={(
                <AttackPatternPopover
                  killChainPhasesMap={killChainPhasesMap}
                  attackPattern={attackPattern}
                  onUpdate={result => setAttackPatterns(attackPatterns.map(a => (a.attack_pattern_id !== result.attack_pattern_id ? a : result)))}
                  onDelete={(result) => {
                    setAttackPatterns(attackPatterns.filter(a => (a.attack_pattern_id !== result)));
                    queryableHelpers.paginationHelpers.incrementTotalElements(-1);
                  }}
                />
              )}
            >
              <ListItemIcon>
                <LockPattern color="primary" />
              </ListItemIcon>
              <ListItemText
                primary={(
                  <div style={bodyItemsStyles.bodyItems}>
                    <div style={{
                      ...bodyItemsStyles.bodyItem,
                      ...inlineStyles.kill_chain_phase,
                    }}
                    >
                      <EllipsisTooltip>{killChainPhaseLabel(attackPattern)}</EllipsisTooltip>
                    </div>
                    <div style={{
                      ...bodyItemsStyles.bodyItem,
                      ...inlineStyles.attack_pattern_external_id,
                    }}
                    >
                      <span style={{
                        display: 'flex',
                        alignItems: 'center',
                        gap: 6,
                      }}
                      >
                        <EllipsisTooltip style={{
                          width: 'auto',
                          minWidth: 0,
                        }}
                        >
                          {attackPattern.attack_pattern_external_id}
                        </EllipsisTooltip>
                        <OpenCtiRowMark kind="attack-patterns" objectKey={attackPattern.attack_pattern_external_id} />
                      </span>
                    </div>
                    <div style={{
                      ...bodyItemsStyles.bodyItem,
                      ...inlineStyles.attack_pattern_name,
                    }}
                    >
                      <EllipsisTooltip>{attackPattern.attack_pattern_name}</EllipsisTooltip>
                    </div>
                    <div style={{
                      ...bodyItemsStyles.bodyItem,
                      ...inlineStyles.attack_pattern_created_at,
                    }}
                    >
                      <EllipsisTooltip>{nsdt(attackPattern.attack_pattern_created_at)}</EllipsisTooltip>
                    </div>
                    <div style={{
                      ...bodyItemsStyles.bodyItem,
                      ...inlineStyles.attack_pattern_updated_at,
                    }}
                    >
                      <EllipsisTooltip>{nsdt(attackPattern.attack_pattern_updated_at)}</EllipsisTooltip>
                    </div>
                  </div>
                )}
              />
            </ListItem>
          ))}
        </List>
        {!loading && !failed && attackPatterns.length === 0 && <Empty message={t('No results found')} />}
        {!loading && failed && <ListSearchError title={t('The attack patterns could not be loaded.')} onRetry={retry} />}
      </div>
      <TaxonomiesMenu />
    </div>
  );
};

export default AttackPatterns;
