import { type useFormatter } from '../../../../components/i18n';
import scheduleSentence, { lowerFirst } from '../../../../utils/period/scheduleSentence';
import { type LaunchTarget } from './launchTarget';

// Launching a waiting scenario moves a missing or past start to the launch, and the end by as much
// (ScenarioService.releaseFromApproval).
const boundsAfterLaunch = ({ recurrenceStartDate, recurrenceEndDate }: LaunchTarget) => {
  const now = new Date();
  const start = recurrenceStartDate ? new Date(recurrenceStartDate) : now;
  const shift = Math.max(now.getTime() - start.getTime(), 0);
  return {
    start: new Date(start.getTime() + shift).toISOString(),
    end: recurrenceEndDate ? new Date(new Date(recurrenceEndDate).getTime() + shift).toISOString() : undefined,
  };
};

// The schedule a scenario keeps once launched, as the end of a sentence.
const recurrenceSentence = (scenario: LaunchTarget, formatter: Pick<ReturnType<typeof useFormatter>, 't' | 'locale' | 'fld'>) => {
  const sentence = scheduleSentence(scenario.recurrence, boundsAfterLaunch(scenario), formatter);
  return sentence && lowerFirst(sentence);
};

export default recurrenceSentence;
