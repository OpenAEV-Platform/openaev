import { Box, List, ListItem, ListItemIcon, ListItemSecondaryAction, ListItemText } from '@mui/material';
import { LockPattern } from 'mdi-material-ui';
import { useState } from 'react';
import { useSearchParams } from 'react-router';
import { makeStyles } from 'tss-react/mui';

import { searchAttackPatterns } from '../../../../actions/AttackPattern';
import Breadcrumbs from '../../../../components/Breadcrumbs';
import ExportButton from '../../../../components/common/ExportButton';
import { buildExternalIdSearch } from '../../../../components/common/queryable/filter/FilterUtils';
import { initSorting } from '../../../../components/common/queryable/Page';
import PaginationComponentV2 from '../../../../components/common/queryable/pagination/PaginationComponentV2';
import { buildSearchPagination } from '../../../../components/common/queryable/QueryableUtils';
import SortHeadersComponentV2 from '../../../../components/common/queryable/sort/SortHeadersComponentV2';
import useBodyItemsStyles from '../../../../components/common/queryable/style/style';
import { useQueryableWithLocalStorage } from '../../../../components/common/queryable/useQueryableWithLocalStorage';
import { useFormatter } from '../../../../components/i18n';
import { OpenCtiRowMark } from '../../../../components/xtm/XtmPivot';
import { useHelper } from '../../../../store';
import { Can } from '../../../../utils/permissions/permissionsContext';
import { ACTIONS, SUBJECTS } from '../../../../utils/permissions/types';
import TaxonomiesMenu from '../TaxonomiesMenu';
import AttackPatternPopover from './AttackPatternPopover';
import CreateAttackPattern from './CreateAttackPattern';

const useStyles = makeStyles()(() => ({
  itemHead: {
    paddingLeft: 10,
    textTransform: 'uppercase',
    cursor: 'pointer',
  },
  item: {
    paddingLeft: 10,
    height: 50,
  },
}));

const inlineStyles = {
  kill_chain_phase: {
    width: '20%',
    cursor: 'default',
  },
  attack_pattern_external_id: { width: '15%' },
  attack_pattern_name: { width: '35%' },
  attack_pattern_created_at: { width: '12%' },
  attack_pattern_updated_at: { width: '12%' },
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
          fetch={searchAttackPatterns}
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
            <ListItemSecondaryAction> &nbsp; </ListItemSecondaryAction>
          </ListItem>
          {attackPatterns.map(attackPattern => (
            <ListItem
              key={attackPattern.attack_pattern_id}
              classes={{ root: classes.item }}
              divider={true}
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
                      {
                        attackPattern.attack_pattern_kill_chain_phases.at(0)
                          ? `[${killChainPhasesMap[attackPattern.attack_pattern_kill_chain_phases.at(0)]?.phase_kill_chain_name}] ${killChainPhasesMap[attackPattern.attack_pattern_kill_chain_phases.at(0)]?.phase_name}`
                          : '-'
                      }
                    </div>
                    <div style={{
                      ...bodyItemsStyles.bodyItem,
                      ...inlineStyles.attack_pattern_external_id,
                    }}
                    >
                      <span style={{
                        display: 'inline-flex',
                        alignItems: 'center',
                        gap: 6,
                      }}
                      >
                        {attackPattern.attack_pattern_external_id}
                        <OpenCtiRowMark kind="attack-patterns" objectKey={attackPattern.attack_pattern_external_id} />
                      </span>
                    </div>
                    <div style={{
                      ...bodyItemsStyles.bodyItem,
                      ...inlineStyles.attack_pattern_name,
                    }}
                    >
                      {attackPattern.attack_pattern_name}
                    </div>
                    <div style={{
                      ...bodyItemsStyles.bodyItem,
                      ...inlineStyles.attack_pattern_created_at,
                    }}
                    >
                      {' '}
                      {nsdt(attackPattern.attack_pattern_created_at)}
                    </div>
                    <div style={{
                      ...bodyItemsStyles.bodyItem,
                      ...inlineStyles.attack_pattern_updated_at,
                    }}
                    >
                      {nsdt(attackPattern.attack_pattern_updated_at)}
                    </div>
                  </div>
                )}
              />
              <ListItemSecondaryAction>
                <AttackPatternPopover
                  killChainPhasesMap={killChainPhasesMap}
                  attackPattern={attackPattern}
                  onUpdate={result => setAttackPatterns(attackPatterns.map(a => (a.attack_pattern_id !== result.attack_pattern_id ? a : result)))}
                  onDelete={(result) => {
                    setAttackPatterns(attackPatterns.filter(a => (a.attack_pattern_id !== result)));
                    queryableHelpers.paginationHelpers.incrementTotalElements(-1);
                  }}
                />
              </ListItemSecondaryAction>
            </ListItem>
          ))}
        </List>
      </div>
      <TaxonomiesMenu />
    </div>
  );
};

export default AttackPatterns;
