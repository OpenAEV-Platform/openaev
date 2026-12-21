import '@testing-library/jest-dom/vitest';

import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { type ReactNode, StrictMode } from 'react';
import { Provider } from 'react-redux';
import { MemoryRouter, Route, Routes, useNavigate } from 'react-router';
import { applyMiddleware, createStore } from 'redux';
import { thunk } from 'redux-thunk';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { fetchSimulationPlayerChallenges } from '../../../../actions/challenge-action';
import ChallengesPlayer from '../../../../public/components/challenges/ChallengesPlayer';

const { readers } = vi.hoisted(() => ({ readers: {} as Record<string, unknown> }));

vi.mock('../../../../actions/challenge-action', () => ({
  fetchSimulationPlayerChallenges: vi.fn(),
  validateChallenge: vi.fn(),
}));
vi.mock('../../../../actions/Application', () => ({ fetchMe: () => () => Promise.resolve({}) }));
vi.mock('../../../../actions/Document', () => ({ fetchSimulationPlayerDocuments: () => () => Promise.resolve({}) }));
vi.mock('../../../../store', () => ({ useHelper: (selector: (helper: unknown) => unknown) => selector({ getSimulationChallengesReader: (id: string) => readers[id] }) }));
vi.mock('../../../../components/i18n', () => ({
  default: (component: unknown) => component,
  useFormatter: () => ({ t: (value: string) => value }),
}));
vi.mock('../../../../components/Loader', () => ({ default: () => <div data-testid="loader" /> }));
vi.mock('../../../../components/ExpandableMarkdown', () => ({ default: () => null }));
vi.mock('../../../../components/common/dialog/Dialog', () => ({
  default: ({
    open,
    children,
  }: {
    open: boolean;
    children: ReactNode;
  }) => (open ? <div role="dialog">{children}</div> : null),
}));
vi.mock('../../../../admin/components/common/challenges/ChallengeCard', () => ({
  default: ({
    challenge,
    onClick,
  }: {
    challenge: { challenge_name: string };
    onClick: () => void;
  }) => <button type="button" onClick={onClick}>{challenge.challenge_name}</button>,
}));
vi.mock('../../../../admin/components/common/challenges/ChallengesPreviewDocumentsList', () => ({ default: () => null }));
vi.mock('../../../../admin/components/components/challenges/ChallengeTryForm', () => ({ default: () => null }));
vi.mock('../../../../utils/permissions/useSimulationPermissions', () => ({
  default: () => ({
    isLoggedIn: false,
    canAccess: false,
  }),
}));

const ERROR = 'An unknown error occurred. Please contact your administrator or the OpenAEV maintainers.';
const CHALLENGE = 'Find the flag';

const simulationReader = {
  exercise_information: { exercise_name: 'Simulation' },
  exercise_challenges: [{
    challenge_detail: {
      challenge_id: 'challenge-1',
      challenge_name: CHALLENGE,
      challenge_category: 'Web',
    },
    challenge_attempt: 0,
  }],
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
          <Route path="challenges/:exerciseId" element={<ChallengesPlayer />} />
        </Routes>
      </MemoryRouter>
    </Provider>
  );
  return render(strict ? <StrictMode>{page}</StrictMode> : page);
};

const deferred = () => {
  let reject: (reason: unknown) => void = () => {};
  const promise = new Promise((_, rejectPromise) => {
    reject = rejectPromise;
  });
  return {
    promise,
    reject,
  };
};

const answerWith = (answer: (simulationId: string, userId: string | null) => Promise<unknown>) => {
  vi.mocked(fetchSimulationPlayerChallenges).mockImplementation(((simulationId: string, userId: string | null) => () => answer(simulationId, userId)) as never);
};

const refused = () => Promise.reject(new Error('refused'));
const pending = () => new Promise(() => {});

describe('ChallengesPlayer', () => {
  afterEach(() => {
    cleanup();
    vi.resetAllMocks();
    Object.keys(readers).forEach(id => delete readers[id]);
  });

  describe('when the challenges request is refused', () => {
    it('given challenges already in the store, should show the error state instead of them', async () => {
      // Arrange
      readers['simulation-1'] = simulationReader;
      answerWith(refused);

      // Act
      renderPage('/challenges/simulation-1?user=user-1');

      // Assert
      expect(await screen.findByText(ERROR)).toBeInTheDocument();
      expect(screen.queryByText(CHALLENGE)).not.toBeInTheDocument();
    });

    it('given another simulation opened after the failure, should show the loader while it loads', async () => {
      // Arrange
      answerWith(simulationId => (simulationId === 'simulation-1' ? refused() : pending()));
      renderPage('/challenges/simulation-1?user=user-1');
      await screen.findByText(ERROR);

      // Act
      await act(async () => navigate('/challenges/simulation-2?user=user-1'));

      // Assert
      expect(screen.queryByText(ERROR)).not.toBeInTheDocument();
      expect(screen.getByTestId('loader')).toBeInTheDocument();
    });

    it('given the failed simulation opened again and loaded, should show its challenges', async () => {
      // Arrange
      let visits = 0;
      answerWith((simulationId) => {
        if (simulationId === 'simulation-2') return pending();
        visits += 1;
        if (visits === 1) return refused();
        readers['simulation-1'] = simulationReader;
        return Promise.resolve({});
      });
      renderPage('/challenges/simulation-1?user=user-1');
      await screen.findByText(ERROR);
      await act(async () => navigate('/challenges/simulation-2?user=user-1'));

      // Act
      await act(async () => navigate('/challenges/simulation-1?user=user-1'));

      // Assert
      expect(await screen.findByText(CHALLENGE)).toBeInTheDocument();
      expect(screen.queryByText(ERROR)).not.toBeInTheDocument();
    });

    it('given a late refusal of the former simulation, should not apply it to the current one', async () => {
      // Arrange
      const former = deferred();
      const current = deferred();
      answerWith(simulationId => (simulationId === 'simulation-1' ? former.promise : current.promise));
      renderPage('/challenges/simulation-1?user=user-1');
      await act(async () => navigate('/challenges/simulation-2?user=user-1'));

      // Act
      await act(async () => former.reject(new Error('refused')));

      // Assert
      expect(screen.queryByText(ERROR)).not.toBeInTheDocument();
      await act(async () => current.reject(new Error('refused')));
      expect(screen.getByText(ERROR)).toBeInTheDocument();
    });

    it('given the current failure, should keep it when the former simulation is refused late', async () => {
      // Arrange
      const former = deferred();
      answerWith(simulationId => (simulationId === 'simulation-1' ? former.promise : refused()));
      renderPage('/challenges/simulation-1?user=user-1');
      await act(async () => navigate('/challenges/simulation-2?user=user-1'));
      await screen.findByText(ERROR);

      // Act
      await act(async () => former.reject(new Error('refused')));

      // Assert
      expect(screen.getByText(ERROR)).toBeInTheDocument();
    });

    it('given the first request of strict mode refused after the second loaded, should keep the challenges', async () => {
      // Arrange
      const first = deferred();
      let calls = 0;
      answerWith(() => {
        calls += 1;
        if (calls === 1) return first.promise;
        readers['simulation-1'] = simulationReader;
        return Promise.resolve({});
      });
      renderPage('/challenges/simulation-1?user=user-1', true);
      await screen.findByText(CHALLENGE);

      // Act
      await act(async () => first.reject(new Error('refused')));

      // Assert
      expect(screen.getByText(CHALLENGE)).toBeInTheDocument();
      expect(screen.queryByText(ERROR)).not.toBeInTheDocument();
    });
  });

  describe('when the page moves to another request', () => {
    it('given another player of the same simulation, should not show the former player challenges while loading', async () => {
      // Arrange
      readers['simulation-1'] = simulationReader;
      answerWith((_simulationId, userId) => (userId === 'user-1' ? Promise.resolve({}) : pending()));
      renderPage('/challenges/simulation-1?user=user-1');
      await screen.findByText(CHALLENGE);

      // Act
      await act(async () => navigate('/challenges/simulation-1?user=user-2'));

      // Assert
      expect(screen.queryByText(CHALLENGE)).not.toBeInTheDocument();
      expect(screen.getByTestId('loader')).toBeInTheDocument();
    });

    it('given an open challenge, should close it on another simulation', async () => {
      // Arrange
      readers['simulation-1'] = simulationReader;
      readers['simulation-2'] = simulationReader;
      answerWith(() => Promise.resolve({}));
      renderPage('/challenges/simulation-1?user=user-1');
      fireEvent.click(await screen.findByRole('button', { name: CHALLENGE }));
      expect(screen.getByRole('dialog')).toBeInTheDocument();

      // Act
      await act(async () => navigate('/challenges/simulation-2?user=user-1'));

      // Assert
      expect(await screen.findByRole('button', { name: CHALLENGE })).toBeInTheDocument();
      expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    });
  });
});
