import { type UserOutput } from '../../../../utils/api-types';

const userTypeLabel = (user: Pick<UserOutput, 'user_type'>, t: (text: string) => string): string =>
  user.user_type === 'SERVICE' ? t('Service account') : t('Standard user');

export default userTypeLabel;
