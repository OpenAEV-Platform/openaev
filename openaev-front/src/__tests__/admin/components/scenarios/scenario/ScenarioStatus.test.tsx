import '@testing-library/jest-dom/vitest';

import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import ScenarioStatus, {
  SCENARIO_AWAITING_APPROVAL_STATUS,
  SCENARIO_NOT_SCHEDULED_STATUS,
  SCENARIO_SCHEDULED_STATUS,
} from '../../../../../admin/components/scenarios/scenario/ScenarioStatus';
import { type Scenario } from '../../../../../utils/api-types';

vi.mock('../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (key: string) => key }) }));

describe('ScenarioStatus', () => {
  afterEach(cleanup);

  it.each([
    ['a waiting scenario with a schedule', {
      scenario_awaiting_approval: true,
      scenario_recurrence: '0 0 8 * * *',
    }, SCENARIO_AWAITING_APPROVAL_STATUS],
    ['a waiting scenario without schedule', { scenario_awaiting_approval: true }, SCENARIO_AWAITING_APPROVAL_STATUS],
    ['a scheduled scenario', {
      scenario_awaiting_approval: false,
      scenario_recurrence: '0 0 8 * * *',
    }, SCENARIO_SCHEDULED_STATUS],
    ['a scenario without schedule', { scenario_awaiting_approval: false }, SCENARIO_NOT_SCHEDULED_STATUS],
  ])('shows the status of %s', (_, fields, status) => {
    // Arrange
    const scenario = {
      scenario_id: 'scenario',
      scenario_name: 'Scenario',
      ...fields,
    } as Scenario;

    // Act
    render(<ScenarioStatus scenario={scenario} />);

    // Assert
    expect(screen.getByText(status)).toBeInTheDocument();
  });
});
