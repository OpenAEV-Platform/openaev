import { Chip } from '@filigran/design-system';
import { Box, List, ListItem, ListItemButton, ListItemText, Typography } from '@mui/material';
import { Binoculars } from 'mdi-material-ui';
import { type CSSProperties, useState } from 'react';
import { Link } from 'react-router';

import { type AsmFindingOutput, type AsmFindingType, type AsmSeverity, searchAsmFindingsOnAsset } from '../../../../actions/asm/asm-finding-actions';
import { initSorting } from '../../../../components/common/queryable/Page';
import PaginationComponentV2 from '../../../../components/common/queryable/pagination/PaginationComponentV2';
import { buildSearchPagination } from '../../../../components/common/queryable/QueryableUtils';
import SortHeadersComponentV2 from '../../../../components/common/queryable/sort/SortHeadersComponentV2';
import useBodyItemsStyles from '../../../../components/common/queryable/style/style';
import { useQueryableWithLocalStorage } from '../../../../components/common/queryable/useQueryableWithLocalStorage';
import Empty from '../../../../components/Empty';
import { useFormatter } from '../../../../components/i18n';
import ItemSeverity from '../../../../components/ItemSeverity';
import PaginatedListLoader from '../../../../components/PaginatedListLoader';
import { type SearchPaginationInput } from '../../../../utils/api-types';

interface Props {
  assetId: string;
}

// The severity levels the backend exposes (io.openaev.database.model.AsmSeverity).
const SEVERITY_LABELS: Record<AsmSeverity, string> = {
  INFO: 'Info',
  LOW: 'Low',
  MEDIUM: 'Medium',
  HIGH: 'High',
  CRITICAL: 'Critical',
};

// The finding types the backend exposes (io.openaev.database.model.AsmFindingType).
const TYPE_LABELS: Record<AsmFindingType, string> = {
  CVE: 'Vulnerability',
  SSL_CERTIFICATE: 'Certificate',
  EXPOSED_SERVICE: 'Exposed service',
  MISCONFIGURATION: 'Misconfiguration',
  INFORMATION_DISCLOSURE: 'Information disclosure',
};

const inlineStyles: Record<string, CSSProperties> = ({
  asm_finding_severity: { width: '12%' },
  asm_finding_title: { width: '45%' },
  asm_finding_type: { width: '18%' },
  asm_finding_last_seen: { width: '13%' },
  asm_finding_status: { width: '12%' },
});

const AsmFindingList = ({ assetId }: Props) => {
  const bodyItemsStyles = useBodyItemsStyles();
  const { t, nsdt } = useFormatter();
  const [loading, setLoading] = useState<boolean>(true);
  const [asmFindings, setAsmFindings] = useState<AsmFindingOutput[]>([]);

  const availableFilterNames = ['asm_finding_severity', 'asm_finding_type', 'asm_finding_last_seen'];

  const { queryableHelpers, searchPaginationInput } = useQueryableWithLocalStorage(
    'asset-asm-findings',
    buildSearchPagination({ sorts: initSorting('asm_finding_last_seen', 'DESC') }),
  );

  const searchAsmFindingsToLoad = (input: SearchPaginationInput) => {
    setLoading(true);
    return searchAsmFindingsOnAsset(assetId, input).finally(() => setLoading(false));
  };

  const headers = [
    {
      field: 'asm_finding_severity',
      label: 'Severity',
      isSortable: true,
      value: (finding: AsmFindingOutput) => (
        <ItemSeverity
          label={t(SEVERITY_LABELS[finding.asm_finding_severity])}
          severity={finding.asm_finding_severity.toLowerCase()}
        />
      ),
    },
    {
      field: 'asm_finding_title',
      label: 'Finding',
      isSortable: true,
      value: (finding: AsmFindingOutput) => (
        <Box sx={{
          display: 'flex',
          flexDirection: 'column',
          minWidth: 0,
        }}
        >
          <Typography variant="body2" noWrap>{finding.asm_finding_title}</Typography>
          {finding.asm_finding_external_id && (
            <Typography variant="caption" sx={{ color: 'text.secondary' }}>
              {finding.asm_finding_external_id}
            </Typography>
          )}
        </Box>
      ),
    },
    {
      field: 'asm_finding_type',
      label: 'Type',
      isSortable: false,
      value: (finding: AsmFindingOutput) => (
        <>{finding.asm_finding_type ? t(TYPE_LABELS[finding.asm_finding_type]) : '-'}</>
      ),
    },
    {
      field: 'asm_finding_last_seen',
      label: 'Last seen',
      isSortable: true,
      value: (finding: AsmFindingOutput) => <>{nsdt(finding.asm_finding_last_seen)}</>,
    },
    {
      field: 'asm_finding_status',
      label: 'Status',
      isSortable: false,
      value: (finding: AsmFindingOutput) => (
        finding.asm_finding_status === 'VALIDATED'
          ? <Chip severity="low" size="sm" label={t('Validated')} />
          : <Chip severity="neutral" size="sm" label={t('Not validated')} />
      ),
    },
  ];

  return (
    <>
      <PaginationComponentV2
        fetch={searchAsmFindingsToLoad}
        searchPaginationInput={searchPaginationInput}
        setContent={setAsmFindings}
        entityPrefix="asm_finding"
        availableFilterNames={availableFilterNames}
        queryableHelpers={queryableHelpers}
        contextId={assetId}
      />
      <List>
        <ListItem sx={{
          textTransform: 'uppercase',
          paddingTop: 0,
        }}
        >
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
        {loading
          ? <PaginatedListLoader Icon={Binoculars} headers={headers} headerStyles={inlineStyles} />
          : asmFindings.map((finding) => {
              const isValidated = finding.asm_finding_status === 'VALIDATED' && !!finding.asm_finding_finding_id;
              return (
                <ListItem
                  key={finding.asm_finding_id}
                  sx={{ height: 50 }}
                  divider
                  disablePadding
                  data-testid="asm-finding-row"
                >
                  <ListItemButton
                    sx={{
                      height: 50,
                      '&.Mui-disabled': { opacity: 1 },
                    }}
                    disabled={!isValidated}
                    {...(isValidated
                      ? {
                          component: Link,
                          to: `/admin/findings/${finding.asm_finding_finding_id}`,
                        }
                      : {})}
                  >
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
                              {header.value(finding)}
                            </div>
                          ))}
                        </div>
                      )}
                    />
                  </ListItemButton>
                </ListItem>
              );
            })}
        {!loading && asmFindings.length === 0 && <Empty message={t('No ASM finding found.')} />}
      </List>
    </>
  );
};

export default AsmFindingList;
