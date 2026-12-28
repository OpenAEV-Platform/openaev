import { type Scenario } from '../../../../utils/api-types';
import { type ScenarioTypeValue } from '../scenario/ScenarioType';

// The scenario a launch starts from.
export interface LaunchTarget {
  scenarioId: string;
  name: string;
  type: ScenarioTypeValue;
  isAwaitingApproval: boolean;
  recurrence?: string;
  recurrenceStartDate?: string;
  recurrenceEndDate?: string;
}

type LaunchableScenario = Pick<Scenario, 'scenario_id' | 'scenario_name' | 'scenario_awaiting_approval' | 'scenario_recurrence' | 'scenario_recurrence_start' | 'scenario_recurrence_end'>;

export const toLaunchTarget = (scenario: LaunchableScenario, type: ScenarioTypeValue): LaunchTarget => ({
  scenarioId: scenario.scenario_id,
  name: scenario.scenario_name,
  type,
  isAwaitingApproval: scenario.scenario_awaiting_approval ?? false,
  recurrence: scenario.scenario_recurrence,
  recurrenceStartDate: scenario.scenario_recurrence_start,
  recurrenceEndDate: scenario.scenario_recurrence_end,
});
