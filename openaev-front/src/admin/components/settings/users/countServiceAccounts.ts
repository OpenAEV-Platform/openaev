import { type UserOutput } from '../../../../utils/api-types';

const countServiceAccounts = (users: Pick<UserOutput, 'user_type'>[]) => users.filter(user => user.user_type === 'SERVICE').length;

export default countServiceAccounts;
