import { PersonOutlined } from '@mui/icons-material';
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
import { useAbility } from '../../../../../utils/permissions/permissionsContext';
import { ACTIONS, PERMISSION_REQUIRED, SUBJECTS } from '../../../../../utils/permissions/types';
import UserIcon from '../UserIcon';
import {
  ENTITY_USER_PREFIX,
  getUserHeaders,
  LOCAL_STORAGE_KEY_TENANT_USER,
  TENANT_USER_SORTS,
  USER_FILTERS,
  USER_INLINE_STYLES,
} from '../users.queryable';
import CreateUser from './CreateUser';
import useTenantUsers from './hooks/useTenantUsers';
import UserPopover from './UserPopover';

const TenantUsersTab = () => {
  const ability = useAbility();
  // MANAGE is greyed out rather than hidden: the affordance stays discoverable.
  const canManage = ability.can(ACTIONS.MANAGE, SUBJECTS.TENANT_USERS_GROUPS_AND_ROLES);
  const { t } = useFormatter();
  const navigate = useNavigate();

  const {
    users,
    setUserList,
    loading,
    fetchUsers,
    addUser,
    editUser,
    removeUser,
  } = useTenantUsers();

  const {
    queryableHelpers,
    searchPaginationInput,
  } = useQueryableWithLocalStorage(LOCAL_STORAGE_KEY_TENANT_USER, buildSearchPagination({ sorts: TENANT_USER_SORTS }));
  const headers = useMemo(() => getUserHeaders(t), [t]);

  return (
    <>
      <PaginationComponentV2
        fetch={fetchUsers}
        searchPaginationInput={searchPaginationInput}
        setContent={setUserList}
        entityPrefix={ENTITY_USER_PREFIX}
        availableFilterNames={USER_FILTERS}
        queryableHelpers={queryableHelpers}
        topBarButtons={(
          <CreateUser
            onCreate={(user) => {
              addUser(user);
              queryableHelpers.paginationHelpers.incrementTotalElements(1);
            }}
            disabled={!canManage}
            disabledMessage={PERMISSION_REQUIRED}
          />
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
                inlineStylesHeaders={USER_INLINE_STYLES}
              />
            )}
          />
        </ListItem>
        {loading
          ? <PaginatedListLoader Icon={PersonOutlined} headers={headers} headerStyles={USER_INLINE_STYLES} />
          : (
              <PaginatedList<UserOutput>
                renderIcon={user => <UserIcon user={user} standardIcon={PersonOutlined} />}
                secondaryAction={user => (
                  <UserPopover
                    user={user}
                    actions={['Update', 'Delete']}
                    onSubmitUpdate={data => editUser(user.user_id, data)}
                    onSubmitDelete={() => removeUser(user.user_id).then(() => queryableHelpers.paginationHelpers.incrementTotalElements(-1))}
                    permissions={{
                      manage: [ACTIONS.MANAGE, SUBJECTS.TENANT_USERS_GROUPS_AND_ROLES],
                      delete: [ACTIONS.DELETE, SUBJECTS.TENANT_USERS_GROUPS_AND_ROLES],
                    }}
                    inList
                  />
                )}
                headers={headers}
                items={users}
                rowKey="user_id"
                onRowClick={user => navigate(`${USER_BASE_URL}/${user.user_id}`)}
                itemWidth={USER_INLINE_STYLES}
              />
            )}
      </List>
    </>
  );
};

export default TenantUsersTab;
