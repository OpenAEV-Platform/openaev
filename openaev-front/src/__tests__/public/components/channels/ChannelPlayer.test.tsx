import '@testing-library/jest-dom/vitest';

import { act, cleanup, render, screen } from '@testing-library/react';
import { StrictMode } from 'react';
import { Provider } from 'react-redux';
import { MemoryRouter, Route, Routes, useNavigate } from 'react-router';
import { applyMiddleware, createStore } from 'redux';
import { thunk } from 'redux-thunk';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { fetchPlayerChannel } from '../../../../actions/channels/channel-action';
import ChannelPlayer from '../../../../public/components/channels/ChannelPlayer';

const { readers } = vi.hoisted(() => ({ readers: {} as Record<string, unknown> }));

vi.mock('../../../../actions/channels/channel-action', () => ({ fetchPlayerChannel: vi.fn() }));
vi.mock('../../../../actions/Application', () => ({ fetchMe: () => () => Promise.resolve({}) }));
vi.mock('../../../../actions/Document', () => ({ fetchSimulationPlayerDocuments: () => () => Promise.resolve({}) }));
vi.mock('../../../../store', () => ({ useHelper: (selector: (helper: unknown) => unknown) => selector({ getChannelReader: (id: string) => readers[id] }) }));
vi.mock('../../../../components/i18n', () => ({
  default: (component: unknown) => component,
  useFormatter: () => ({ t: (value: string) => value }),
}));
vi.mock('../../../../components/Loader', () => ({ default: () => <div data-testid="loader" /> }));
vi.mock('../../../../utils/permissions/useSimulationPermissions', () => ({
  default: () => ({
    isLoggedIn: false,
    canAccess: false,
  }),
}));
vi.mock('../../../../public/components/channels/ChannelNewspaper', () => ({ default: () => <div data-testid="channel-content" /> }));
vi.mock('../../../../public/components/channels/ChannelMicroblogging', () => ({ default: () => <div data-testid="channel-content" /> }));
vi.mock('../../../../public/components/channels/ChannelTvChannel', () => ({ default: () => <div data-testid="channel-content" /> }));

const ERROR = 'An unknown error occurred. Please contact your administrator or the OpenAEV maintainers.';
const newspaperReader = {
  channel_information: { channel_type: 'newspaper' },
  channel_exercise: {},
};

let navigate: (to: string) => void = () => {};
const NavigationProbe = () => {
  navigate = useNavigate();
  return null;
};

const renderPage = (url: string, strict = false) => {
  const page = (
    <Provider store={createStore((state = {}) => state, applyMiddleware(thunk))}>
      <MemoryRouter initialEntries={[url]}>
        <NavigationProbe />
        <Routes>
          <Route path="channels/:exerciseId/:channelId" element={<ChannelPlayer />} />
        </Routes>
      </MemoryRouter>
    </Provider>
  );
  return render(strict ? <StrictMode>{page}</StrictMode> : page);
};

const deferred = () => {
  let reject: (reason: unknown) => void = () => {};
  const promise = new Promise((_resolve, rejectPromise) => {
    reject = rejectPromise;
  });
  return {
    promise,
    reject,
  };
};

const answerWith = (answer: (channelId: string) => Promise<unknown>) => {
  vi.mocked(fetchPlayerChannel).mockImplementation(((_simulationId: string, channelId: string) => () => answer(channelId)) as never);
};

describe('ChannelPlayer', () => {
  afterEach(() => {
    cleanup();
    vi.resetAllMocks();
    Object.keys(readers).forEach(id => delete readers[id]);
  });

  describe('when the channel request is refused', () => {
    it('given a channel already in the store, should show the error state instead of it', async () => {
      // Arrange
      readers['channel-1'] = newspaperReader;
      answerWith(() => Promise.reject(new Error('refused')));

      // Act
      renderPage('/channels/simulation-1/channel-1?user=user-1');

      // Assert
      expect(await screen.findByText(ERROR)).toBeInTheDocument();
      expect(screen.queryByTestId('channel-content')).not.toBeInTheDocument();
    });

    it('given another channel opened after the failure, should load and show it', async () => {
      // Arrange
      answerWith((channelId) => {
        if (channelId === 'channel-1') return Promise.reject(new Error('refused'));
        readers['channel-2'] = newspaperReader;
        return Promise.resolve({});
      });
      renderPage('/channels/simulation-1/channel-1?user=user-1');
      await screen.findByText(ERROR);

      // Act
      await act(async () => navigate('/channels/simulation-1/channel-2?user=user-1'));

      // Assert
      expect(await screen.findByTestId('channel-content')).toBeInTheDocument();
      expect(screen.queryByText(ERROR)).not.toBeInTheDocument();
      expect(fetchPlayerChannel).toHaveBeenLastCalledWith('simulation-1', 'channel-2', 'user-1');
    });

    it('given another channel still loading after the failure, should show the loader', async () => {
      // Arrange
      readers['channel-2'] = newspaperReader;
      answerWith(channelId => (channelId === 'channel-1' ? Promise.reject(new Error('refused')) : new Promise(() => {})));
      renderPage('/channels/simulation-1/channel-1?user=user-1');
      await screen.findByText(ERROR);

      // Act
      await act(async () => navigate('/channels/simulation-1/channel-2?user=user-1'));

      // Assert
      expect(screen.getByTestId('loader')).toBeInTheDocument();
      expect(screen.queryByText(ERROR)).not.toBeInTheDocument();
      expect(screen.queryByTestId('channel-content')).not.toBeInTheDocument();
    });

    it('given the first request of strict mode refused after the second loaded, should keep the channel', async () => {
      // Arrange
      const first = deferred();
      let calls = 0;
      answerWith(() => {
        calls += 1;
        if (calls === 1) return first.promise;
        readers['channel-1'] = newspaperReader;
        return Promise.resolve({});
      });
      renderPage('/channels/simulation-1/channel-1?user=user-1', true);
      await screen.findByTestId('channel-content');

      // Act
      await act(async () => first.reject(new Error('refused')));

      // Assert
      expect(screen.getByTestId('channel-content')).toBeInTheDocument();
      expect(screen.queryByText(ERROR)).not.toBeInTheDocument();
    });
  });
});
