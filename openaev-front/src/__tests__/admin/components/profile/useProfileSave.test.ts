import { renderHook, waitFor } from '@testing-library/react';
import { FORM_ERROR } from 'final-form';
import { beforeEach, describe, expect, it, vi } from 'vitest';

import useProfileSave from '../../../../admin/components/profile/useProfileSave';
import { type UserExperienceFormInput } from '../../../../admin/components/profile/UserExperienceForm';
import { type User } from '../../../../utils/api-types';

const { dispatch } = vi.hoisted(() => ({ dispatch: vi.fn() }));
vi.mock('../../../../utils/hooks', () => ({ useAppDispatch: () => dispatch }));
// Each action is reduced to the request it would send, so the test reads what reaches the API.
vi.mock('../../../../actions/users/User', () => ({
  updateMeProfile: (payload: unknown) => ({
    request: 'profile',
    payload,
  }),
  updateMeInformation: (payload: unknown) => ({
    request: 'information',
    payload,
  }),
}));

interface Request {
  request: string;
  payload: Record<string, unknown>;
}

const userValues = {
  user_id: 'user-id',
  user_email: 'jane@example.com',
  user_firstname: 'Jane',
  user_lastname: 'Doe',
  user_organization: '',
  user_country: 'FRA',
} as User;
const experienceValues: UserExperienceFormInput = {
  user_theme: 'dark',
  user_lang: 'en',
  user_home_dashboard: '',
};
const contact = {
  user_phone: '+33612345678',
  user_phone2: undefined,
  user_pgp_key: undefined,
};
// putReferential resolves with this error bag when the API refuses the request.
const refused = { [FORM_ERROR]: 'Bad request' };

const requests = () => dispatch.mock.calls.map(([action]) => action as Request);

describe('useProfileSave', () => {
  beforeEach(() => {
    dispatch.mockReset();
  });

  it.each([
    ['saved', {}, ['profile', 'information']],
    ['refused', refused, ['profile']],
  ] as const)('given an identity %s by the API should send the contact fields only once it is saved', async (_label, profileResult, expected) => {
    // Arrange
    dispatch.mockImplementation(async (action: Request) => (action.request === 'profile' ? profileResult : {}));
    const { result } = renderHook(() => useProfileSave(userValues, experienceValues));

    // Act
    const returned = await result.current.onUpdateProfile({
      user_firstname: 'Janet',
      user_lastname: 'Doe',
      user_organization: '',
      user_country: 'FRA',
      ...contact,
    });

    // Assert
    expect(requests().map(({ request }) => request)).toEqual(expected);
    // The saved user has no home dashboard: it is sent as absent, not as ''.
    expect(requests()[0].payload.user_home_dashboard).toBeUndefined();
    expect(returned).toEqual(profileResult === refused ? refused : {});
  });

  it('given a name refused by the API should not send it again with the next save', async () => {
    // Arrange
    dispatch.mockImplementation(async (action: Request) => (action.request === 'profile' && action.payload.user_firstname === 'Janet'
      ? refused
      : {}));
    const { result } = renderHook(() => useProfileSave(userValues, experienceValues));

    // Act
    await result.current.onUpdateProfile({
      user_firstname: 'Janet',
      user_lastname: 'Doe',
      user_organization: '',
      user_country: 'FRA',
      ...contact,
    });
    await result.current.onUpdateExperience({
      ...experienceValues,
      user_lang: 'fr',
    });

    // Assert
    const profileSaves = requests().filter(({ request }) => request === 'profile');
    expect(profileSaves).toHaveLength(2);
    expect(profileSaves[1].payload).toMatchObject({
      user_firstname: 'Jane',
      user_lang: 'fr',
    });
  });

  it('given a language saved before the name save returns should keep the new name', async () => {
    // Arrange: the name save waits for the API until the test releases it
    let releaseNameSave: (value: unknown) => void = () => {};
    dispatch.mockImplementation((action: Request) => (action.request === 'profile' && action.payload.user_firstname === 'Janet' && action.payload.user_lang === 'en'
      ? new Promise((resolve) => {
          releaseNameSave = resolve;
        })
      : Promise.resolve({})));
    const { result } = renderHook(() => useProfileSave(userValues, experienceValues));

    // Act
    const nameSave = result.current.onUpdateProfile({
      user_firstname: 'Janet',
      user_lastname: 'Doe',
      user_organization: '',
      user_country: 'FRA',
      ...contact,
    });
    const languageSave = result.current.onUpdateExperience({
      ...experienceValues,
      user_lang: 'fr',
    });
    await waitFor(() => expect(dispatch).toHaveBeenCalledTimes(1));
    releaseNameSave({});
    await Promise.all([nameSave, languageSave]);

    // Assert
    const profileSaves = requests().filter(({ request }) => request === 'profile');
    expect(profileSaves).toHaveLength(2);
    expect(profileSaves[1].payload).toMatchObject({
      user_firstname: 'Janet',
      user_lang: 'fr',
    });
  });
});
