import { PermIdentityOutlined } from '@mui/icons-material';
import { List, ListItem, ListItemIcon, ListItemText } from '@mui/material';
import { useMemo } from 'react';
import { useNavigate } from 'react-router';

import PaginatedList from '../../../../../components/common/list/PaginatedList';
import PaginationComponentV2 from '../../../../../components/common/queryable/pagination/PaginationComponentV2';
import { buildSearchPagination } from '../../../../../components/common/queryable/QueryableUtils';
import SortHeadersComponentV2 from '../../../../../components/common/queryable/sort/SortHeadersComponentV2';
import { useQueryableWithLocalStorage } from '../../../../../components/common/queryable/useQueryableWithLocalStorage';
import { useFormatter } from '../../../../../components/i18n';
import PaginatedListLoader from '../../../../../components/PaginatedListLoader';
import { USER_BASE_URL } from '../../../../../constants/BaseUrls';
import { type UserOutput } from '../../../../../utils/api-types';
import { Can } from '../../../../../utils/permissions/permissionsContext';
import { ACTIONS, SUBJECTS } from '../../../../../utils/permissions/types';
import UserIcon from '../UserIcon';
import usePlatformUsers from './hooks/usePlatformUsers';
import PlatformUserCreate from './PlatformUserCreate';
import PlatformUserPopover from './PlatformUserPopover';
import {
  ENTITY_PLATFORM_USER_PREFIX,
  getPlatformUserHeaders,
  LOCAL_STORAGE_KEY_PLATFORM_USER,
  PLATFORM_USER_FILTERS,
  PLATFORM_USER_INLINE_STYLES,
  PLATFORM_USER_SORTS,
} from './platformUsers.queryable';

const PlatformUsersTab = () => {
  const { t } = useFormatter();
  const navigate = useNavigate();
  const {
    platformUsers,
    setPlatformUserList,
    loading,
    fetchPlatformUsers,
    addPlatformUser,
    updatePlatformUserInList,
    removePlatformUser,
  } = usePlatformUsers();

  const {
    queryableHelpers,
    searchPaginationInput,
  } = useQueryableWithLocalStorage(LOCAL_STORAGE_KEY_PLATFORM_USER, buildSearchPagination({ sorts: PLATFORM_USER_SORTS }));
  const headers = useMemo(() => getPlatformUserHeaders(t), [t]);

  return (
    <>
      <PaginationComponentV2
        fetch={fetchPlatformUsers}
        searchPaginationInput={searchPaginationInput}
        setContent={setPlatformUserList}
        entityPrefix={ENTITY_PLATFORM_USER_PREFIX}
        availableFilterNames={PLATFORM_USER_FILTERS}
        queryableHelpers={queryableHelpers}
        topBarButtons={(
          <Can I={ACTIONS.MANAGE} a={SUBJECTS.PLATFORM_USERS_GROUPS_AND_ROLES}>
            <PlatformUserCreate
              onCreate={(user) => {
                addPlatformUser(user);
                queryableHelpers.paginationHelpers.incrementTotalElements(1);
              }}
            />
          </Can>
        )}
      />
      <List>
        <ListItem
          divider={false}
          secondaryAction={<>&nbsp;</>}
          style={{ paddingTop: 0 }}
        >
          <ListItemIcon />
          <ListItemText
            style={{ textTransform: 'uppercase' }}
            primary={(
              <SortHeadersComponentV2
                headers={headers}
                sortHelpers={queryableHelpers.sortHelpers}
                inlineStylesHeaders={PLATFORM_USER_INLINE_STYLES}
              />
            )}
          />
        </ListItem>
        {loading
          ? <PaginatedListLoader Icon={PermIdentityOutlined} headers={headers} headerStyles={PLATFORM_USER_INLINE_STYLES} />
          : (
              <PaginatedList<UserOutput>
                renderIcon={user => <UserIcon user={user} standardIcon={PermIdentityOutlined} />}
                secondaryAction={user => (
                  <PlatformUserPopover
                    inList
                    platformUser={user}
                    actions={['Update', 'Delete']}
                    onUpdate={updatePlatformUserInList}
                    onDelete={(userId) => {
                      removePlatformUser(userId);
                      queryableHelpers.paginationHelpers.incrementTotalElements(-1);
                    }}
                  />
                )}
                headers={headers}
                items={platformUsers}
                rowKey="user_id"
                onRowClick={user => navigate(`${USER_BASE_URL}/${user.user_id}?scope=platform`)}
                itemWidth={PLATFORM_USER_INLINE_STYLES}
              />
            )}
      </List>
    </>
  );
};

export default PlatformUsersTab;
