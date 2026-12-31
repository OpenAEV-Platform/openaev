import { type UserOutput } from '../../../../../utils/api-types';

// Account created from the platform configuration, which sets its password again at every start.
const BUILT_IN_ADMINISTRATOR_ID = '89206193-dbfb-4513-a186-d72c037dda4c';

/** The untranslated reason why the password of a user cannot be set here, or null when it can. */
const passwordNotManagedHere = (user: UserOutput): string | null => {
  if (user.user_sso_managed) {
    return 'This account signs in with SSO: its password is managed by the identity provider';
  }
  if (user.user_id === BUILT_IN_ADMINISTRATOR_ID) {
    return 'The password of the built-in administrator is set in the platform configuration';
  }
  return null;
};

export default passwordNotManagedHere;
