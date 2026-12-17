import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { type ReactNode } from 'react';
import { IntlProvider } from 'react-intl';
import { Provider } from 'react-redux';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { PermissionsContext, type PermissionsContextType } from '../../../../../../admin/components/common/Context';
import { type ExpectationInput } from '../../../../../../admin/components/common/injects/expectations/Expectation';
import InjectExpectations from '../../../../../../admin/components/common/injects/expectations/InjectExpectations';
import { store } from '../../../../../../store';
import { defineAbility } from '../../../../../../utils/permissions/ability';
import { AbilityProvider } from '../../../../../../utils/permissions/permissionsContext';
import { INHERITED_CONTEXT } from '../../../../../../utils/permissions/types';

// The create form reads the platform settings (default score and expiration time).
vi.mock('../../../../../../store', async importOriginal => ({
  ...await importOriginal<Record<string, unknown>>(),
  useHelper: (selector: (helper: { getPlatformSettings: () => unknown }) => unknown) => selector({
    getPlatformSettings: () => ({
      expectation_manual_default_score_value: 50,
      expectation_manual_expiration_time: 3600,
    }),
  }),
}));

// -- TEST DATA --

const makeExpectation = (overrides: Partial<ExpectationInput> = {}): ExpectationInput => ({
  expectation_type: 'DETECTION',
  expectation_name: 'My detection',
  expectation_score: 100,
  expectation_expectation_group: false,
  expectation_expiration_time: 3600,
  expectation_is_predefined: false,
  ...overrides,
});

const SINGLE_SELECT_DETECTION = makeExpectation({
  expectation_type: 'DETECTION',
  expectation_name: 'Detection',
  expectation_is_multi_selectable: false,
});
const MULTI_SELECT_MANUAL = makeExpectation({
  expectation_type: 'MANUAL',
  expectation_name: 'Manual check',
  expectation_is_multi_selectable: true,
});
const SINGLE_SELECT_PREVENTION = makeExpectation({
  expectation_type: 'PREVENTION',
  expectation_name: 'Prevention',
  expectation_is_multi_selectable: false,
});

// The phishing contract declares its three human-response steps as single-select MANUAL expectations.
const makePhishingStep = (name: string, order: number) => makeExpectation({
  expectation_type: 'MANUAL',
  expectation_name: name,
  expectation_description: `${name} description`,
  expectation_score: 50,
  expectation_is_multi_selectable: false,
  expectation_is_predefined: true,
  expectation_order: order,
});
const EMAIL_NOT_OPENED = makePhishingStep('Email not opened', 1);
const LINK_NOT_CLICKED = makePhishingStep('Link not clicked', 2);
const CREDENTIALS_NOT_SUBMITTED = makePhishingStep('Credentials not submitted', 3);
const PHISHING_CONTRACT = [SINGLE_SELECT_DETECTION, SINGLE_SELECT_PREVENTION, EMAIL_NOT_OPENED, LINK_NOT_CLICKED, CREDENTIALS_NOT_SUBMITTED];

// -- HELPERS --

const theme = createTheme();
/** Ability that grants canManage=true on all to bypass permission checks */
const fullAbility = defineAbility(['BYPASS'], {}, false);
/** Ability with no grants — forces permission checks to rely only on PermissionsContext */
const emptyAbility = defineAbility([], {}, false);

const permissionsCanManage: PermissionsContextType = {
  permissions: {
    readOnly: false,
    canManage: true,
    canAccess: true,
    canLaunch: false,
    canDelete: false,
    isRunning: false,
  },
  inherited_context: INHERITED_CONTEXT.NONE,
};

const renderInjectExpectations = (
  props: {
    expectationDatas?: ExpectationInput[];
    availableExpectations?: ExpectationInput[];
    handleExpectations?: (expectations: ExpectationInput[]) => void;
  },
  permissionsOverride: PermissionsContextType = permissionsCanManage,
  ability = fullAbility,
) => {
  const wrapper = ({ children }: { children: ReactNode }) => (
    <Provider store={store}>
      <ThemeProvider theme={theme}>
        <IntlProvider locale="en" messages={{}} defaultLocale="en" onError={() => {}}>
          <TooltipProvider>
            <AbilityProvider value={ability}>
              <PermissionsContext.Provider value={permissionsOverride}>
                {children}
              </PermissionsContext.Provider>
            </AbilityProvider>
          </TooltipProvider>
        </IntlProvider>
      </ThemeProvider>
    </Provider>
  );

  return render(
    <InjectExpectations
      expectationDatas={props.expectationDatas ?? []}
      handleExpectations={props.handleExpectations ?? (() => {})}
      availableExpectations={props.availableExpectations ?? []}
    />,
    { wrapper },
  );
};

// -- TESTS --

describe('InjectExpectations', () => {
  afterEach(cleanup);

  describe('Add expectations button visibility', () => {
    it('shows the "Add expectations" button when available expectations exist', () => {
      renderInjectExpectations({ availableExpectations: [SINGLE_SELECT_DETECTION] });

      expect(screen.getByText('Add expectations')).toBeDefined();
    });

    it('hides the "Add expectations" button when there are no addable expectations', () => {
      // SINGLE_SELECT_DETECTION is already added as expectationData -> it is filtered out
      renderInjectExpectations({
        expectationDatas: [SINGLE_SELECT_DETECTION],
        availableExpectations: [SINGLE_SELECT_DETECTION],
      });

      expect(screen.queryByText('Add expectations')).toBeNull();
    });
  });

  describe('isMultiSelectable=false - single selection', () => {
    it('removes the type from the add list once it is already in the inject', () => {
      // DETECTION is single-select and already added -> should no longer be offered
      renderInjectExpectations({
        expectationDatas: [SINGLE_SELECT_DETECTION],
        availableExpectations: [SINGLE_SELECT_DETECTION, MULTI_SELECT_MANUAL],
      });

      // Only MANUAL remains -> button still visible
      expect(screen.getByText('Add expectations')).toBeDefined();
    });

    it('keeps a second single-select type available when only the first is already added', () => {
      renderInjectExpectations({
        expectationDatas: [SINGLE_SELECT_DETECTION],
        availableExpectations: [SINGLE_SELECT_DETECTION, SINGLE_SELECT_PREVENTION],
      });

      // PREVENTION is not yet added -> button still visible
      expect(screen.getByText('Add expectations')).toBeDefined();
    });

    it('keeps filtering by type when the contract declares a single definition of it', () => {
      // Arrange - a renamed Detection still counts as the contract Detection
      // Act
      renderInjectExpectations({
        expectationDatas: [{
          ...SINGLE_SELECT_DETECTION,
          expectation_name: 'Renamed detection',
        }],
        availableExpectations: [SINGLE_SELECT_DETECTION],
      });

      // Assert
      expect(screen.queryByText('Add expectations')).toBeNull();
    });

    it('hides the button when all single-select types are already in the inject', () => {
      renderInjectExpectations({
        expectationDatas: [SINGLE_SELECT_DETECTION, SINGLE_SELECT_PREVENTION],
        availableExpectations: [SINGLE_SELECT_DETECTION, SINGLE_SELECT_PREVENTION],
      });

      expect(screen.queryByText('Add expectations')).toBeNull();
    });
  });

  describe('isMultiSelectable=true - multiple selections', () => {
    it('keeps the type available even after it has been added once', () => {
      renderInjectExpectations({
        expectationDatas: [MULTI_SELECT_MANUAL],
        availableExpectations: [MULTI_SELECT_MANUAL],
      });

      // MANUAL is multi-selectable -> still offered after first addition
      expect(screen.getByText('Add expectations')).toBeDefined();
    });

    it('keeps the type available after multiple additions', () => {
      const secondManual = makeExpectation({
        expectation_type: 'MANUAL',
        expectation_name: 'Manual check 2',
        expectation_is_multi_selectable: true,
      });
      renderInjectExpectations({
        expectationDatas: [MULTI_SELECT_MANUAL, secondManual],
        availableExpectations: [MULTI_SELECT_MANUAL],
      });

      expect(screen.getByText('Add expectations')).toBeDefined();
    });
  });

  describe('several single-select definitions of one type (phishing steps)', () => {
    it('offers a removed step again while another step of the same type remains', () => {
      // Arrange - Act
      renderInjectExpectations({
        expectationDatas: [SINGLE_SELECT_DETECTION, SINGLE_SELECT_PREVENTION, EMAIL_NOT_OPENED, CREDENTIALS_NOT_SUBMITTED],
        availableExpectations: PHISHING_CONTRACT,
      });

      // Assert
      expect(screen.getByText('Add expectations')).toBeDefined();
    });

    it('hides the button once every step is back on the inject', () => {
      // Arrange - Act
      renderInjectExpectations({
        expectationDatas: PHISHING_CONTRACT,
        availableExpectations: PHISHING_CONTRACT,
      });

      // Assert
      expect(screen.queryByText('Add expectations')).toBeNull();
    });

    it('names the step in the type list when it is the only one missing', async () => {
      // Arrange
      renderInjectExpectations({
        expectationDatas: [SINGLE_SELECT_DETECTION, SINGLE_SELECT_PREVENTION, EMAIL_NOT_OPENED, CREDENTIALS_NOT_SUBMITTED],
        availableExpectations: PHISHING_CONTRACT,
      });

      // Act
      fireEvent.click(screen.getByText('Add expectations'));
      fireEvent.click((await screen.findAllByRole('combobox'))[0]);

      // Assert
      expect(await screen.findByRole('option', { name: /- Link not clicked$/ })).toBeDefined();
    });

    it('offers a definition declared twice with the same name only once', async () => {
      // Arrange - two definitions of one type that share their name are the same choice
      renderInjectExpectations({ availableExpectations: [MULTI_SELECT_MANUAL, { ...MULTI_SELECT_MANUAL }] });

      // Act
      fireEvent.click(screen.getByText('Add expectations'));
      fireEvent.click((await screen.findAllByRole('combobox'))[0]);

      // Assert
      expect(await screen.findAllByRole('option', { name: /- Manual check$/ })).toHaveLength(1);
    });

    it('re-adds the chosen step with its name, description and order', async () => {
      // Arrange - every step removed: the Manual type is offered, but not only as its first step
      const handleExpectations = vi.fn();
      renderInjectExpectations({
        expectationDatas: [SINGLE_SELECT_PREVENTION],
        availableExpectations: PHISHING_CONTRACT,
        handleExpectations,
      });

      // Act
      fireEvent.click(screen.getByText('Add expectations'));
      fireEvent.click((await screen.findAllByRole('combobox'))[0]);
      fireEvent.click(await screen.findByRole('option', { name: /Link not clicked/ }));
      await waitFor(() => expect(screen.getByDisplayValue('Link not clicked')).toBeDefined());
      fireEvent.click(screen.getByRole('button', { name: 'Create' }));

      // Assert
      await waitFor(() => expect(handleExpectations).toHaveBeenCalledTimes(1));
      const added = handleExpectations.mock.calls[0][0].at(-1) as ExpectationInput;
      expect(added).toMatchObject({
        expectation_type: 'MANUAL',
        expectation_name: 'Link not clicked',
        expectation_description: 'Link not clicked description',
        expectation_order: 2,
      });
    });
  });

  describe('isMultiSelectable fallback (undefined)', () => {
    it('treats undefined isMultiSelectable as false (single-select) - hides button when type already added', () => {
      const noFlag = makeExpectation({
        expectation_type: 'DETECTION',
        expectation_name: 'Detection',
      });
      // expectation_is_multi_selectable is undefined -> fallback to false (single-select)
      renderInjectExpectations({
        expectationDatas: [noFlag],
        availableExpectations: [noFlag],
      });

      expect(screen.queryByText('Add expectations')).toBeNull();
    });
  });

  describe('Read-only mode', () => {
    it('never shows the "Add expectations" button in read-only mode', () => {
      renderInjectExpectations(
        { availableExpectations: [MULTI_SELECT_MANUAL] },
        {
          ...permissionsCanManage,
          permissions: {
            ...permissionsCanManage.permissions,
            readOnly: true,
            canManage: false,
          },
        },
        emptyAbility,
      );

      expect(screen.queryByText('Add expectations')).toBeNull();
    });
  });
});
