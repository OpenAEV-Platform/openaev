import { useEffect, useMemo, useRef } from 'react';

import { updateMeInformation, updateMeProfile } from '../../../actions/users/User';
import { isReferentialError } from '../../../utils/Action';
import { type UpdateProfileInput, type User } from '../../../utils/api-types';
import { useAppDispatch } from '../../../utils/hooks';
import { type ProfileFormInput } from './ProfileForm';
import { type UserExperienceFormInput } from './UserExperienceForm';

/**
 * Saves of the Profile and User Experience cards, which both write /api/me/profile.
 *
 * That endpoint overwrites every attribute it declares and requires the mandatory ones, so each
 * card completes its payload with the values it does not display. The saves are queued and
 * completed with the last saved values, so a save sent before the previous one returns cannot
 * restore the values that one replaced.
 */
const useProfileSave = (userValues: User, experienceValues: UserExperienceFormInput) => {
  const dispatch = useAppDispatch();

  const storedProfile: UpdateProfileInput = useMemo(() => ({
    user_firstname: userValues.user_firstname ?? '',
    user_lastname: userValues.user_lastname ?? '',
    user_organization: userValues.user_organization,
    user_country: userValues.user_country,
    user_lang: experienceValues.user_lang,
    user_theme: experienceValues.user_theme,
    // No home dashboard is sent as absent, so the API stores null rather than ''.
    user_home_dashboard: experienceValues.user_home_dashboard || undefined,
  }), [userValues, experienceValues]);
  const savedProfile = useRef(storedProfile);
  useEffect(() => {
    savedProfile.current = storedProfile;
  }, [storedProfile]);

  const profileQueue = useRef<Promise<unknown>>(Promise.resolve());
  const saveProfile = (data: Partial<UpdateProfileInput>, notifySuccess = true) => {
    const save = profileQueue.current.then(async () => {
      const payload = {
        ...savedProfile.current,
        ...data,
      };
      const result = await dispatch(updateMeProfile(payload, notifySuccess));
      if (!isReferentialError(result)) {
        savedProfile.current = payload;
      }
      return result;
    });
    profileQueue.current = save.catch(() => undefined);
    return save;
  };

  // The contact fields go to /me/information, only once the identity is saved.
  const onUpdateProfile = async ({
    user_phone,
    user_phone2,
    user_pgp_key,
    ...identity
  }: ProfileFormInput) => {
    const result = await saveProfile(identity, false);
    if (isReferentialError(result)) {
      return result;
    }
    return dispatch(updateMeInformation({
      user_phone,
      user_phone2,
      user_pgp_key,
    }));
  };
  const onUpdateExperience = (data: UserExperienceFormInput) => saveProfile(data);

  return {
    onUpdateProfile,
    onUpdateExperience,
  };
};

export default useProfileSave;
