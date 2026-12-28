import { BugReportOutlined } from '@mui/icons-material';
import { List, ListItem, ListItemButton, ListItemIcon, ListItemText } from '@mui/material';
import { type CSSProperties, useMemo, useState } from 'react';
import { useSearchParams } from 'react-router';
import { makeStyles } from 'tss-react/mui';

import { searchVulnerabilities } from '../../../../actions/vulnerability-actions';
import Breadcrumbs from '../../../../components/Breadcrumbs';
import Drawer from '../../../../components/common/Drawer';
import { buildExternalIdSearch } from '../../../../components/common/queryable/filter/FilterUtils';
import ListSearchError from '../../../../components/common/queryable/ListSearchError';
import { initSorting } from '../../../../components/common/queryable/Page';
import PaginationComponentV2 from '../../../../components/common/queryable/pagination/PaginationComponentV2';
import { buildSearchPagination } from '../../../../components/common/queryable/QueryableUtils';
import SortHeadersComponentV2 from '../../../../components/common/queryable/sort/SortHeadersComponentV2';
import useBodyItemsStyles from '../../../../components/common/queryable/style/style';
import useListSearch from '../../../../components/common/queryable/useListSearch';
import { useQueryableWithLocalStorage } from '../../../../components/common/queryable/useQueryableWithLocalStorage';
import { type Header } from '../../../../components/common/SortHeadersList';
import CVSSBadge from '../../../../components/CvssBadge';
import Empty from '../../../../components/Empty';
import { useFormatter } from '../../../../components/i18n';
import PaginatedListLoader from '../../../../components/PaginatedListLoader';
import XtmCounterpartsEmblem from '../../../../components/xtm/XtmCounterpartsEmblem';
import { OpenCrqRowMark } from '../../../../components/xtm/XtmOpenCrq';
import { OpenCtiRowMark } from '../../../../components/xtm/XtmPivot';
import { type VulnerabilitySimple } from '../../../../utils/api-types';
import { Can } from '../../../../utils/permissions/permissionsContext';
import { ACTIONS, SUBJECTS } from '../../../../utils/permissions/types';
import { SETTINGS_LABEL } from '../../nav/config/settings.config';
import TaxonomiesMenu from '../TaxonomiesMenu';
import CreateVulnerability from './CreateVulnerability';
import VulnerabilityDetail from './VulnerabilityDetail';
import VulnerabilityPopover from './VulnerabilityPopover';

const useStyles = makeStyles()({
  itemHead: { textTransform: 'uppercase' },
  item: { height: 50 },
});

const inlineStyles: Record<string, CSSProperties> = ({
  vulnerability_external_id: { width: '20%' },
  vulnerability_cvss_v31: { width: '20%' },
  vulnerability_published: { width: '60%' },
});

const Vulnerabilities = () => {
  const { fldt, t } = useFormatter();
  const { classes } = useStyles();
  const bodyItemsStyles = useBodyItemsStyles();
  const [selectedVulnerability, setSelectedVulnerability] = useState<VulnerabilitySimple | null>(null);
  // Filter
  const availableFilterNames = [
    'vulnerability_external_id',
    'vulnerability_vuln_status',
  ];
  const [vulnerabilities, setVulnerabilities] = useState<VulnerabilitySimple[]>([]);
  const [searchParams] = useSearchParams();
  const [search] = searchParams.getAll('search');
  const defaultSearch = buildSearchPagination({
    sorts: initSorting('vulnerability_created_at', 'DESC'),
    textSearch: search,
  });
  const { queryableHelpers, searchPaginationInput } = useQueryableWithLocalStorage(
    'vulnerability',
    defaultSearch,
    buildExternalIdSearch(searchParams, 'vulnerability_external_id', defaultSearch),
  );

  const { loading, failed, retry, paginationProps } = useListSearch<VulnerabilitySimple>(searchVulnerabilities);

  const headers: Header[] = useMemo(() => [
    {
      field: 'vulnerability_external_id',
      label: 'VULNERABILITY ID',
      isSortable: true,
      value: (vulnerability: VulnerabilitySimple) => (
        <span style={{
          display: 'inline-flex',
          alignItems: 'center',
          gap: 6,
        }}
        >
          {vulnerability.vulnerability_external_id}
          <OpenCtiRowMark kind="vulnerabilities" objectKey={vulnerability.vulnerability_external_id} />
          <OpenCrqRowMark kind="vulnerabilities" objectKey={vulnerability.vulnerability_external_id} />
        </span>
      ),
    },
    {
      field: 'vulnerability_cvss_v31',
      label: 'CVSS',
      isSortable: true,
      value: (vulnerability: VulnerabilitySimple) => (
        <CVSSBadge score={vulnerability.vulnerability_cvss_v31} variant="inList" />
      ),
    },
    {
      field: 'vulnerability_published',
      label: 'NVD Published Date',
      isSortable: true,
      value: (vulnerability: VulnerabilitySimple) => fldt(vulnerability.vulnerability_published),
    },
  ], []);

  return (
    <div style={{ display: 'flex' }}>
      <div style={{
        flexGrow: 1,
        minWidth: 0,
      }}
      >
        <Breadcrumbs
          variant="list"
          elements={[{ label: t(SETTINGS_LABEL) }, { label: t('Taxonomies') }, {
            label: t('Vulnerabilities'),
            current: true,
          }]}
        />
        <PaginationComponentV2
          {...paginationProps}
          searchPaginationInput={searchPaginationInput}
          setContent={setVulnerabilities}
          availableFilterNames={availableFilterNames}
          queryableHelpers={queryableHelpers}
          entityPrefix="vulnerability"
          topBarButtons={(
            <Can I={ACTIONS.MANAGE} a={SUBJECTS.TENANT_SETTINGS}>
              <CreateVulnerability
                onCreate={(result: VulnerabilitySimple) => {
                  setVulnerabilities([result, ...vulnerabilities]);
                  queryableHelpers.paginationHelpers.incrementTotalElements(1);
                }}
              />
            </Can>
          )}
        />
        <List>
          <ListItem
            classes={{ root: classes.itemHead }}
            style={{ paddingTop: 0 }}
            secondaryAction={<>&nbsp;</>}
          >
            <ListItemIcon />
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

          {loading && <PaginatedListLoader Icon={BugReportOutlined} headers={headers} headerStyles={inlineStyles} />}
          {!loading && !failed && vulnerabilities.map(vulnerability => (
            <ListItem
              key={vulnerability.vulnerability_id}
              divider
              disablePadding
              secondaryAction={(
                <VulnerabilityPopover
                  vulnerability={vulnerability}
                  onUpdate={(result: VulnerabilitySimple) => setVulnerabilities(vulnerabilities.map(a => (a.vulnerability_id !== result.vulnerability_id ? a : result)))}
                  onDelete={(result: string) => {
                    setVulnerabilities(vulnerabilities.filter(a => (a.vulnerability_id !== result)));
                    queryableHelpers.paginationHelpers.incrementTotalElements(-1);
                  }}
                />
              )}
            >
              <ListItemButton
                classes={{ root: classes.item }}
                onClick={() => setSelectedVulnerability(vulnerability)}
              >
                <ListItemIcon>
                  <BugReportOutlined color="primary" />
                </ListItemIcon>
                <ListItemText
                  primary={(
                    <div style={bodyItemsStyles.bodyItems}>
                      {headers.map(header => (
                        <div
                          key={header.field}
                          style={{
                            ...bodyItemsStyles.bodyItem,
                            ...inlineStyles[header.field],
                          }}
                        >
                          {header.value && header.value(vulnerability)}
                        </div>
                      ))}
                    </div>
                  )}
                />
              </ListItemButton>
            </ListItem>
          ))}
        </List>
        {!loading && !failed && vulnerabilities.length === 0 && <Empty message={t('No results found')} />}
        {!loading && failed && <ListSearchError title={t('The vulnerabilities could not be loaded.')} onRetry={retry} />}
        <Drawer
          open={!!selectedVulnerability}
          handleClose={() => setSelectedVulnerability(null)}
          title={selectedVulnerability?.vulnerability_external_id ?? ''}
          additionalTitle={selectedVulnerability?.vulnerability_cvss_v31 != null ? 'CVSS' : undefined}
          additionalChipLabel={selectedVulnerability?.vulnerability_cvss_v31?.toFixed(1)}
        >
          {selectedVulnerability && (
            <>
              {/* The single XTM One emblem; its surface lists OpenCTI then OpenCRQ. */}
              <div className="flex items-center gap-1">
                <XtmCounterpartsEmblem kind="vulnerabilities" objectKey={selectedVulnerability.vulnerability_external_id} />
              </div>
              <VulnerabilityDetail
                selectedVulnerability={selectedVulnerability}
              />
            </>
          )}
        </Drawer>
      </div>
      <TaxonomiesMenu />
    </div>
  );
};

export default Vulnerabilities;
